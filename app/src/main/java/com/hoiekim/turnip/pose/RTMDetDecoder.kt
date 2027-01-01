package com.hoiekim.turnip.pose

import com.hoiekim.turnip.foundation.CGPoint
import com.hoiekim.turnip.foundation.CGRect
import com.hoiekim.turnip.foundation.CGSize
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** One person box returned by `RTMDet-nano` in upright source-frame pixels. */
data class RTMDetDetection(
    val box: CGRect,
    val score: Float,
)

/**
 * Preprocessing and pre-NMS decoding for `rtmdet_nano_person_fp16.tflite`
 * (exported by `turnip-ml/PoseModels/export/export_tflite.py`).
 *
 * Pure geometry and tensor math so it can be unit-tested without the `.tflite` artifact.
 */
object RTMDetDecoder {
    const val inputSize = 320
    const val padValue: Byte = 114
    const val anchorCount = 2100
    val expectedInputShape = listOf(1, inputSize, inputSize, 3)
    val expectedBoxesShape = listOf(1, anchorCount, 4)
    val expectedScoresShape = listOf(1, anchorCount, 1)

    /** ImageNet BGR mean/std used by OpenMMLab `RTMDet-nano` (`PoseModels/spike/pose_engines.py`). */
    val meanBGR = floatArrayOf(103.53f, 116.28f, 123.675f)
    val stdBGR = floatArrayOf(57.375f, 57.12f, 58.395f)

    const val defaultScoreThreshold = 0.3f
    const val nmsIoUThreshold = 0.45f
    /**
     * Suppresses nested sub-boxes (for example, a torso or leg crop inside a full-body box) when both containment and
     * [nmsContainmentMinIoU] are exceeded; the IoU floor keeps small background bystanders occluded by a foreground
     * athlete.
     */
    const val nmsContainmentThreshold = 0.75f
    const val nmsContainmentMinIoU = 0.15f
    const val maxPeople = DetectedPerson.maximumCount

    /** Uniform scale for top-left letterbox into a `size × size` square. */
    fun topLeftLetterboxRatio(sourceWidth: Double, sourceHeight: Double, size: Int = inputSize): Double {
        if (sourceWidth <= 0.0 || sourceHeight <= 0.0) return 1.0
        return minOf(size.toDouble() / sourceWidth, size.toDouble() / sourceHeight)
    }

    /** Packs a `320 × 320` 32BGRA [PixelBuffer] into normalized NHWC float32 **BGR** bytes for `RTMDet-nano`. */
    fun packNormalizedBGR(pixelBuffer: PixelBuffer): ByteBuffer {
        if (pixelBuffer.pixelFormat != PixelFormat.bgra32) {
            throw PoseError.InferenceFailed("RTMDet packing wants bgra32, got ${pixelBuffer.pixelFormat}")
        }
        if (pixelBuffer.width != inputSize || pixelBuffer.height != inputSize) {
            throw PoseError.InferenceFailed(
                "RTMDet buffer is ${pixelBuffer.width}x${pixelBuffer.height}, expected ${inputSize}x$inputSize",
            )
        }
        val plane = pixelBuffer.planes[0]
        val out = ByteBuffer.allocateDirect(inputSize * inputSize * 3 * 4).order(ByteOrder.nativeOrder())
        val invStdB = 1.0f / stdBGR[0]
        val invStdG = 1.0f / stdBGR[1]
        val invStdR = 1.0f / stdBGR[2]

        for (row in 0 until inputSize) {
            val rowStart = plane.offset + row * plane.rowStride
            for (col in 0 until inputSize) {
                val pixel = rowStart + col * 4
                val b = (plane.buffer.get(pixel).toInt() and 0xFF).toFloat()
                val g = (plane.buffer.get(pixel + 1).toInt() and 0xFF).toFloat()
                val r = (plane.buffer.get(pixel + 2).toInt() and 0xFF).toFloat()
                out.putFloat((b - meanBGR[0]) * invStdB)
                out.putFloat((g - meanBGR[1]) * invStdG)
                out.putFloat((r - meanBGR[2]) * invStdR)
            }
        }
        out.rewind()
        return out
    }

