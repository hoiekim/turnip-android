package com.hoiekim.turnip.trickdetection

import com.hoiekim.turnip.foundation.CGPoint
import com.hoiekim.turnip.foundation.CGSize
import com.hoiekim.turnip.foundation.TimeInterval
import com.hoiekim.turnip.pose.PoseFrameResult
import kotlin.math.abs
import kotlin.math.exp

/** Where the crop sits at one moment of a trick window, in the decoded frames' normalized space. */
data class CropKeyframe(
    val time: TimeInterval,
    val rect: NormalizedRect,
)

/**
 * One pose sample's athlete as the follow crop sees it, its joint box de-spiked
 * ([CropPathCalculator.despikeSamples]), in the decoded frames' normalized space.
 */
data class CropPathAthlete(
    val time: TimeInterval,
    /** The located joints' bounding box. */
    val joints: NormalizedRect,
    /**
     * The rect the static calculator would draw around those joints — its padding, floor and aspect ratio — not
     * slid into the frame: the room the athlete needs at this moment.
     */
    val room: NormalizedRect,
)

/**
 * A crop that moves over a trick window to follow the athlete, one keyframe per pose sample. Every keyframe holds a
 * rect of the same size, so the clip never zooms partway through. It is analysis output: Auto follow reduces it to
 * the few keyframes a follow crop is drawn from (`AutoFollow`).
 */
data class CropPath(
    /** In time order; never empty. */
    val keyframes: List<CropKeyframe>,
) {
    /** True when the crop never moves — an athlete who stays put gets a still frame, the same as a static crop. */
    val isStatic: Boolean get() = keyframes.all { it.rect == keyframes[0].rect }

    /**
     * The crop at [time]: linear between the keyframes either side, held at the first or last keyframe outside the
     * path's span.
     */
    fun rect(time: TimeInterval): NormalizedRect {
        check(keyframes.isNotEmpty()) { "a crop path always holds at least one keyframe" }
        val first = keyframes.first()
        val last = keyframes.last()
        if (time <= first.time) return first.rect
        if (time >= last.time) return last.rect
        val nextIndex = keyframes.indexOfFirst { it.time > time }.takeIf { it >= 0 } ?: (keyframes.size - 1)
        val before = keyframes[nextIndex - 1]
        val after = keyframes[nextIndex]
        val span = after.time - before.time
        val progress = if (span > 0) ((time - before.time) / span).toFloat() else 1f
        return NormalizedRect(
            minX = before.rect.minX + (after.rect.minX - before.rect.minX) * progress,
            maxX = before.rect.maxX + (after.rect.maxX - before.rect.maxX) * progress,
            minY = before.rect.minY + (after.rect.minY - before.rect.minY) * progress,
            maxY = before.rect.maxY + (after.rect.maxY - before.rect.maxY) * progress,
        )
    }
}

/**
 * Computes a crop that follows the athlete through one trick window — the moving counterpart of
 * [CropRectCalculator]'s one static rect (docs/DESIGN.md's pipeline step 6).
 *
 * ```kotlin
 * val calculator = CropPathCalculator()
 * val path = calculator.cropPath(framesInWindow, renderedPixelSize = frame.renderSize)
 * val rectHalfwayThrough = path?.rect((window.startTime + window.endTime) / 2)
 * ```
 *
 * The path has one keyframe per pose sample. Three rules shape it:
 * - **One size for the whole clip**: the largest rect [rectCalculator] would draw around any single sample, so the
 *   athlete fits every moment and the clip never zooms.
 * - **Smoothed, not chased**: each sample's athlete center comes from a line fitted through its neighbours under a
 *   Gaussian in time. The whole window is known up front, so the fit looks ahead as far as it looks back and the
 *   crop moves with the athlete rather than trailing them.
 * - **Still unless the athlete moves**: when the smoothed track stays within [stillnessFraction] of the crop's size,
 *   the crop does not move at all.
 *
 * Two corrections then apply to each keyframe, in this order: the crop shifts just far enough to keep that sample's
 * located joints inside it, and then slides inside the frame, which wins when the two disagree.
 *
 * Before any of it, each sample's joint box is de-spiked ([despikeSamples]): a misplaced joint or a second person's
 * limb widens one detection's box, and a path that followed it would jerk toward it for one sample and back.
 */
