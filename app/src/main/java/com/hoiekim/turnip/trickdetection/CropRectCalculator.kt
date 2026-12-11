package com.hoiekim.turnip.trickdetection

import com.hoiekim.turnip.foundation.CGPoint
import com.hoiekim.turnip.foundation.CGRect
import com.hoiekim.turnip.foundation.CGSize
import com.hoiekim.turnip.pose.PoseFrameResult
import com.hoiekim.turnip.pose.PoseKeypoint
import kotlinx.serialization.Serializable

/**
 * A rect in the decoded frames' normalized coordinate space, matching the pose keypoints it is built from: both
 * axes run 0-1 across the frame and `y` is measured down from the top edge. [CropRectCalculator.cropRect] keeps its
 * rects inside `[0, 1]` (see `fittedInFrame`); a rect that does reach past the frame renders black beyond it in
 * every consumer.
 *
 * Frames come out of `VideoFrameSampler` in display orientation, so pass `SampledFrame.renderSize` as the pixel size
 * for [CropRectCalculator.cropRect] and [denormalized].
 */
@Serializable
data class NormalizedRect(
    val minX: Float,
    val maxX: Float,
    val minY: Float,
    val maxY: Float,
) {
    val width: Float get() = maxX - minX

    val height: Float get() = maxY - minY

    /**
     * Scales to the rendered frame's pixel dimensions. The origin stays top-left, so a consumer that works in a
     * bottom-left space (OpenGL) flips `y` itself.
     */
    fun denormalized(pixelSize: CGSize): CGRect = CGRect(
        x = minX.toDouble() * pixelSize.width,
        y = minY.toDouble() * pixelSize.height,
        width = width.toDouble() * pixelSize.width,
        height = height.toDouble() * pixelSize.height,
    )
}

/**
 * Air around the athlete beyond [CropRectCalculator.paddingFraction]: what a crop that follows the athlete leaves
 * around them (`AutoFollow`). The sides are measured against the joint box's own width, so the air beside the
 * athlete stays narrower than the athlete is wide; the height is what the crop's ratio gives that width, split more
 * above than below.
 */
data class CropMargin(
    /** The air added on the left and on the right, each, as a fraction of the joint box's width. */
    val sides: Float,
    /**
     * How many times the air below the air above is: an athlete goes up more than down, and a crop with equal air
     * above and below reads as aimed at the floor.
     */
    val topWeight: Float,
) {
    /**
     * How far above the middle of the athlete's box the crop's center sits, as a fraction of the height the crop
     * has over the box: the air split [topWeight] to one.
     */
    val liftFraction: Float get() = (topWeight - 1) / (2 * (topWeight + 1))

    companion object {
        /** No margin beyond [CropRectCalculator.paddingFraction], the same above as below. */
        val tight = CropMargin(sides = 0f, topWeight = 1f)

        /**
         * Auto follow's: four tenths of the joint box's width on each side, which with the static crop's tenth makes
         * half the box's width, and twice as much air above as below.
         */
        val follow = CropMargin(sides = 0.4f, topWeight = 2f)
    }
}

/**
 * Computes the one static rect an exported clip is cropped to, from the pose output of the frames inside a single
 * trick window (docs/DESIGN.md's pipeline step 6).
 *
 * ```kotlin
 * val calculator = CropRectCalculator()
 * // `frame` is the `SampledFrame` the keypoints were measured against. The sampler renders in display
 * // orientation, so this is the transpose of the encoded size on portrait clips.
 * val rect = calculator.cropRect(framesInWindow, renderedPixelSize = frame.renderSize)
 * val pixels = rect?.denormalized(frame.renderSize)
 * ```
 */
