package com.hoiekim.turnip.pose

import com.hoiekim.turnip.foundation.CGAffineTransform
import com.hoiekim.turnip.foundation.CGFloat
import com.hoiekim.turnip.foundation.CGPoint
import com.hoiekim.turnip.foundation.CGRect
import com.hoiekim.turnip.foundation.CGSize
import com.hoiekim.turnip.trickdetection.NormalizedRect
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sign
import kotlin.math.truncate

/**
 * Records how a source frame was placed into the model's input, so downstream work can invert the mapping: MoveNet
 * returns keypoints and boxes in normalized input coordinates. The inverse is
 * `sourceX = (x * inputWidth - offsetX) / scale`, and likewise for y — see [sourcePoint].
 */
data class LetterboxMapping(
    /**
     * The single uniform scale applied to both axes, so the longer side exactly fills the input — uniform because
     * the pose model was trained on naturally-proportioned people.
     */
    val scale: CGFloat,
    /**
     * Centering offsets, in input-tensor pixels. The scaled frame occupies
     * `(offsetX, offsetY)..(offsetX + sourceWidth * scale, offsetY + sourceHeight * scale)`, and everything outside
     * that rect is the zeroed pad region.
     */
    val offsetX: CGFloat,
    val offsetY: CGFloat,
    /** The model's input size in pixels, needed to invert normalized keypoint coordinates. */
    val inputSize: CGSize,
    /**
     * The source frame's extent, recorded when the geometry was computed — the size [frameNormalized] divides by.
     * `FramePreprocessor.letterboxGeometry` validates it non-degenerate once, so no call site can invert against a
     * size the geometry was not computed from.
     */
    val sourceExtent: CGRect,
) {
    /**
     * Maps a normalized keypoint coordinate (0–1 in the model's input space) back to the source frame's pixel
     * coordinates. Pass `keypoint.x` as [normalizedX] and `keypoint.y` as [normalizedY] — MoveNet emits y before x,
     * so the call site keeps the order explicit.
     */
    fun sourcePoint(normalizedX: CGFloat, normalizedY: CGFloat): CGPoint = CGPoint(
        x = (normalizedX * inputSize.width - offsetX) / scale,
        y = (normalizedY * inputSize.height - offsetY) / scale,
    )

    /**
     * Maps keypoints from the model's normalized input coordinates back to frame-normalized 0–1 coordinates — the
     * space `CropRectCalculator` and `MotionSignalBuilder` read `PoseKeypoint.x/y` in. Letterboxing makes
     * input-normalized and frame-normalized coordinates differ by the (scale, offset) map recorded here; inverting
     * the pixel position and dividing by the recorded source extent restores the frame fractions the consumers
     * assume. The extent was validated non-degenerate when the geometry was computed, so dividing by it here cannot
     * produce infinite keypoints.
     */
    fun frameNormalized(keypoints: List<PoseKeypoint>): List<PoseKeypoint> = keypoints.map { keypoint ->
        val point = sourcePoint(normalizedX = keypoint.x.toDouble(), normalizedY = keypoint.y.toDouble())
        PoseKeypoint(
            name = keypoint.name,
            y = (point.y / sourceExtent.height).toFloat(),
            x = (point.x / sourceExtent.width).toFloat(),
            confidence = keypoint.confidence,
        )
    }

    /**
     * A person's keypoints and box, mapped the same way: the box corners are input-normalized points like the
     * keypoints, so one inversion serves both.
     */
    fun frameNormalized(person: DetectedPerson): DetectedPerson {
        val topLeft = sourcePoint(normalizedX = person.box.minX.toDouble(), normalizedY = person.box.minY.toDouble())
        val bottomRight = sourcePoint(
            normalizedX = person.box.maxX.toDouble(),
            normalizedY = person.box.maxY.toDouble(),
        )
        return DetectedPerson(
            score = person.score,
            box = NormalizedRect(
                minX = (topLeft.x / sourceExtent.width).toFloat(),
                maxX = (bottomRight.x / sourceExtent.width).toFloat(),
                minY = (topLeft.y / sourceExtent.height).toFloat(),
                maxY = (bottomRight.y / sourceExtent.height).toFloat(),
            ),
            keypoints = frameNormalized(keypoints = person.keypoints),
        )
    }
}

