package com.hoiekim.turnip.pose

import com.hoiekim.turnip.foundation.AppEnvironment
import com.hoiekim.turnip.foundation.CGAffineTransform
import com.hoiekim.turnip.foundation.CGSize
import com.hoiekim.turnip.trickdetection.NormalizedRect
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.tensorflow.lite.DataType
import org.tensorflow.lite.Interpreter
import org.tensorflow.lite.Tensor
import java.io.FileInputStream
import java.io.FileNotFoundException
import java.nio.ByteBuffer
import java.nio.MappedByteBuffer
import java.nio.channels.FileChannel

/**
 * Top-down 2D pose engine backed by two LiteRT fp16 models: `RTMDet-nano` (person detector, `320×320` BGR) and
 * `RTMPose-t` (`256×192` RGB SimCC), plus Phase 0 isotonic score calibration.
 *
 * Activated behind `TURNIP_POSE_ENGINE=rtmpose-t` via [PoseEngineLoader.load].
 */
class RTMPoseModel private constructor(
    private val detectorInterpreter: Interpreter,
    private val poseInterpreter: Interpreter,
    private val detectorBoxesOutputIndex: Int,
    private val detectorScoresOutputIndex: Int,
    private val poseSimCCXOutputIndex: Int,
    private val poseSimCCYOutputIndex: Int,
    private val calibration: PoseScoreCalibration?,
) : PoseEngine {
    private val mutex = Mutex()

    @Volatile
    private var isClosed = false

    private var areInterpretersClosed = false

    override val engineIdentifier: String
        get() = Companion.engineIdentifier

    override val inputPreparer = PoseInputPreparer(longSide = RTMDetDecoder.inputSize)

    override suspend fun runInference(pixelBuffer: PixelBuffer): List<DetectedPerson> = locked {
        runTopDown(pixelBuffer)
    }

    override suspend fun runInference(input: PoseModelInput): List<DetectedPerson> = locked {
        val width = input.mapping.inputSize.width.toInt()
        val height = input.mapping.inputSize.height.toInt()
        if (width <= 0 || height <= 0) return@locked emptyList()
        val bgra = makeBGRAPixelBuffer(input.tensor, width, height)
        runTopDown(bgra).map(input.mapping::frameNormalized)
    }

    override fun close() {
        isClosed = true
        closeIfIdle()
    }

    private fun closeIfIdle() {
        if (!mutex.tryLock()) return
        try {
            if (!areInterpretersClosed) {
                detectorInterpreter.close()
                poseInterpreter.close()
                areInterpretersClosed = true
            }
        } finally {
            mutex.unlock()
        }
    }

    private suspend fun <T> locked(body: () -> T): T = withContext(Dispatchers.Default) {
        try {
            mutex.withLock {
                if (isClosed) throw PoseError.InferenceFailed("The pose model was closed")
                body()
            }
        } finally {
            if (isClosed) closeIfIdle()
        }
    }

    private fun runTopDown(sourceBuffer: PixelBuffer): List<DetectedPerson> {
        val srcWidth = sourceBuffer.width.toDouble()
        val srcHeight = sourceBuffer.height.toDouble()
        if (srcWidth <= 0.0 || srcHeight <= 0.0) return emptyList()

        val ratio = RTMDetDecoder.topLeftLetterboxRatio(srcWidth, srcHeight)
        val detBuffer = makeFilledBGRA(RTMDetDecoder.inputSize, RTMDetDecoder.inputSize, RTMDetDecoder.padValue)
        val scaledHeight = srcHeight * ratio
        val placeTopLeft = CGAffineTransform.scale(ratio, ratio)
            .concatenating(CGAffineTransform.translation(0.0, RTMDetDecoder.inputSize.toDouble() - scaledHeight))
        PixelRenderer.render(sourceBuffer, placeTopLeft, detBuffer)

        val detInput = RTMDetDecoder.packNormalizedBGR(detBuffer)
        runInterpreter(detectorInterpreter, detInput)
        val rawBoxes = readFloats(detectorInterpreter.getOutputTensor(detectorBoxesOutputIndex))
        val rawScores = readFloats(detectorInterpreter.getOutputTensor(detectorScoresOutputIndex))
        val detections = RTMDetDecoder.decode(boxes = rawBoxes, scores = rawScores, letterboxRatio = ratio)
        if (detections.isEmpty()) return emptyList()

        val frameSize = CGSize(srcWidth, srcHeight)
        val people = ArrayList<DetectedPerson>(detections.size)
        for (detection in detections) {
            val geometry = SimCCDecoder.boxToCenterScale(detection.box)
            val cropBuffer = makeFilledBGRA(SimCCDecoder.inputWidth, SimCCDecoder.inputHeight, 0)
            val cropOriginX = geometry.center.x - geometry.scale.width / 2.0
            val cropOriginY = srcHeight - (geometry.center.y + geometry.scale.height / 2.0)
            val scaleX = SimCCDecoder.inputWidth.toDouble() / geometry.scale.width
            val scaleY = SimCCDecoder.inputHeight.toDouble() / geometry.scale.height
            val cropTransform = CGAffineTransform.translation(-cropOriginX, -cropOriginY)
                .concatenating(CGAffineTransform.scale(scaleX, scaleY))
            PixelRenderer.render(sourceBuffer, cropTransform, cropBuffer)

            val poseInput = SimCCDecoder.packNormalizedRGB(cropBuffer)
            runInterpreter(poseInterpreter, poseInput)
            val simccX = readFloats(poseInterpreter.getOutputTensor(poseSimCCXOutputIndex))
            val simccY = readFloats(poseInterpreter.getOutputTensor(poseSimCCYOutputIndex))
            val keypoints = SimCCDecoder.decode(
                simccX = simccX,
                simccY = simccY,
                geometry = geometry,
                frameSize = frameSize,
                calibration = calibration,
            )
            val box = NormalizedRect(
                minX = (detection.box.minX / srcWidth).toFloat(),
                maxX = (detection.box.maxX / srcWidth).toFloat(),
                minY = (detection.box.minY / srcHeight).toFloat(),
                maxY = (detection.box.maxY / srcHeight).toFloat(),
            )
            people.add(DetectedPerson(score = detection.score, box = box, keypoints = keypoints))
        }
        return people
    }

    companion object {
        const val engineIdentifier = "rtmpose-t-256x192"
        const val detectorAssetPath = "models/rtmdet_nano_person_fp16.tflite"
        const val poseAssetPath = "models/rtmpose_t_256x192_fp16.tflite"
        const val calibrationAssetPath = "models/calibration_rtmpose_t.json"

        suspend fun load(): RTMPoseModel = withContext(Dispatchers.Default) { create() }

        /** Throws unless [shape] equals [expected]. Pure so it can be unit-tested without the `.tflite` binaries. */
        fun validateShape(shape: List<Int>, expected: List<Int>, modelName: String, tensorName: String) {
            if (shape != expected) {
                throw PoseError.InferenceFailed(
                    "Bundled $modelName $tensorName is $shape, expected $expected. " +
                        "See Turnip/Models/README.md for the pose-models-v1 release artifacts.",
                )
            }
        }

        private fun create(): RTMPoseModel {
            val detInterpreter = Interpreter(mapModel(detectorAssetPath), Interpreter.Options())
            val poseInterpreter = try {
                Interpreter(mapModel(poseAssetPath), Interpreter.Options())
            } catch (e: Throwable) {
                detInterpreter.close()
                throw e
            }
            try {
                detInterpreter.allocateTensors()
                poseInterpreter.allocateTensors()

                val detInput = detInterpreter.getInputTensor(0)
                validateShape(
                    detInput.shape().toList(),
                    expected = RTMDetDecoder.expectedInputShape,
                    modelName = detectorAssetPath,
                    tensorName = "input",
                )
                if (detInput.dataType() != DataType.FLOAT32) {
                    throw PoseError.InferenceFailed("RTMDet input wants ${detInput.dataType()}, expected FLOAT32")
                }
                val (boxesIdx, scoresIdx) = resolveOutputIndices(
                    detInterpreter,
                    RTMDetDecoder.expectedBoxesShape,
                    RTMDetDecoder.expectedScoresShape,
                    detectorAssetPath,
                )

                val poseInput = poseInterpreter.getInputTensor(0)
                validateShape(
                    poseInput.shape().toList(),
                    expected = SimCCDecoder.expectedInputShape,
                    modelName = poseAssetPath,
                    tensorName = "input",
                )
                if (poseInput.dataType() != DataType.FLOAT32) {
                    throw PoseError.InferenceFailed("RTMPose input wants ${poseInput.dataType()}, expected FLOAT32")
                }
                val (simccXIdx, simccYIdx) = resolveOutputIndices(
                    poseInterpreter,
                    SimCCDecoder.expectedSimCCXShape,
                    SimCCDecoder.expectedSimCCYShape,
                    poseAssetPath,
                )

                return RTMPoseModel(
                    detectorInterpreter = detInterpreter,
                    poseInterpreter = poseInterpreter,
                    detectorBoxesOutputIndex = boxesIdx,
                    detectorScoresOutputIndex = scoresIdx,
                    poseSimCCXOutputIndex = simccXIdx,
                    poseSimCCYOutputIndex = simccYIdx,
                    calibration = PoseScoreCalibration.loadBundled(calibrationAssetPath),
                )
            } catch (e: Throwable) {
                detInterpreter.close()
                poseInterpreter.close()
                throw e
            }
        }

        private fun resolveOutputIndices(
            interpreter: Interpreter,
            firstShape: List<Int>,
            secondShape: List<Int>,
            modelName: String,
        ): Pair<Int, Int> {
            val s0 = interpreter.getOutputTensor(0).shape().toList()
            val s1 = interpreter.getOutputTensor(1).shape().toList()
            if (s0 == firstShape && s1 == secondShape) return 0 to 1
            if (s0 == secondShape && s1 == firstShape) return 1 to 0
            throw PoseError.InferenceFailed(
                "Bundled $modelName outputs are $s0 and $s1, expected $firstShape and $secondShape.",
            )
        }

        private fun mapModel(assetPath: String): MappedByteBuffer {
            val descriptor = try {
                AppEnvironment.appContext.assets.openFd(assetPath)
            } catch (_: FileNotFoundException) {
                throw PoseError.ModelNotFound
            }
            return descriptor.use {
                FileInputStream(it.fileDescriptor).use { stream ->
                    stream.channel.map(FileChannel.MapMode.READ_ONLY, it.startOffset, it.declaredLength)
                }
            }
        }

        private fun runInterpreter(interpreter: Interpreter, input: ByteBuffer) {
            interpreter.runForMultipleInputsOutputs(arrayOf<Any>(input), HashMap())
        }

        private fun readFloats(tensor: Tensor): List<Float> {
            val buffer = tensor.asReadOnlyBuffer()
            val bytes = ByteArray(buffer.remaining()).also { buffer.duplicate().get(it) }
            return TensorDequantizer.floatsFromFloat32(bytes)
        }

        private fun makeFilledBGRA(width: Int, height: Int, fill: Byte): PixelBuffer {
            val rowStride = width * 4
            val bytes = ByteArray(rowStride * height) { fill }
            return PixelBuffer(
                width = width,
                height = height,
                pixelFormat = PixelFormat.bgra32,
                planes = listOf(PixelBuffer.Plane(ByteBuffer.wrap(bytes), rowStride = rowStride, pixelStride = 4)),
            )
        }

        private fun makeBGRAPixelBuffer(rgb: ByteArray, width: Int, height: Int): PixelBuffer {
            if (rgb.size != width * height * 3) {
                throw PoseError.InferenceFailed("RGB tensor length ${rgb.size} != ${width * height * 3}")
            }
            val rowStride = width * 4
            val bytes = ByteArray(rowStride * height)
            for (row in 0 until height) {
                for (col in 0 until width) {
                    val src = (row * width + col) * 3
                    val dst = row * rowStride + col * 4
                    bytes[dst] = rgb[src + 2]
                    bytes[dst + 1] = rgb[src + 1]
                    bytes[dst + 2] = rgb[src]
                    bytes[dst + 3] = 0xFF.toByte()
                }
            }
            return PixelBuffer(
                width = width,
                height = height,
                pixelFormat = PixelFormat.bgra32,
                planes = listOf(PixelBuffer.Plane(ByteBuffer.wrap(bytes), rowStride = rowStride, pixelStride = 4)),
            )
        }
    }
}