data class CropPathCalculator(
    /**
     * Draws the per-sample rect whose size and center the path is built from, so a path frames the athlete with the
     * same padding, floor and aspect ratio as a static crop.
     */
    val rectCalculator: CropRectCalculator = CropRectCalculator(),
    /**
     * Standard deviation, in seconds, of the Gaussian that weights each center's neighbours. Seconds rather than
     * samples, so the analysis granularity setting changes how finely the athlete is sampled and not how smoothly the
     * crop moves.
     */
    val smoothingSeconds: TimeInterval = 0.4,
    /**
     * How far the smoothed track may wander, as a fraction of the crop's size on each axis, before the crop follows
     * it. Below this the athlete is standing still and the movement is keypoint jitter, which a moving crop would
     * turn into camera shake.
     */
    val stillnessFraction: Float = 0.1f,
    /**
     * How many located samples' joint boxes each one's box is the median of, edge by edge, centered on it. Counted in
     * samples rather than seconds, unlike the smoothing: what it removes is a single bad detection, whatever the
     * analysis granularity. A median rather than an average, so one outlier moves nothing at all. 1 leaves the boxes
     * as detected.
     */
    val despikeSamples: Int = 5,
) {
    init {
        require(smoothingSeconds > 0) { "smoothingSeconds is a Gaussian's standard deviation and must be positive" }
        require(stillnessFraction >= 0) { "stillnessFraction is a distance and cannot be negative" }
        require(despikeSamples >= 1 && despikeSamples % 2 == 1) { "despikeSamples is an odd window, centered" }
    }

    /**
     * Each frame's athlete, in time order, the same samples [cropPath] is built from: `null` for a frame that located
     * no keypoint, and all `null` when the rendered frame size is unknown.
     */
    fun athletes(frames: List<PoseFrameResult>, renderedPixelSize: CGSize): List<CropPathAthlete?> {
        if (!(renderedPixelSize.width > 0 && renderedPixelSize.height > 0)) {
            return List(frames.size) { null }
        }
        return despikedSamples(frames).map { sample ->
            locatedSample(sample, renderedPixelSize)?.let {
                CropPathAthlete(time = it.time, joints = it.joints, room = rect(it.center, it.size))
            }
        }
    }

    /**
     * `null` when no frame holds a keypoint above the confidence threshold, or when the rendered frame size is
     * unknown. Otherwise one keyframe per frame, in time order — a frame with no located keypoint still gets one,
     * placed by its neighbours — or, before the first located sample or after the last, holding that end's keyframe.
     */
    fun cropPath(frames: List<PoseFrameResult>, renderedPixelSize: CGSize): CropPath? {
        if (!(renderedPixelSize.width > 0 && renderedPixelSize.height > 0)) return null
        val samples = despikedSamples(frames)
        val located = samples.mapNotNull { locatedSample(it, renderedPixelSize) }
        if (located.isEmpty()) return null

        val size = cropSize(located)
        // Evaluated inside the located span only: extending the fitted line past its ends would turn the last
        // samples' jitter into a pan, and into a false reading of movement below.
        val spanStart = located[0].time
        val spanEnd = located[located.size - 1].time
        val smoothed = samples.map { sample ->
            smoothedCenter(minOf(maxOf(sample.time, spanStart), spanEnd), located)
        }
        val centers = if (isStill(smoothed, size)) {
            val still = unionCenter(located, renderedPixelSize)
            List(samples.size) { still }
        } else {
            smoothed
        }

        val keyframes = samples.zip(centers) { sample, center ->
            val kept = sample.joints?.let { shifted(center, it, size) } ?: center
            val framed = slidIntoFrame(kept, size)
            CropKeyframe(time = sample.time, rect = rect(framed, size))
        }.toMutableList()
        // Outside the located span nothing new is known about the athlete, so the crop holds the end keyframe
        // exactly, containment shift included, rather than stepping back off it.
        val firstLocated = samples.indexOfFirst { it.joints != null }
        val lastLocated = samples.indexOfLast { it.joints != null }
        if (firstLocated >= 0 && lastLocated >= 0) {
            for (index in keyframes.indices) {
                if (index < firstLocated || index > lastLocated) {
                    val held = keyframes[if (index < firstLocated) firstLocated else lastLocated].rect
                    keyframes[index] = CropKeyframe(time = keyframes[index].time, rect = held)
                }
            }
        }
        return CropPath(keyframes = keyframes.toList())
    }

    private fun despikedSamples(frames: List<PoseFrameResult>): List<Sample> = despiked(
        frames
            .sortedBy { it.timestamp }
            .map { Sample(time = it.timestamp, joints = jointBox(it)) },
        width = despikeSamples,
    )

    private data class Sample(
        val time: TimeInterval,
        /** The located joints' bounding box; `null` when the frame located none. */
        val joints: NormalizedRect?,
    )

    private data class LocatedSample(
        val time: TimeInterval,
        val center: Point,
        val joints: NormalizedRect,
        val size: Size,
    )

    private data class Point(val x: Float, val y: Float)

    private data class Size(val width: Float, val height: Float)

    private fun locatedSample(sample: Sample, renderedPixelSize: CGSize): LocatedSample? {
        val joints = sample.joints ?: return null
        val corners = listOf(
            CGPoint(x = joints.minX.toDouble(), y = joints.minY.toDouble()),
            CGPoint(x = joints.maxX.toDouble(), y = joints.maxY.toDouble()),
        )
        val rect = rectCalculator.cropRect(corners, renderedPixelSize, slidIntoFrame = false) ?: return null
        return LocatedSample(
            time = sample.time,
            center = Point(x = (rect.minX + rect.maxX) / 2, y = (rect.minY + rect.maxY) / 2),
            joints = joints,
            size = Size(width = rect.width, height = rect.height),
        )
    }

    /**
     * The largest per-sample rect, shrunk uniformly to fit inside the frame. Every per-sample rect has the same pixel
     * aspect ratio, so the widest is also the tallest.
     */
    private fun cropSize(located: List<LocatedSample>): Size {
        val widest = located.map { it.size }.maxByOrNull { it.width } ?: Size(width = 1f, height = 1f)
        val fit = minOf(1f, 1 / widest.width, 1 / widest.height)
        return Size(width = widest.width * fit, height = widest.height * fit)
    }

    /**
     * The athlete center at [time], from a line fitted through the located centers by weighted least squares under a
     * Gaussian in time. A weighted line rather than a weighted average, because an average is one-sided at the
     * window's ends and drags the crop toward the middle of the motion; a line follows steady motion exactly, ends
     * included.
     */
    private fun smoothedCenter(time: TimeInterval, located: List<LocatedSample>): Point {
        val twoVariance = 2 * smoothingSeconds * smoothingSeconds
        val sums = FitSums()
        for (sample in located) {
            val offset = sample.time - time
            sums.add(offset = offset, sampleWeight = exp(-offset * offset / twoVariance), center = sample.center)
        }
        // In the middle of a run of unlocated samples longer than ~77 standard deviations, ~38 from the located
        // samples on either side, every weight underflows to zero and there is nothing to fit.
        if (!(sums.weight > 0)) {
            val nearest = located.minByOrNull { abs(it.time - time) } ?: located[0]
            return nearest.center
        }
        return sums.intercept
    }

    /** Running sums for a weighted least-squares line through centers against time offset. */
    private class FitSums {
        var weight: Double = 0.0
        var weightedOffset: Double = 0.0
        var weightedOffsetSquared: Double = 0.0
        var x: Double = 0.0
        var y: Double = 0.0
        var offsetX: Double = 0.0
        var offsetY: Double = 0.0

        fun add(offset: TimeInterval, sampleWeight: Double, center: Point) {
            weight += sampleWeight
            weightedOffset += sampleWeight * offset
            weightedOffsetSquared += sampleWeight * offset * offset
            x += sampleWeight * center.x.toDouble()
            y += sampleWeight * center.y.toDouble()
            offsetX += sampleWeight * offset * center.x.toDouble()
            offsetY += sampleWeight * offset * center.y.toDouble()
        }

        /**
         * The fitted line's value at offset zero. With every weight on one instant there is no slope to fit, and the
         * weighted average is the answer.
         */
        val intercept: Point
            get() {
                val determinant = weight * weightedOffsetSquared - weightedOffset * weightedOffset
                if (!(determinant > 1e-12 * weight * weight)) {
                    return Point(x = (x / weight).toFloat(), y = (y / weight).toFloat())
                }
                return Point(
                    x = ((weightedOffsetSquared * x - weightedOffset * offsetX) / determinant).toFloat(),
                    y = ((weightedOffsetSquared * y - weightedOffset * offsetY) / determinant).toFloat(),
                )
            }
    }

    private fun isStill(centers: List<Point>, size: Size): Boolean {
        val xValues = centers.map { it.x }
        val yValues = centers.map { it.y }
        val minX = xValues.minOrNull() ?: return true
        val maxX = xValues.maxOrNull() ?: return true
        val minY = yValues.minOrNull() ?: return true
        val maxY = yValues.maxOrNull() ?: return true
        return maxX - minX <= stillnessFraction * size.width && maxY - minY <= stillnessFraction * size.height
    }

    /**
     * Where a still crop centers: on the rect [rectCalculator] draws around every located joint across the window at
     * once, as the static crop does. That is the joints' own middle unless the calculator's margin leaves more air
     * above them than below.
     */
    private fun unionCenter(located: List<LocatedSample>, renderedPixelSize: CGSize): Point {
        val boxes = located.map { it.joints }
        val minX = boxes.minOfOrNull { it.minX } ?: 0f
        val maxX = boxes.maxOfOrNull { it.maxX } ?: 1f
        val minY = boxes.minOfOrNull { it.minY } ?: 0f
        val maxY = boxes.maxOfOrNull { it.maxY } ?: 1f
        val corners = listOf(
            CGPoint(x = minX.toDouble(), y = minY.toDouble()),
            CGPoint(x = maxX.toDouble(), y = maxY.toDouble()),
        )
        val rect = rectCalculator.cropRect(corners, renderedPixelSize, slidIntoFrame = false)
            ?: return Point(x = (minX + maxX) / 2, y = (minY + maxY) / 2)
        return Point(x = (rect.minX + rect.maxX) / 2, y = (rect.minY + rect.maxY) / 2)
    }

    private companion object {
        /**
         * Each located sample's joint box replaced by the median, edge by edge, of the boxes of the [width] located
         * samples centered on it. Near the window's ends the window shrinks on both sides alike, down to the end
         * sample alone: a lopsided one would hand an end sample its neighbour's box and shift the path where it
         * starts and stops. Samples that located nothing are skipped over, not counted as empty boxes.
         */
        fun despiked(samples: List<Sample>, width: Int): List<Sample> {
            if (width <= 1) return samples
            val located = samples.indices.filter { samples[it].joints != null }
            val result = samples.toMutableList()
            for ((position, index) in located.withIndex()) {
                val reach = minOf(width / 2, position, located.size - 1 - position)
                val boxes = located.subList(position - reach, position + reach + 1).mapNotNull { samples[it].joints }
                result[index] = Sample(
                    time = samples[index].time,
                    joints = NormalizedRect(
                        minX = median(boxes.map { it.minX }),
                        maxX = median(boxes.map { it.maxX }),
                        minY = median(boxes.map { it.minY }),
                        maxY = median(boxes.map { it.maxY }),
                    ),
                )
            }
            return result
        }

        /** The middle value; the upper of the two middle ones for an even count. */
        fun median(values: List<Float>): Float {
            val sorted = values.sorted()
            return sorted[sorted.size / 2]
        }

        fun jointBox(frame: PoseFrameResult): NormalizedRect? {
            val points = CropRectCalculator.locatedPoints(listOf(frame))
            if (points.isEmpty()) return null
            val xValues = points.map { it.x.toFloat() }
            val yValues = points.map { it.y.toFloat() }
            return NormalizedRect(
                minX = xValues.minOrNull() ?: 0f,
                maxX = xValues.maxOrNull() ?: 0f,
                minY = yValues.minOrNull() ?: 0f,
                maxY = yValues.maxOrNull() ?: 0f,
            )
        }

        fun shifted(center: Point, joints: NormalizedRect, size: Size): Point = Point(
            x = shifted(center.x, joints.minX, joints.maxX, size.width),
            y = shifted(center.y, joints.minY, joints.maxY, size.height),
        )

        /**
         * The nearest center whose span of [length] covers `lower...upper`; a range longer than the span centers on
         * it, cutting both ends evenly.
         */
        fun shifted(center: Float, lower: Float, upper: Float, length: Float): Float {
            val half = length / 2
            if (upper - lower > length) return (lower + upper) / 2
            if (lower < center - half) return lower + half
            if (upper > center + half) return upper - half
            return center
        }

        fun slidIntoFrame(center: Point, size: Size): Point = Point(
            x = minOf(maxOf(center.x, size.width / 2), 1 - size.width / 2),
            y = minOf(maxOf(center.y, size.height / 2), 1 - size.height / 2),
        )

        fun rect(center: Point, size: Size): NormalizedRect = NormalizedRect(
            minX = center.x - size.width / 2,
            maxX = center.x + size.width / 2,
            minY = center.y - size.height / 2,
            maxY = center.y + size.height / 2,
        )
    }
}