/**
 * Scales a decoded frame to the model's input size and packs it as the interleaved RGB uint8 buffer MoveNet's
 * `[1, height, width, 3]` input tensor expects.
 *
 * A value type separate from `MoveNetMultiPoseModel` because all of this is pure geometry and byte walking, while
 * the model can only be constructed from a bundled `.tflite` that is deliberately not in the repository — so as long
 * as the scale computation and the BGRA→RGB walk live on the model, nothing can exercise them.
 */
data class FramePreprocessor(val targetWidth: Int, val targetHeight: Int) {
    /**
     * Sized to a frame's own aspect, so the letterbox pads only the rounding rather than a square's worth of black:
     * the longer side is [longSide], and the shorter one is scaled to match and rounded up to [sizeMultiple]. A
     * portrait 1080×1920 frame at 384 is 224×384. A degenerate frame gets a square, which [letterboxGeometry] then
     * rejects.
     */
    constructor(frameSize: CGSize, longSide: Int) : this(fittedSize(frameSize, longSide))

    private constructor(size: Pair<Int, Int>) : this(targetWidth = size.first, targetHeight = size.second)

    /** [letterboxGeometry]'s result: the forward transform and the mapping that inverts it. */
    data class LetterboxGeometry(val transform: CGAffineTransform, val mapping: LetterboxMapping)

    /** [uprightTransform]'s result: the rotation and the extent it produces, both anchored at the origin. */
    data class UprightGeometry(val transform: CGAffineTransform, val extent: CGRect)

    /**
     * The geometry that maps a source frame into the model's input: a uniform scale that preserves aspect ratio plus
     * the centering translation that letterboxes the remainder. Computed in one place so the forward transform and
     * the [LetterboxMapping] that inverts it can never disagree.
     *
     * Throws [PoseError.InferenceFailed] when the source extent is degenerate (zero or negative): dividing by a zero
     * extent would produce an infinite scale and silently ship bad geometry downstream instead of failing loudly at
     * the misuse.
     */
    fun letterboxGeometry(extent: CGRect): LetterboxGeometry {
        if (!(extent.width > 0 && extent.height > 0)) {
            throw PoseError.InferenceFailed(
                "Source frame has a degenerate extent (${extent.width}x${extent.height}); cannot letterbox it",
            )
        }
        val scale = min(targetWidth.toDouble() / extent.width, targetHeight.toDouble() / extent.height)
        val offsetX = (targetWidth.toDouble() - extent.width * scale) / 2
        val offsetY = (targetHeight.toDouble() - extent.height * scale) / 2
        val transform = CGAffineTransform.scale(scale, scale)
            .concatenating(CGAffineTransform.translation(offsetX, offsetY))
        val mapping = LetterboxMapping(
            scale = scale,
            offsetX = offsetX,
            offsetY = offsetY,
            inputSize = CGSize(targetWidth.toDouble(), targetHeight.toDouble()),
            sourceExtent = extent,
        )
        return LetterboxGeometry(transform, mapping)
    }

    /**
     * Allocates the destination the scaled frame is rendered into, at the model's input size. The buffer is
     * zero-filled before it is handed back: the letterbox pad region is never written by the render, and without the
     * clear, whatever the memory held would reach the model as image data. (A [PixelBuffer.create] allocation comes
     * back cleared already; the explicit fill keeps that guarantee here, where the pad depends on it.)
     */
    fun makeTargetBuffer(): PixelBuffer {
        val buffer = try {
            PixelBuffer.create(targetWidth, targetHeight, PixelFormat.bgra32)
        } catch (_: IllegalArgumentException) {
            throw PoseError.InferenceFailed("Failed to allocate resize buffer")
        }
        zeroFill(buffer)
        return buffer
    }

    /** Reads a BGRA frame already at the model's input size and returns interleaved RGB bytes. */
    fun packRGB(pixelBuffer: PixelBuffer): ByteArray {
        if (pixelBuffer.pixelFormat != PixelFormat.bgra32) {
            throw PoseError.InferenceFailed(
                "Frame packing wants a 32BGRA buffer, got pixel format ${pixelBuffer.pixelFormat}",
            )
        }
        val width = pixelBuffer.width
        val height = pixelBuffer.height
        if (width != targetWidth || height != targetHeight) {
            throw PoseError.InferenceFailed(
                "Frame buffer is ${width}x$height, model input is ${targetWidth}x$targetHeight",
            )
        }

        // Rows can be padded past `width * 4`, so the walk steps by bytesPerRow rather than width * 4 — the two
        // differ for most widths and drift compounds down the frame.
        val plane = pixelBuffer.planes[0]
        val bytesPerRow = plane.rowStride
        val bgra = plane.buffer
        val rgb = ByteArray(targetWidth * targetHeight * channelCount)
        for (row in 0 until targetHeight) {
            val rowStart = plane.offset + row * bytesPerRow
            for (col in 0 until targetWidth) {
                val pixelOffset = rowStart + col * PixelBuffer.BYTES_PER_INTERLEAVED_PIXEL
                val outIndex = (row * targetWidth + col) * channelCount
                rgb[outIndex] = bgra.get(pixelOffset + 2) // R
                rgb[outIndex + 1] = bgra.get(pixelOffset + 1) // G
                rgb[outIndex + 2] = bgra.get(pixelOffset) // B
            }
        }
        return rgb
    }