    /**
     * Filters pre-NMS `[1, 2100, 4]` xyxy boxes and `[1, 2100, 1]` sigmoid scores, runs greedy NMS (with nested-box
     * containment suppression), caps at [maxPeople], and un-letterboxes boxes back to upright source-frame pixels.
     */
    fun decode(
        boxes: List<Float>,
        scores: List<Float>,
        letterboxRatio: Double,
        scoreThreshold: Float = defaultScoreThreshold,
        iouThreshold: Float = nmsIoUThreshold,
        containmentThreshold: Float = nmsContainmentThreshold,
        containmentMinIoU: Float = nmsContainmentMinIoU,
        maxPeople: Int = RTMDetDecoder.maxPeople,
    ): List<RTMDetDetection> {
        if (boxes.size != scores.size * 4) {
            throw PoseError.InferenceFailed(
                "RTMDet boxes count ${boxes.size} does not match ${scores.size} scores",
            )
        }
        if (letterboxRatio <= 0.0) {
            throw PoseError.InferenceFailed("RTMDet letterboxRatio must be positive")
        }

        val candidates = ArrayList<RTMDetDetection>(16)
        val invRatio = 1.0 / letterboxRatio
        for (index in scores.indices) {
            val score = scores[index]
            if (score < scoreThreshold) continue
            val base = index * 4
            val minX = boxes[base].toDouble() * invRatio
            val minY = boxes[base + 1].toDouble() * invRatio
            val maxX = boxes[base + 2].toDouble() * invRatio
            val maxY = boxes[base + 3].toDouble() * invRatio
            if (maxX <= minX || maxY <= minY) continue
            candidates.add(
                RTMDetDetection(
                    box = CGRect(CGPoint(minX, minY), CGSize(maxX - minX, maxY - minY)),
                    score = score,
                ),
            )
        }

        candidates.sortByDescending { it.score }
        val kept = ArrayList<RTMDetDetection>(minOf(maxPeople, candidates.size))
        for (candidate in candidates) {
            if (kept.size >= maxPeople) break
            val suppressed = kept.any { existing ->
                val boxIoU = iou(existing.box, candidate.box)
                boxIoU > iouThreshold ||
                    (boxIoU > containmentMinIoU && containment(existing.box, candidate.box) > containmentThreshold)
            }
            if (!suppressed) {
                kept.add(candidate)
            }
        }
        return kept
    }

    fun iou(first: CGRect, second: CGRect): Float {
        val left = maxOf(first.minX, second.minX)
        val top = maxOf(first.minY, second.minY)
        val right = minOf(first.maxX, second.maxX)
        val bottom = minOf(first.maxY, second.maxY)
        val interWidth = maxOf(0.0, right - left)
        val interHeight = maxOf(0.0, bottom - top)
        val interArea = interWidth * interHeight
        if (interArea <= 0.0) return 0f
        val unionArea = first.width * first.height + second.width * second.height - interArea
        return if (unionArea > 0.0) (interArea / unionArea).toFloat() else 0f
    }

    /** Intersection over the smaller box's area (`inter / min(area1, area2)`). */
    fun containment(first: CGRect, second: CGRect): Float {
        val left = maxOf(first.minX, second.minX)
        val top = maxOf(first.minY, second.minY)
        val right = minOf(first.maxX, second.maxX)
        val bottom = minOf(first.maxY, second.maxY)
        val interWidth = maxOf(0.0, right - left)
        val interHeight = maxOf(0.0, bottom - top)
        val interArea = interWidth * interHeight
        if (interArea <= 0.0) return 0f
        val minArea = minOf(first.width * first.height, second.width * second.height)
        return if (minArea > 0.0) (interArea / minArea).toFloat() else 0f
    }
}
