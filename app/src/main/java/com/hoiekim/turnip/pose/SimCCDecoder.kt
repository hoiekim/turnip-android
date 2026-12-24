package com.hoiekim.turnip.pose

import com.hoiekim.turnip.foundation.CGPoint
import com.hoiekim.turnip.foundation.CGRect
import com.hoiekim.turnip.foundation.CGSize
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Aspect-fitted person crop box in upright source-frame pixels (top-left origin). */
data class PersonCropGeometry(
    val center: CGPoint,
    val scale: CGSize,
)

/**
 * Crop geometry, RGB normalization, and SimCC decoding for `rtmpose_t_256x192_fp16.tflite`
 * (mirroring `turnip-ml/PoseModels/spike/pose_engines.py` and iOS's `SimCCDecoder.swift`).
 */
object SimCCDecoder {
    const val inputWidth = 192
    const val inputHeight = 256
    const val splitRatio = 2.0f
    const val cropPadding = 1.25
    val keypointCount = PoseKeypoint.names.size
    val simccXBins = inputWidth * splitRatio.toInt()
    val simccYBins = inputHeight * splitRatio.toInt()

    val expectedInputShape = listOf(1, inputHeight, inputWidth, 3)
    val expectedSimCCXShape = listOf(1, keypointCount, simccXBins)
    val expectedSimCCYShape = listOf(1, keypointCount, simccYBins)

    /** ImageNet RGB mean/std used by OpenMMLab `RTMPose` (`PoseModels/spike/pose_engines.py`). */
    val meanRGB = floatArrayOf(123.675f, 116.28f, 103.53f)
    val stdRGB = floatArrayOf(58.395f, 57.12f, 57.375f)

    /** Grows [box] by [padding] and expands the narrower side to match `width / height` aspect ratio. */
    fun boxToCenterScale(
        box: CGRect,
        aspectWidthOverHeight: Double = inputWidth.toDouble() / inputHeight.toDouble(),
        padding: Double = cropPadding,
    ): PersonCropGeometry {
        val center = CGPoint(box.midX, box.midY)
        var width = maxOf(box.width * padding, 1.0)
        var height = maxOf(box.height * padding, 1.0)
        if (width > height * aspectWidthOverHeight) {
            height = width / aspectWidthOverHeight
        } else {
            width = height * aspectWidthOverHeight
        }
        return PersonCropGeometry(center = center, scale = CGSize(width, height))
    }

    /** Maps a point in model-input pixels (`0..<inputWidth`, `0..<inputHeight`) back to upright source-frame pixels. */
    fun inputToFrame(
        point: CGPoint,
        geometry: PersonCropGeometry,
        inputWidth: Int = SimCCDecoder.inputWidth,
        inputHeight: Int = SimCCDecoder.inputHeight,
    ): CGPoint {
        val xCoord = point.x / inputWidth.toDouble() * geometry.scale.width +
            geometry.center.x - geometry.scale.width / 2.0
        val yCoord = point.y / inputHeight.toDouble() * geometry.scale.height +
            geometry.center.y - geometry.scale.height / 2.0
        return CGPoint(xCoord, yCoord)
    }

    /** Packs a `192 × 256` 32BGRA [PixelBuffer] into normalized NHWC float32 **RGB** bytes for `RTMPose`. */
    fun packNormalizedRGB(pixelBuffer: PixelBuffer): ByteBuffer {
        if (pixelBuffer.pixelFormat != PixelFormat.bgra32) {
            throw PoseError.InferenceFailed("RTMPose packing wants bgra32, got ${pixelBuffer.pixelFormat}")
        }
        if (pixelBuffer.width != inputWidth || pixelBuffer.height != inputHeight) {
            throw PoseError.InferenceFailed(
                "RTMPose buffer is ${pixelBuffer.width}x${pixelBuffer.height}, expected ${inputWidth}x$inputHeight",
            )
        }
        val plane = pixelBuffer.planes[0]
        val out = ByteBuffer.allocateDirect(inputWidth * inputHeight * 3 * 4).order(ByteOrder.nativeOrder())
        val invStdR = 1.0f / stdRGB[0]
        val invStdG = 1.0f / stdRGB[1]
        val invStdB = 1.0f / stdRGB[2]

        for (row in 0 until inputHeight) {
            val rowStart = plane.offset + row * plane.rowStride
            for (col in 0 until inputWidth) {
                val pixel = rowStart + col * 4
                val b = (plane.buffer.get(pixel).toInt() and 0xFF).toFloat()
                val g = (plane.buffer.get(pixel + 1).toInt() and 0xFF).toFloat()
                val r = (plane.buffer.get(pixel + 2).toInt() and 0xFF).toFloat()
                out.putFloat((r - meanRGB[0]) * invStdR)
                out.putFloat((g - meanRGB[1]) * invStdG)
                out.putFloat((b - meanRGB[2]) * invStdB)
            }
        }
        out.rewind()
        return out
    }

    /** Decodes flattened `simcc_x` (`[1, 17, 384]`) and `simcc_y` (`[1, 17, 512]`) into frame-normalized keypoints. */
    fun decode(
        simccX: List<Float>,
        simccY: List<Float>,
        geometry: PersonCropGeometry,
        frameSize: CGSize,
        calibration: PoseScoreCalibration? = null,
    ): List<PoseKeypoint> {
        if (simccX.size != keypointCount * simccXBins) {
            throw PoseError.InferenceFailed(
                "Expected ${keypointCount * simccXBins} simcc_x values, got ${simccX.size}",
            )
        }
        if (simccY.size != keypointCount * simccYBins) {
            throw PoseError.InferenceFailed(
                "Expected ${keypointCount * simccYBins} simcc_y values, got ${simccY.size}",
            )
        }
        if (frameSize.width <= 0.0 || frameSize.height <= 0.0) {
            throw PoseError.InferenceFailed("Frame size must be positive")
        }

        return PoseKeypoint.names.mapIndexed { index, name ->
            val xOffset = index * simccXBins
            val yOffset = index * simccYBins
            val (xBin, xPeak) = argmax(simccX, xOffset, simccXBins)
            val (yBin, yPeak) = argmax(simccY, yOffset, simccYBins)
            val inputPoint = CGPoint((xBin / splitRatio).toDouble(), (yBin / splitRatio).toDouble())
            val framePoint = inputToFrame(inputPoint, geometry)
            val rawScore = 0.5f * (xPeak + yPeak)
            val confidence = calibration?.calibrate(rawScore, name) ?: rawScore
            PoseKeypoint(
                name = name,
                y = (framePoint.y / frameSize.height).toFloat(),
                x = (framePoint.x / frameSize.width).toFloat(),
                confidence = confidence,
            )
        }
    }

    private fun argmax(values: List<Float>, offset: Int, count: Int): Pair<Int, Float> {
        var bestIndex = 0
        var bestValue = values[offset]
        for (idx in 1 until count) {
            val candidate = values[offset + idx]
            if (candidate > bestValue) {
                bestValue = candidate
                bestIndex = idx
            }
        }
        return bestIndex to bestValue
    }
}