    companion object {
        /**
         * Channels the packing writes per pixel, and the last dimension of the input shape `MoveNetMultiPoseModel`
         * resizes its interpreter to.
         */
        const val channelCount = 3

        /** MultiPose takes any input height and width, as long as each is a multiple of this. */
        const val sizeMultiple = 32

        private fun fittedSize(frameSize: CGSize, longSide: Int): Pair<Int, Int> {
            if (!(frameSize.width > 0 && frameSize.height > 0)) return longSide to longSide
            val isLandscape = frameSize.width > frameSize.height
            val aspect = if (isLandscape) frameSize.height / frameSize.width else frameSize.width / frameSize.height
            val scaledShort = roundedHalfAwayFromZero(longSide.toDouble() * aspect)
            val multiple = sizeMultiple.toDouble()
            val shortSide = max((ceil(scaledShort / multiple) * multiple).toInt(), sizeMultiple)
            return if (isLandscape) longSide to shortSide else shortSide to longSide
        }

        /**
         * Rotates [extent] clockwise by [degrees] — in `AVCaptureConnection.videoRotationAngle` terms, the same
         * convention `LivePoseKeypointRotation` uses — and reports the transform plus the extent it produces, both
         * anchored back at the origin so the result composes directly with [letterboxGeometry]. The transform is in
         * the renderer's Core Image space (origin bottom-left, y up; see [PixelRenderer]).
         *
         * The matrix is written out with exact 0/±1 entries rather than built from `CGAffineTransform.rotation`:
         * `cos(90°)` on the FPU is `6.12e-17`, not exactly 0, and that residual would blur every sampled pixel along
         * the rotated edge once the letterbox scales it down. Only multiples of 90 are meaningful — no camera reports
         * anything else — so any other value returns the identity and the source extent unchanged, the same
         * defensive default `LivePoseKeypointRotation.rotated` uses rather than guessing a mapping.
         */
        fun uprightTransform(extent: CGRect, degrees: Int): UprightGeometry {
            val width = extent.width
            val height = extent.height
            return when ((degrees % 360 + 360) % 360) {
                90 -> UprightGeometry(
                    CGAffineTransform(a = 0.0, b = -1.0, c = 1.0, d = 0.0, tx = 0.0, ty = width),
                    CGRect(0.0, 0.0, height, width),
                )
                180 -> UprightGeometry(
                    CGAffineTransform(a = -1.0, b = 0.0, c = 0.0, d = -1.0, tx = width, ty = height),
                    CGRect(0.0, 0.0, width, height),
                )
                270 -> UprightGeometry(
                    CGAffineTransform(a = 0.0, b = 1.0, c = -1.0, d = 0.0, tx = height, ty = 0.0),
                    CGRect(0.0, 0.0, height, width),
                )
                else -> UprightGeometry(CGAffineTransform.identity, extent)
            }
        }

        /**
         * Zeroes every byte of [pixelBuffer], row padding included, so the letterbox pad is cleared explicitly before
         * the buffer is handed to the render.
         */
        fun zeroFill(pixelBuffer: PixelBuffer) {
            pixelBuffer.planes.forEachIndexed { index, plane ->
                val buffer = plane.buffer
                val end = minOf(buffer.limit(), plane.offset + plane.rowStride * pixelBuffer.planeHeight(index))
                if (buffer.hasArray()) {
                    buffer.array().fill(0, buffer.arrayOffset() + plane.offset, buffer.arrayOffset() + end)
                } else {
                    for (byte in plane.offset until end) buffer.put(byte, 0)
                }
            }
        }
    }
}

/** Swift's `rounded()`: to the nearest integer, ties away from zero (Kotlin's `round` ties to even). */
internal fun roundedHalfAwayFromZero(value: Double): Double {
    val truncated = truncate(value)
    return if (abs(value - truncated) >= 0.5) truncated + sign(value) else truncated
}
