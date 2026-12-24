package com.hoiekim.turnip.pose

import com.hoiekim.turnip.foundation.AppEnvironment
import com.hoiekim.turnip.foundation.CGSize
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
 * Wraps a LiteRT `Interpreter` for MoveNet MultiPose Lightning (float16), which finds up to six people per frame. See
 * `Turnip/Models/README.md` in turnip-ios (and this repo's README) for how the bundled model file is obtained; the
 * build fetches it into `assets/models/`, stored uncompressed so it is memory-mapped straight out of the APK.
 *
 * An actor on iOS; here a class whose interpreter is guarded by a [Mutex], for the same two reasons: LiteRT's
 * `Interpreter` is not thread-safe, so inference calls must be serialized, and every call runs on
 * [Dispatchers.Default] — never the main thread — so `runInference` (the interpreter run and the output parse, plus
 * the letterbox and RGB repack for the pixel-buffer overload) is structurally kept off the UI thread.
 *
 * One consequence to keep in mind: `runInference` is synchronous compute (tens of ms per frame), so it occupies one
 * of the default pool's threads for the duration of each call. That is fine for its two callers — a camera session
 * and a Processing run — each of which feeds one frame at a time.
 *
 * The model's input size is open: any height and width that are multiples of 32. Each frame is sized to its own
 * aspect ([PoseInputPreparer]), and the interpreter is resized whenever an input arrives at a size it isn't
 * allocated for, which is once per Processing run and once per recording orientation on the camera.
 *
 * Construct via [load], which maps the model and allocates its tensors off the main thread; the constructor is
 * private to make doing that on the UI thread by accident impossible. [close] frees the interpreter (Swift's
 * `deinit`).
 */
class MoveNetMultiPoseModel private constructor(
    private val interpreter: Interpreter,
    /** The input size the interpreter's tensors are allocated for. */
    private var allocatedInputSize: CGSize,
) : PoseEngine {
    private val mutex = Mutex()

    @Volatile
    private var isClosed = false

    /** Guarded by [mutex]. */
    private var isInterpreterClosed = false

    override val engineIdentifier: String
        get() = Companion.engineIdentifier

    /**
     * The preprocess step. Exposed so the live capture path can reduce frames to tensors on its own executor and only
     * take the model's lock for the interpreter run; the file path reaches it through `runInference(pixelBuffer)`.
     */
    override val inputPreparer = PoseInputPreparer(longSide = inputLongSide)

    /**
     * Preprocesses under the model's lock, then infers. The file-based caller (`ProcessingPipeline`) holds a decoded
     * frame and nothing else is contending for the model, so paying the letterbox here costs it nothing over doing
     * it itself.
     */
    override suspend fun runInference(pixelBuffer: PixelBuffer): List<DetectedPerson> = locked {
        infer(inputPreparer.prepare(pixelBuffer))
    }

    /**
     * The people come back frame-normalized: the letterbox inversion happens here, at the producer, because every
     * consumer reads `PoseKeypoint.x/y` as frame fractions and nothing in the type system distinguishes converted
     * keypoints from unconverted ones.
     */
    override suspend fun runInference(input: PoseModelInput): List<DetectedPerson> = locked { infer(input) }

    /**
     * Frees the interpreter. Safe to call while an inference is running: that call finishes and frees it on its way
     * out; any later call fails.
     */
    override fun close() {
        isClosed = true
        closeIfIdle()
    }

    private fun closeIfIdle() {
        if (!mutex.tryLock()) return
        try {
            if (!isInterpreterClosed) {
                interpreter.close()
                isInterpreterClosed = true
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
            // A close() that found the lock taken left the interpreter to whoever held it.
            if (isClosed) closeIfIdle()
        }
    }

    private fun infer(input: PoseModelInput): List<DetectedPerson> {
        if (input.mapping.inputSize != allocatedInputSize) {
            allocate(interpreter, input.mapping.inputSize)
            allocatedInputSize = input.mapping.inputSize
        }
        run(interpreter, ByteBuffer.wrap(input.tensor))
        val values = dequantize(interpreter.getOutputTensor(0))
        return DetectedPerson.parse(values).map(input.mapping::frameNormalized)
    }

    companion object {
        /**
         * The longer side of every input. Not the reference implementation's default of 256: at 256 a far athlete is
         * too few pixels tall to be found at all, and the detection evaluation lost every trick of the one in its
         * footage.
         */
        const val inputLongSide = 384

        /**
         * Stable engine identifier matching `sources.pose_engine` on turnip-farm and `input_desc.pose_engine` in
         * turnip-ml's model manifest.
         */
        const val engineIdentifier = "movenet-mp-lightning-$inputLongSide"

        /**
         * The output shape MultiPose reports, in the tensor's `[batch, people, values]` order. The load-time check
         * that a wrong file fails: a single-pose MoveNet resized to the same input still loads and allocates, and
         * reports `[1, 1, 17, 3]` here.
         */
        val expectedOutputShape = listOf(1, DetectedPerson.maximumCount, DetectedPerson.valuesPerPerson)

        /** Where the build puts the model in the APK's assets (`Turnip/Models/` in the iOS bundle). */
        const val modelAssetPath = "models/movenet_multipose_lightning_float16.tflite"

        /**
         * Loads the bundled model off the main thread: the memory map, the interpreter construction and the tensor
         * allocation run on [Dispatchers.Default] whatever the caller's dispatcher. This is paid once per camera
         * session and once per Processing run, not once per launch — each builds a fresh model — so it must not
         * block UI.
         */
        suspend fun load(): MoveNetMultiPoseModel = withContext(Dispatchers.Default) { create() }

        /** Throws unless the bundled model's tensor matches [expected]. Pure so it can be tested without the model. */
        fun validateShape(shape: List<Int>, expected: List<Int>, tensorName: String) {
            if (shape != expected) {
                throw PoseError.InferenceFailed(
                    "Bundled model $tensorName is $shape, expected $expected for MoveNet MultiPose " +
                        "Lightning — the file is probably the wrong model. " +
                        "See Turnip/Models/README.md for how to get the right one.",
                )
            }
        }

        private fun create(): MoveNetMultiPoseModel {
            val model = mapModel()

            // Allocated for a square input up front, so a file that can't take the resize fails here, at load,
            // rather than on the first frame.
            val initialSize = CGSize(inputLongSide.toDouble(), inputLongSide.toDouble())
            val interpreter = try {
                Interpreter(model, Interpreter.Options()).also { allocate(it, initialSize) }
            } catch (e: Exception) {
                throw PoseError.InferenceFailed(
                    "Failed to load MoveNet MultiPose model: ${e.localizedMessage ?: e.toString()}",
                )
            }
            try {
                val inputTensor = interpreter.getInputTensor(0)
                if (inputTensor.dataType() != DataType.UINT8) {
                    throw PoseError.InferenceFailed(
                        "Model input wants ${inputTensor.dataType()}, the frame packing writes uInt8",
                    )
                }
                // The output's shape follows the input's, so LiteRT leaves it unresolved until the model has run: one
                // blank frame, so the check below happens at load rather than on a real one.
                run(interpreter, ByteBuffer.wrap(ByteArray(inputTensor.numBytes())))
                val outputTensor = interpreter.getOutputTensor(0)
                validateShape(outputTensor.shape().toList(), expected = expectedOutputShape, tensorName = "output")
            } catch (e: Throwable) {
                interpreter.close()
                throw e
            }
            return MoveNetMultiPoseModel(interpreter, initialSize)
        }

        /** The model file, mapped read-only out of the APK, where the build stores it uncompressed. */
        private fun mapModel(): MappedByteBuffer {
            val descriptor = try {
                AppEnvironment.appContext.assets.openFd(modelAssetPath)
            } catch (_: FileNotFoundException) {
                throw PoseError.ModelNotFound
            }
            return descriptor.use {
                FileInputStream(it.fileDescriptor).use { stream ->
                    stream.channel.map(FileChannel.MapMode.READ_ONLY, it.startOffset, it.declaredLength)
                }
            }
        }

        /**
         * One interpreter run over [input]. The output is read from the tensor afterwards rather than copied into a
         * container passed in, since its shape is only known once the model has run.
         */
        private fun run(interpreter: Interpreter, input: ByteBuffer) {
            interpreter.runForMultipleInputsOutputs(arrayOf<Any>(input), HashMap())
        }

        /**
         * The float16 build stores its weights as float16 but takes uint8 in and gives float32 out (`[1, 6, 56]`) —
         * verified against the real artifact (hash recorded in `Turnip/Models/README.md`). The uint8 branch is a
         * defensive path for a future model whose output tensor is quantized, not the path the bundled model takes.
         */
        private fun dequantize(tensor: Tensor): List<Float> {
            val buffer = tensor.asReadOnlyBuffer()
            val bytes = ByteArray(buffer.remaining()).also { buffer.duplicate().get(it) }
            val quantization = tensor.quantizationParams()
            if (tensor.dataType() == DataType.UINT8 && quantization.scale != 0f) {
                return TensorDequantizer.floatsFromUInt8(bytes, quantization.scale, quantization.zeroPoint)
            }
            return TensorDequantizer.floatsFromFloat32(bytes)
        }

        private fun allocate(interpreter: Interpreter, size: CGSize) {
            interpreter.resizeInput(
                0,
                intArrayOf(1, size.height.toInt(), size.width.toInt(), FramePreprocessor.channelCount),
            )
            interpreter.allocateTensors()
        }
    }
}