data class CropRectCalculator(
    /** Width over height of the exported clip, in pixels. */
    val targetAspectRatio: Float = 9.0f / 16.0f,
    /**
     * Fraction of the athlete's bounding box added to each of its four sides. The keypoints are joints, so the box
     * stops at the eyes, wrists and ankles; a tenth of the box per side reaches the top of the head, the hands and
     * the feet with a little air around them and no more.
     */
    val paddingFraction: Float = 0.1f,
    /**
     * Minimum extent of the athlete's bounding box, as a fraction of the rendered frame's shorter axis. Applied to
     * the raw box before padding: a box smaller than this is not a located athlete — one confident keypoint, or a
     * tight face-only cluster — and without a floor it collapses to a zero-area (or near-zero-area) rect that every
     * later stage preserves, exporting a clip upscaled from a sliver of source pixels. The floor grows the box
     * around its own center, so weakly-posed output still yields a clip instead of a degenerate rect. Measured
     * against the shorter axis so it means the same pixel size on both orientations.
     */
    val minimumExtentFraction: Float = 0.05f,
    /**
     * Air added beside the box on top of [paddingFraction], and how the air above compares with the air below.
     * [CropMargin.tight] for the static rect; Auto follow frames with [CropMargin.follow].
     */
    val margin: CropMargin = CropMargin.tight,
) {
    init {
        require(targetAspectRatio > 0) { "targetAspectRatio is width over height and must be positive" }
        require(paddingFraction >= 0) { "paddingFraction adds to each side and cannot be negative" }
        require(minimumExtentFraction >= 0) { "minimumExtentFraction floors the box extent and cannot be negative" }
        require(margin.sides >= 0) { "a margin adds to each side and cannot be negative" }
        require(margin.topWeight > 0) { "topWeight is a ratio of two margins and must be positive" }
    }

    /** This calculator at another width over height. */
    fun with(targetAspectRatio: Float): CropRectCalculator = copy(targetAspectRatio = targetAspectRatio)

    /** This calculator with another margin. */
    fun with(margin: CropMargin): CropRectCalculator = copy(margin = margin)

    /**
     * `null` when the window holds no keypoint above the confidence threshold, or when the rendered-frame dimensions
     * are unknown — in either case the athlete cannot be located in pixels. A box smaller than
     * [minimumExtentFraction] of the shorter rendered axis is grown to that floor before padding: a one-keypoint or
     * tight-cluster window is not a located athlete, but it still yields a clip rather than a degenerate rect. The
     * result is always [targetAspectRatio] in pixels and stays inside `[0, 1]`: a box larger than the frame shrinks
     * uniformly to fit (see `fittedInFrame`).
     */
    fun cropRect(frames: List<PoseFrameResult>, renderedPixelSize: CGSize): NormalizedRect? =
        cropRect(locatedPoints(frames), renderedPixelSize)

    /**
     * The same rect, around points already located in the frame's normalized space — the clip editor's Auto follow
     * hands in the window's keypoints rotated about the crop center, so the rect frames them as the rotated video
     * shows them. In that rotated space the frame's own edges are no longer axis-aligned, which is what
     * [slidIntoFrame] is for: the slide treats `[0, 1]` as the frame, which is only the frame when nothing is
     * rotated — so the editor passes `false` and slides (or shrinks) the rect into the turned frame itself. `null`
     * for no points or an unknown frame size.
     */
    @JvmName("cropRectAround")
    fun cropRect(points: List<CGPoint>, renderedPixelSize: CGSize, slidIntoFrame: Boolean = true): NormalizedRect? {
        if (!(renderedPixelSize.width > 0 && renderedPixelSize.height > 0)) return null
        val athlete = boundingBox(points) ?: return null

        val flooredBox = flooredToMinimumExtent(athlete, renderedPixelSize)
        val paddedBox = padded(flooredBox)
        val snapped = snappedToTargetRatio(paddedBox, renderedPixelSize)
        return if (slidIntoFrame) fittedInFrame(snapped) else snapped
    }

    private fun boundingBox(points: List<CGPoint>): NormalizedRect? {
        val first = points.firstOrNull() ?: return null
        val firstX = first.x.toFloat()
        val firstY = first.y.toFloat()

        var box = NormalizedRect(minX = firstX, maxX = firstX, minY = firstY, maxY = firstY)
        for (point in points.drop(1)) {
            val x = point.x.toFloat()
            val y = point.y.toFloat()
            box = NormalizedRect(
                minX = minOf(box.minX, x),
                maxX = maxOf(box.maxX, x),
                minY = minOf(box.minY, y),
                maxY = maxOf(box.maxY, y),
            )
        }
        return box
    }

    /**
     * Grows a degenerate or near-coincident box around its own center until both axes clear the minimum extent, so
     * a one-keypoint or tight-cluster window keeps a clip instead of collapsing to a zero-area rect. Measured against
     * the shorter rendered axis so the floor means the same pixel size on both orientations.
     */
    private fun flooredToMinimumExtent(box: NormalizedRect, renderedPixelSize: CGSize): NormalizedRect {
        val shorterAxis = minOf(renderedPixelSize.width, renderedPixelSize.height).toFloat()
        if (!(minimumExtentFraction > 0)) return box
        val minPixels = minimumExtentFraction * shorterAxis
        val minWidth = minPixels / renderedPixelSize.width.toFloat()
        val minHeight = minPixels / renderedPixelSize.height.toFloat()

        var grown = box
        if (grown.width < minWidth) grown = grown.resizedHorizontally(minWidth)
        if (grown.height < minHeight) grown = grown.resizedVertically(minHeight)
        return grown
    }

    /**
     * The box with [paddingFraction] of its width and `margin.sides` more on the left and the right,
     * [paddingFraction] of its height below, and `margin.topWeight` times that above. Each side is a fraction of the
     * box's own extent on that axis, so the same in normalized units as in pixels.
     */
    private fun padded(box: NormalizedRect): NormalizedRect {
        val side = box.width * (paddingFraction + margin.sides)
        val below = box.height * paddingFraction
        return NormalizedRect(
            minX = box.minX - side,
            maxX = box.maxX + side,
            minY = box.minY - below * margin.topWeight,
            maxY = box.maxY + below,
        )
    }

    /**
     * Grows the shorter axis until the rect's *pixel* aspect ratio hits the target: the width around the box center,
     * the height `margin.topWeight` to one above and below it, which is around the center too when the margin is
     * the same on both. The ratio only means anything in pixels: a normalized unit is a fraction of its own axis, so
     * on a 1080x1920 source a normalized square is already 9:16, and a normalized 9:16 rect comes out square on
     * 1920x1080 and 9:16 twice over on 1080x1920.
     */
    private fun snappedToTargetRatio(box: NormalizedRect, renderedPixelSize: CGSize): NormalizedRect {
        val renderedWidth = renderedPixelSize.width.toFloat()
        val renderedHeight = renderedPixelSize.height.toFloat()
        val pixelWidth = box.width * renderedWidth
        val pixelHeight = box.height * renderedHeight
        val widthAtTargetRatio = pixelHeight * targetAspectRatio

        if (pixelWidth < widthAtTargetRatio) {
            return box.resizedHorizontally(widthAtTargetRatio / renderedWidth)
        }
        val height = pixelWidth / targetAspectRatio / renderedHeight
        if (margin.topWeight == 1f) return box.resizedVertically(height)
        val above = (height - box.height) * margin.topWeight / (margin.topWeight + 1)
        return NormalizedRect(
            minX = box.minX,
            maxX = box.maxX,
            minY = box.minY - above,
            maxY = box.minY - above + height,
        )
    }

    /**
     * Brings the rect inside the frame, keeping the ratio just snapped: a rect that fits slides back in, and one
     * longer than the frame on an axis first shrinks about its center — uniformly, so the ratio holds — until it
     * fits, then slides. The rect never reaches past the frame: the crop shows video in every part of it, never the
     * black beyond the frame's edge, which outranks holding every body part (`docs/UIUX.md` § "Clip Detail /
     * Editor") — an athlete crossing more of a landscape frame than a 9:16 crop of its height can hold is cut, not
     * letterboxed.
     */
    private fun fittedInFrame(box: NormalizedRect): NormalizedRect {
        if (!(box.width > 0 && box.height > 0)) return box
        // A uniform pixel scale is the same factor on both normalized axes.
        val shrunk = box.scaled(minOf(1f, 1 / box.width, 1 / box.height))
        val (minX, maxX) = fitted(shrunk.minX, shrunk.maxX)
        val (minY, maxY) = fitted(shrunk.minY, shrunk.maxY)
        return NormalizedRect(minX = minX, maxX = maxX, minY = minY, maxY = maxY)
    }

    private fun fitted(lower: Float, upper: Float): Pair<Float, Float> {
        val size = upper - lower
        if (lower < 0) return 0f to size
        if (upper > 1) return (1 - size) to 1f
        return lower to upper
    }

    companion object {
        /**
         * The keypoints above the confidence threshold across [frames], as normalized points clamped into the frame:
         * the one place the "located" rule lives, for both entry points above. A joint the model places past the
         * frame's edge (`PoseKeypoint`'s pad-region values) is a body part the crop can't show anyway, so it counts as
         * sitting on the edge rather than pulling the box out past the frame.
         */
        fun locatedPoints(frames: List<PoseFrameResult>): List<CGPoint> = frames.flatMap { frame ->
            frame.keypoints
                .filter { it.confidence > PoseKeypoint.confidenceThreshold }
                .map {
                    CGPoint(
                        x = minOf(maxOf(it.x.toDouble(), 0.0), 1.0),
                        y = minOf(maxOf(it.y.toDouble(), 0.0), 1.0),
                    )
                }
        }
    }
}

private val NormalizedRect.centerX: Float get() = (minX + maxX) / 2

private val NormalizedRect.centerY: Float get() = (minY + maxY) / 2

private fun NormalizedRect.scaled(factor: Float): NormalizedRect =
    resizedHorizontally(width * factor).resizedVertically(height * factor)

private fun NormalizedRect.resizedHorizontally(width: Float): NormalizedRect =
    NormalizedRect(minX = centerX - width / 2, maxX = centerX + width / 2, minY = minY, maxY = maxY)

private fun NormalizedRect.resizedVertically(height: Float): NormalizedRect =
    NormalizedRect(minX = minX, maxX = maxX, minY = centerY - height / 2, maxY = centerY + height / 2)
