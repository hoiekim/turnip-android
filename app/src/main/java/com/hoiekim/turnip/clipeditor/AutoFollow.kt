package com.hoiekim.turnip.clipeditor

import com.hoiekim.turnip.foundation.CGAffineTransform
import com.hoiekim.turnip.foundation.CGFloat
import com.hoiekim.turnip.foundation.CGPoint
import com.hoiekim.turnip.foundation.CGRect
import com.hoiekim.turnip.foundation.CGSize
import com.hoiekim.turnip.foundation.TimeInterval
import com.hoiekim.turnip.pose.PoseFrameResult
import com.hoiekim.turnip.trickdetection.CropMargin
import com.hoiekim.turnip.trickdetection.CropPath
import com.hoiekim.turnip.trickdetection.CropPathCalculator
import com.hoiekim.turnip.trickdetection.CropRectCalculator
import com.hoiekim.turnip.trickdetection.TrickWindow
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Auto follow (`docs/UIUX.md` § "Clip Detail / Editor"): frames the athlete through a window at one turn for the
 * whole clip, as a follow crop of a few keyframes.
 *
 * The pipeline's follow path (`CropPathCalculator`) is analysis output, one center per pose sample. Each sample also
 * gets a zoom of its own ([ZoomEnvelope]): the room the athlete needs over a moment, with half the width of the
 * athlete's box of air on each side and twice as much air above as below (`CropMargin.follow`), smoothed so the crop
 * changes as the athlete comes closer or moves away rather than with every tuck. The frame often can't give that
 * much, and then the crop is as wide as the frame allows and the air it does have is split the same way. Nobody
 * edits forty keyframes with a thumb, so the samples are reduced: keyframes start where the crop starts and stops
 * moving, and one more goes in at the worst sample until the curves through them ([FollowPath]) never show beyond
 * the frame, keep every joint each sample's own crop kept, stray from no sample's center by more than
 * [driftTolerance] of the crop's width, and from no sample's zoom by more than the envelope's `zoomTolerance`.
 * Showing beyond the frame comes first, then a cut limb, since both are worse than a lagging crop. No two keyframes
 * sit closer than [keyframeSpacing], so a sample that would need one nearer than that goes without: where the curve
 * then cuts a joint that sample's own crop kept, the keyframes either side zoom out until it doesn't
 * (`widenedToHold`), and where it shows beyond the frame, they move in (`heldInsideFrame`). Last, the keyframes reach
 * within [endReach] of the clip's start and end (`reachingEnds`), so the follow lane always has a diamond near each
 * end.
 */
data class AutoFollow(
    /**
     * The least time between two of Auto follow's keyframes, a second: near enough for the curve to follow the
     * athlete through a trick rather than zoom out over it (`widenedToHold`), far enough apart that the follow lane
     * shows diamonds each worth adjusting by hand rather than a cluster. The two that start and stop the crop's
     * movement are spread into the holds either side to sit this far apart, or as far apart as the window's samples
     * reach when it is shorter. Keyframes the user adds aren't bound by it, and neither are the ones `reachingEnds`
     * puts at the clip's ends.
     */
    val keyframeSpacing: TimeInterval = 1.0,
    /**
     * Frames each sample with Auto follow's margin, `CropMargin.follow`, rather than the static crop's tenth of the
     * athlete's box: a crop that tight around someone moving cuts close.
     */
    val pathCalculator: CropPathCalculator =
        CropPathCalculator(rectCalculator = CropRectCalculator(margin = CropMargin.follow)),
    /**
     * The tightest crop Auto follow chooses, as the longer side of the source region it shows, in displayed pixels:
     * export renders a follow clip at its crop rect's size, so a tighter region is enlarged into it and goes soft. A
     * pinch isn't bound by it.
     */
    val tightestLongerSide: CGFloat = 768.0,
    /**
     * The marker's width over height, which the follow crop's box keeps. Set it through [shaped], which fits the
     * athlete's own rects at the same ratio.
     */
    val aspectRatio: CGFloat = FollowCrop.defaultAspectRatio,
    val zoom: ZoomEnvelope = ZoomEnvelope(),
) {
    /**
     * This fit for a crop of `aspectRatio`: the follow crop's box, and the athlete's own rects the zoom's room and a
     * still crop's framing are measured from, both take that shape.
     */
    fun shaped(aspectRatio: CGFloat): AutoFollow {
        if (aspectRatio == this.aspectRatio || !(aspectRatio > 0)) return this
        return copy(
            pathCalculator = CropPathCalculator(
                rectCalculator = pathCalculator.rectCalculator.with(targetAspectRatio = aspectRatio.toFloat()),
                smoothingSeconds = pathCalculator.smoothingSeconds,
                stillnessFraction = pathCalculator.stillnessFraction,
                despikeSamples = pathCalculator.despikeSamples,
            ),
            aspectRatio = aspectRatio,
        )
    }

    /** Auto follow's crop and whether it moves at all. */
    data class Fit(
        val crop: FollowCrop,
        /**
         * False when the crop holds one framing — the athlete stays put, or a portrait take leaves the crop no room:
         * "Nothing to follow".
         */
        val moves: Boolean,
    )

    /**
     * The fit for `frames` (the window's pose samples) on a clip whose crop rect is `cropRect`, both in the displayed
     * frame's pixels (`videoSize`), turned by `rotationRadians` throughout. Each sample's zoom comes from the
     * envelope, no wider than the turned crop can be inside the frame and no tighter than [tightestLongerSide]. The
     * keyframes reach within [endReach] of `window`'s start and end, the clip's own, or of the first and last frames'
     * moments without one (`reachingEnds`). `null` when no frame located a joint.
     */
    fun fit(
        frames: List<PoseFrameResult>,
        cropRect: CGRect,
        videoSize: CGSize,
        rotationRadians: Double,
        window: TrickWindow? = null,
    ): Fit? {
        val sorted = frames.sortedBy { it.timestamp }
        if (!(videoSize.width > 0 && videoSize.height > 0)) return null
        val first = sorted.firstOrNull() ?: return null
        val last = sorted.last()
        val path = pathCalculator.cropPath(sorted, videoSize) ?: return null
        val clip = window?.let { it.startTime..max(it.startTime, it.endTime) } ?: first.timestamp..last.timestamp
        val marker = ClipEditorViewModel.markerBox(cropRect, aspectRatio)
        if (!(marker.width > 0 && marker.height > 0)) return null
        val ratio = marker.width / marker.height
        val widest = widestFitting(ratio, rotationRadians, videoSize)
        val tightest = min(tightestLongerSide / max(1.0, 1 / ratio), widest)
        val samples = samples(path, sorted, marker, tightest..widest, rotationRadians, videoSize)
        val resting = CGPoint(videoSize.width / 2, videoSize.height / 2)
        val moving = movingRange(samples)
        if (moving == null) {
            val still = stillCrop(sorted, samples, cropRect, videoSize, rotationRadians, tightest..widest, resting)
            return Fit(crop = still.copy(keyframes = reachingEnds(still.keyframes, clip)), moves = false)
        }
        val kept = reduced(samples, moving, marker, rotationRadians, videoSize)
        val widened = widenedToHold(
            kept.map {
                FollowKeyframe(
                    time = samples[it].time,
                    center = samples[it].center,
                    scale = samples[it].scale,
                    rotationRadians = rotationRadians,
                )
            },
            samples,
            marker,
            widestScale = ClipEditorViewModel.clampedScale(marker.width / widest),
            rotationRadians = rotationRadians,
            frame = videoSize,
        )
        val held = heldInsideFrame(widened, marker, rotationRadians, videoSize)
        val keyframes = reachingEnds(held, clip)
            .map { FollowKeyframe(time = it.time, framing = it.framing, isAuto = true) }
        val restingFraming = FollowFraming(
            center = resting,
            scale = samples[kept[0]].scale,
            rotationRadians = rotationRadians,
        )
        return Fit(
            crop = FollowCrop(
                keyframes = keyframes,
                resting = restingFraming,
                isAutoFollow = true,
                aspectRatio = aspectRatio,
            ),
            moves = true,
        )
    }

    /**
     * One sample per pose frame: its zoom from the envelope, clamped to `widths`, and the path's center lowered
     * where a crop narrower than the athlete's room would leave too much of its air above them (`lowered`), shifted
     * to hold that frame's de-spiked joints in its own crop and slid inside the frame.
     */
    private fun samples(
        path: CropPath,
        frames: List<PoseFrameResult>,
        marker: CGRect,
        widths: ClosedFloatingPointRange<CGFloat>,
        rotationRadians: Double,
        videoSize: CGSize,
    ): List<Sample> {
        val ratio = marker.width / marker.height
        val athletes = pathCalculator.athletes(frames, videoSize)
        val envelope = zoom.widths(
            times = frames.map { it.timestamp },
            needs = athletes.map { athlete ->
                athlete?.let { (it.room.maxX - it.room.minX).toDouble() * videoSize.width }
            },
        )
        return path.keyframes.zip(frames).mapIndexed { index, (keyframe, frame) ->
            val width = min(max(envelope[index], widths.start), widths.endInclusive)
            val scale = ClipEditorViewModel.clampedScale(marker.width / width)
            val box = CGSize(marker.width / scale, marker.width / scale / ratio)
            val rect = keyframe.rect
            var center = CGPoint(
                (rect.minX + rect.maxX).toDouble() / 2 * videoSize.width,
                (rect.minY + rect.maxY).toDouble() / 2 * videoSize.height,
            )
            val joints = athletes[index]?.joints?.denormalized(videoSize)
            if (joints != null) {
                center = shifted(lowered(center, joints, box), joints, box)
            }
            Sample(
                time = keyframe.time,
                center = slidIntoFrame(center, box, rotationRadians, videoSize),
                scale = scale,
                joints = jointCorners(frame, videoSize),
            )
        }
    }

    /**
     * What a clip in Follow shows before it has a follow crop of its own: Auto follow's fit for its window at
     * `rotationRadians`, or the whole frame ([FollowCrop.Companion.wholeFrame]) when nothing in the window was
     * located. Pure, so the Clip List and the editor work out the same crop for the same clip.
     */
    fun defaultCrop(
        poseFrames: List<PoseFrameResult>,
        window: TrickWindow,
        cropRect: CGRect,
        videoSize: CGSize,
        rotationRadians: Double = 0.0,
    ): FollowCrop {
        val framesInWindow = poseFrames.filter { it.timestamp >= window.startTime && it.timestamp <= window.endTime }
        return fit(framesInWindow, cropRect, videoSize, rotationRadians, window)?.crop
            ?: FollowCrop.wholeFrame(cropRect, videoSize, rotationRadians, aspectRatio)
    }

    private class Sample(
        val time: TimeInterval,
        val center: CGPoint,
        val scale: CGFloat,
        /** The located joints' bounding-box corners, in displayed pixels; empty when the sample located none. */
        val joints: List<CGPoint>,
    )

    /**
     * From the last sample of the crop's opening hold to the first of its closing hold: the stretch where it moves or
     * zooms. `null` when it never does.
     */
    private fun movingRange(samples: List<Sample>): IntRange? {
        val opening = samples.firstOrNull() ?: return null
        val closing = samples.last()
        fun holds(sample: Sample, end: Sample): Boolean = sample.center == end.center && sample.scale == end.scale
        val firstMove = samples.indexOfFirst { !holds(it, opening) }
        val lastMove = samples.indexOfLast { !holds(it, closing) }
        if (firstMove < 0 || lastMove < 0) return null
        return (firstMove - 1)..(lastMove + 1)
    }

    /**
     * One keyframe, mid-window, framing the whole window's joints at once (`ClipEditorViewModel.autoCropAdjustment`)
     * with Auto follow's margin, within the zoom Auto follow allows.
     */
    private fun stillCrop(
        frames: List<PoseFrameResult>,
        samples: List<Sample>,
        cropRect: CGRect,
        videoSize: CGSize,
        rotationRadians: Double,
        widths: ClosedFloatingPointRange<CGFloat>,
        resting: CGPoint,
    ): FollowCrop {
        val middle = samples[samples.size / 2]
        var center = middle.center
        var scale = middle.scale
        val fit = ClipEditorViewModel.autoCropAdjustment(
            normalizedKeypoints = CropRectCalculator.locatedPoints(frames),
            cropRect = cropRect,
            videoSize = videoSize,
            rotationRadians = rotationRadians,
            calculator = pathCalculator.rectCalculator,
        )
        if (fit != null) {
            val marker = ClipEditorViewModel.markerBox(cropRect, aspectRatio)
            val width = min(max(marker.width / fit.scale, widths.start), widths.endInclusive)
            scale = ClipEditorViewModel.clampedScale(marker.width / width)
            val box = CGSize(marker.width / scale, marker.height / scale)
            center = FramingConversion.followCenter(fit, CGPoint(cropRect.midX, cropRect.midY))
            val joints = bounds(samples.flatMap { it.joints })
            if (joints != null) {
                center = lowered(center, joints, box)
            }
            center = slidIntoFrame(center, box, rotationRadians, videoSize)
        }
        return FollowCrop(
            keyframes = listOf(
                FollowKeyframe(
                    time = middle.time,
                    framing = FollowFraming(center = center, scale = scale, rotationRadians = rotationRadians),
                    isAuto = true,
                ),
            ),
            resting = FollowFraming(center = resting, scale = scale, rotationRadians = rotationRadians),
            isAutoFollow = true,
            aspectRatio = aspectRatio,
        )
    }

    /**
     * `center` moved down until the air above the athlete is no more than the margin's share of the crop's spare
     * height, the height of `box` over `joints`, plus [liftTolerance] of it. The path's centers sit above the
     * athlete's middle by the margin's share of their own room's spare height (`CropMargin.liftFraction`). A crop as
     * large as that room is left alone; one the frame holds narrower would keep the whole lift and put nearly all of
     * the little air it has above the athlete. Unchanged when the margin is the same above and below.
     */
    private fun lowered(center: CGPoint, joints: CGRect, box: CGSize): CGPoint {
        val margin = pathCalculator.rectCalculator.margin
        if (margin.topWeight == 1f) return center
        val spare = max(box.height - joints.height, 0.0)
        val lift = spare * (margin.liftFraction.toDouble() + liftTolerance)
        return CGPoint(center.x, max(center.y, joints.midY - lift))
    }

    private fun reduced(
        samples: List<Sample>,
        moving: IntRange,
        marker: CGRect,
        rotationRadians: Double,
        frame: CGSize,
    ): List<Int> {
        fun box(scale: CGFloat): CGSize = CGSize(marker.width / scale, marker.height / scale)
        val span = spread(moving, samples)
        val kept = mutableListOf(span.first, span.last)
        fun isSpaced(index: Int): Boolean =
            kept.all { abs(samples[it].time - samples[index].time) >= keyframeSpacing - 1e-6 }
        val held = samples.map { overflow(it.joints, it.center, box(it.scale), rotationRadians) <= 1e-6 }
        val zoomTolerance = ln(1 + zoom.zoomTolerance)
        while (true) {
            val path = FollowPath(
                keyframes = kept.map {
                    FollowKeyframe(
                        time = samples[it].time,
                        center = samples[it].center,
                        scale = samples[it].scale,
                        rotationRadians = rotationRadians,
                    )
                },
                resting = FollowFraming(center = samples[span.first].center, scale = 1.0, rotationRadians = 0.0),
            )
            // The worst sample by each check, in the order the checks rank: beyond the frame, a cut joint, the
            // drift, the zoom.
            val worstIndex = IntArray(4) { -1 }
            val worstAmount = DoubleArray(4)
            fun note(rank: Int, index: Int, amount: CGFloat) {
                if (amount > (if (worstIndex[rank] >= 0) worstAmount[rank] else 0.0)) {
                    worstIndex[rank] = index
                    worstAmount[rank] = amount
                }
            }
            for (index in span) {
                if (!isSpaced(index)) continue
                val sample = samples[index]
                val framing = path.framing(sample.time)
                val size = box(framing.scale)
                val outside = outsideFrame(framing.center, size, rotationRadians, frame)
                if (outside > 0.5) note(0, index, outside)
                if (held[index]) {
                    val cut = overflow(sample.joints, framing.center, size, rotationRadians)
                    if (cut > 1e-6) note(1, index, cut)
                }
                val drift = hypot(framing.center.x - sample.center.x, framing.center.y - sample.center.y) / size.width
                if (drift > driftTolerance) note(2, index, drift)
                val stray = abs(ln(framing.scale / sample.scale))
                if (stray > zoomTolerance) note(3, index, stray)
            }
            val next = worstIndex.firstOrNull { it >= 0 } ?: return kept
            kept.add(next)
            kept.sort()
        }
    }

    /**
     * `moving`, spread into the holds either side until its two ends are [keyframeSpacing] apart, evenly where the
     * samples allow; every sample when they span less than that. The samples outside `moving` hold its ends'
     * framings, so the keyframes there frame the same and the crop only takes longer over the move.
     */
    private fun spread(moving: IntRange, samples: List<Sample>): IntRange {
        val start = samples[moving.first].time
        val end = samples[moving.last].time
        val shortfall = keyframeSpacing - (end - start)
        if (!(shortfall > 0)) return moving
        val first = samples[0].time
        val last = samples[samples.size - 1].time
        if (!(last - first > keyframeSpacing)) return 0..(samples.size - 1)
        var lower = start - shortfall / 2
        var upper = end + shortfall / 2
        if (lower < first) {
            upper += first - lower
            lower = first
        }
        if (upper > last) {
            lower -= upper - last
            upper = last
        }
        val lowerIndex = samples.indexOfLast { it.time <= lower + 1e-9 }.takeIf { it >= 0 } ?: 0
        val upperIndex = samples.indexOfFirst { it.time >= upper - 1e-9 }.takeIf { it >= 0 } ?: (samples.size - 1)
        return min(lowerIndex, moving.first)..max(upperIndex, moving.last)
    }

    companion object {
        /**
         * How far the curve may stray from a sample's own center, as a fraction of the crop's width, before a
         * keyframe goes in at that sample.
         */
        const val driftTolerance: CGFloat = 0.1

        /**
         * The farthest Auto follow's first keyframe may sit after the clip's start, and its last before the clip's
         * end, a second: past it, a keyframe goes in at that end. With the crop holding still there, the framing is
         * set by a keyframe deep in the clip, and changing the opening or closing framing would take finding that
         * keyframe or adding one.
         */
        const val endReach: TimeInterval = 1.0

        /**
         * How much more of a crop's spare height than the margin's own split may lie above the athlete, as a
         * fraction of that spare height, before `lowered` moves the crop.
         */
        const val liftTolerance: CGFloat = 0.1

        /**
         * `keyframes` reaching within [endReach] of `clip`'s start and end: where the first sits further than that
         * after the start, one more at the start with the first's framing, and where the last sits further than that
         * before the end, one more at the end with the last's. The crop holds still before the first keyframe and
         * after the last, and between two keyframes of one framing it holds still too, leaving the next with no speed
         * just as the first keyframe left it ([MonotoneCubic]), so the crop draws exactly what it drew without them.
         * Unchanged for no keyframes.
         */
        private fun reachingEnds(
            keyframes: List<FollowKeyframe>,
            clip: ClosedFloatingPointRange<TimeInterval>,
        ): List<FollowKeyframe> {
            val opening = keyframes.firstOrNull() ?: return keyframes
            val closing = keyframes.last()
            val reaching = keyframes.toMutableList()
            if (opening.time - clip.start > endReach + 1e-9) {
                reaching.add(0, opening.copy(time = clip.start))
            }
            if (clip.endInclusive - closing.time > endReach + 1e-9) {
                reaching.add(closing.copy(time = clip.endInclusive))
            }
            return reaching
        }

        /**
         * `keyframes` zoomed out, a stretch at a time, until the curves through them keep every joint each sample's
         * own crop kept. With keyframes [keyframeSpacing] apart the curve between two can't bend to follow an athlete
         * who moves away and back, so where a sample's joints fall outside the curve's crop, the keyframes either side
         * widen by as much as that crop would have to, and slide back inside the frame. Two keyframes that widen
         * together widen every crop between them by that much, exactly when they are the only two and close to it
         * otherwise, so the check repeats until nothing is cut, or the keyframes are as wide as the frame allows
         * (`widestScale`, the smallest zoom) and the athlete outruns even that.
         */
        private fun widenedToHold(
            keyframes: List<FollowKeyframe>,
            samples: List<Sample>,
            marker: CGRect,
            widestScale: CGFloat,
            rotationRadians: Double,
            frame: CGSize,
        ): List<FollowKeyframe> {
            fun box(scale: CGFloat): CGSize = CGSize(marker.width / scale, marker.height / scale)
            val held = samples.filter { sample ->
                val own = overflow(sample.joints, sample.center, box(sample.scale), rotationRadians)
                sample.joints.isNotEmpty() && own <= 1e-6
            }
            val result = keyframes.toMutableList()
            for (iteration in 0 until 8) {
                val path = FollowPath(keyframes = result, resting = result[0].framing)
                val growth = DoubleArray(result.size) { 1.0 }
                for (sample in held) {
                    val framing = path.framing(sample.time)
                    val needed = reach(sample.joints, framing.center, box(framing.scale), rotationRadians)
                    if (!(needed > 1 + 1e-6)) continue
                    val after = result.indexOfFirst { it.time >= sample.time }.takeIf { it >= 0 } ?: (result.size - 1)
                    for (index in setOf(max(after - 1, 0), after)) {
                        growth[index] = max(growth[index], needed)
                    }
                }
                var widened = false
                for (index in result.indices) {
                    if (!(growth[index] > 1 + 1e-6)) continue
                    val scale = max(result[index].scale / growth[index], widestScale)
                    if (!(scale < result[index].scale - 1e-9)) continue
                    widened = true
                    result[index] = result[index].copy(
                        scale = scale,
                        center = slidIntoFrame(result[index].center, box(scale), rotationRadians, frame),
                    )
                }
                if (!widened) break
            }
            return result
        }

        /**
         * How many times larger a crop of `box` centered on `center` and turned by the rotation would have to be,
         * about the same center, to hold every one of `joints`; at most 1 when it already does.
         */
        private fun reach(joints: List<CGPoint>, center: CGPoint, box: CGSize, rotationRadians: Double): CGFloat {
            val turn = CGAffineTransform.rotation(rotationRadians)
            var reach = 0.0
            for (joint in joints) {
                val onScreen = CGPoint(joint.x - center.x, joint.y - center.y).applying(turn)
                reach = maxOf(reach, abs(onScreen.x) / (box.width / 2), abs(onScreen.y) / (box.height / 2))
            }
            return reach
        }

        /**
         * `keyframes` with the curves through them kept from showing beyond the frame where too few keyframes are
         * allowed to hold them there: each center slid inside the frame for the widest crop among its keyframe and
         * the two beside it. Between two keyframes the center and the zoom each stay between their values at the two
         * ([MonotoneCubic] never overshoots), and a wider crop only narrows where its center can sit, so a center that
         * holds the wider of the two crops inside the frame holds every crop between them. Unchanged where the curves
         * stay inside already.
         */
        private fun heldInsideFrame(
            keyframes: List<FollowKeyframe>,
            marker: CGRect,
            rotationRadians: Double,
            frame: CGSize,
        ): List<FollowKeyframe> {
            fun box(scale: CGFloat): CGSize = CGSize(marker.width / scale, marker.height / scale)
            val first = keyframes.firstOrNull() ?: return keyframes
            val last = keyframes.last()
            val path = FollowPath(keyframes = keyframes, resting = first.framing)
            val showsBeyond = strideThrough(first.time, last.time, 1.0 / 60).any { time ->
                val framing = path.framing(time)
                outsideFrame(framing.center, box(framing.scale), rotationRadians, frame) > 0.5
            }
            if (!showsBeyond) return keyframes
            return keyframes.indices.map { index ->
                val widest = keyframes.subList(max(index - 1, 0), min(index + 1, keyframes.size - 1) + 1)
                    .minOfOrNull { it.scale }
                val keyframe = keyframes[index]
                keyframe.copy(
                    center = slidIntoFrame(keyframe.center, box(widest ?: keyframe.scale), rotationRadians, frame),
                )
            }
        }

        /**
         * How far, in displayed pixels, a crop of `box` centered on `center` and turned by the rotation reaches past
         * the frame's edge at its farthest corner; 0 when it is inside.
         */
        private fun outsideFrame(center: CGPoint, box: CGSize, rotationRadians: Double, frame: CGSize): CGFloat {
            val cosine = abs(cos(rotationRadians))
            val sine = abs(sin(rotationRadians))
            val halfAcross = (cosine * box.width + sine * box.height) / 2
            val halfDown = (sine * box.width + cosine * box.height) / 2
            return maxOf(
                0.0,
                halfAcross - center.x,
                center.x + halfAcross - frame.width,
                halfDown - center.y,
                center.y + halfDown - frame.height,
            )
        }

        /**
         * How far the farthest of `joints` lies outside a crop of `box` centered on `center` and turned by the
         * rotation, as a fraction of the box's width; 0 when all are inside.
         */
        private fun overflow(joints: List<CGPoint>, center: CGPoint, box: CGSize, rotationRadians: Double): CGFloat {
            val turn = CGAffineTransform.rotation(rotationRadians)
            var worst = 0.0
            for (joint in joints) {
                val onScreen = CGPoint(joint.x - center.x, joint.y - center.y).applying(turn)
                worst = maxOf(worst, abs(onScreen.x) - box.width / 2, abs(onScreen.y) - box.height / 2)
            }
            return worst / box.width
        }

        /**
         * The nearest center whose unturned `box` holds `joints` on each axis, as the path's own containment shift
         * does at the path's size; an axis the joints overfill centers on them.
         */
        private fun shifted(center: CGPoint, joints: CGRect, box: CGSize): CGPoint {
            fun shifted(value: CGFloat, lower: CGFloat, upper: CGFloat, length: CGFloat): CGFloat {
                if (upper - lower > length) return (lower + upper) / 2
                return min(max(value, upper - length / 2), lower + length / 2)
            }
            return CGPoint(
                shifted(center.x, joints.minX, joints.maxX, box.width),
                shifted(center.y, joints.minY, joints.maxY, box.height),
            )
        }

        /** The widest box of `ratio` whose turned footprint fits inside the frame. */
        fun widestFitting(ratio: CGFloat, rotationRadians: Double, frame: CGSize): CGFloat {
            val cosine = abs(cos(rotationRadians))
            val sine = abs(sin(rotationRadians))
            return min(frame.width / (cosine + sine / ratio), frame.height / (sine + cosine / ratio))
        }

        /**
         * `center` moved the least distance that keeps the crop's turned footprint inside the frame, so the crop
         * shows video in every part of it; centered on an axis the footprint can't fit.
         */
        fun slidIntoFrame(center: CGPoint, box: CGSize, rotationRadians: Double, frame: CGSize): CGPoint {
            val cosine = abs(cos(rotationRadians))
            val sine = abs(sin(rotationRadians))
            val halfAcross = (cosine * box.width + sine * box.height) / 2
            val halfDown = (sine * box.width + cosine * box.height) / 2
            fun clamp(value: CGFloat, half: CGFloat, length: CGFloat): CGFloat =
                if (half * 2 >= length) length / 2 else min(max(value, half), length - half)
            return CGPoint(clamp(center.x, halfAcross, frame.width), clamp(center.y, halfDown, frame.height))
        }

        /** The smallest rect holding `points`; `null` for none. */
        private fun bounds(points: List<CGPoint>): CGRect? {
            if (points.isEmpty()) return null
            val minX = points.minOf { it.x }
            val maxX = points.maxOf { it.x }
            val minY = points.minOf { it.y }
            val maxY = points.maxOf { it.y }
            return CGRect(minX, minY, maxX - minX, maxY - minY)
        }

        private fun jointCorners(frame: PoseFrameResult, videoSize: CGSize): List<CGPoint> {
            val points = CropRectCalculator.locatedPoints(listOf(frame)).map {
                CGPoint(min(max(it.x, 0.0), 1.0) * videoSize.width, min(max(it.y, 0.0), 1.0) * videoSize.height)
            }
            if (points.isEmpty()) return emptyList()
            val minX = points.minOf { it.x }
            val maxX = points.maxOf { it.x }
            val minY = points.minOf { it.y }
            val maxY = points.maxOf { it.y }
            return listOf(CGPoint(minX, minY), CGPoint(maxX, minY), CGPoint(minX, maxY), CGPoint(maxX, maxY))
        }
    }
}

/**
 * Converts a framing from [CropAdjustment]'s terms — the video turned and zoomed about the clip's crop center and
 * then offset on screen, the terms `ClipEditorViewModel.autoCropAdjustment` fits in — into a follow crop's, a source
 * point moved onto the marker's center and turned and zoomed about it (`docs/DESIGN.md` step 6). The same picture is
 * one source point at the marker's center at the same zoom and turn.
 */
object FramingConversion {
    /**
     * The source point an adjustment puts at the marker's center, in displayed pixels: a point `p` lands at
     * `R·s·(p − cropCenter) + offset` from it, so the center shows `cropCenter − R⁻¹·offset / s`.
     */
    fun followCenter(adjustment: CropAdjustment, cropCenter: CGPoint): CGPoint {
        if (!(adjustment.scale > 0)) return cropCenter
        val unturned = CGPoint(adjustment.offset.width, adjustment.offset.height)
            .applying(CGAffineTransform.rotation(-adjustment.rotationRadians))
        return CGPoint(cropCenter.x - unturned.x / adjustment.scale, cropCenter.y - unturned.y / adjustment.scale)
    }
}

/**
 * Reset follow's crop: the whole source frame centered in the marker, at `rotationRadians`, with no keyframes, so it
 * holds still.
 */
fun FollowCrop.Companion.wholeFrame(
    cropRect: CGRect,
    videoSize: CGSize,
    rotationRadians: Double,
    aspectRatio: CGFloat,
): FollowCrop {
    val marker = ClipEditorViewModel.markerBox(cropRect, aspectRatio)
    val frame = ClipEditorViewModel.markerBox(CGRect(CGPoint.zero, videoSize), aspectRatio)
    val scale = if (frame.width > 0) ClipEditorViewModel.clampedScale(marker.width / frame.width) else 1.0
    return FollowCrop(
        keyframes = emptyList(),
        resting = FollowFraming(
            center = CGPoint(videoSize.width / 2, videoSize.height / 2),
            scale = scale,
            rotationRadians = rotationRadians,
        ),
        isAutoFollow = false,
        aspectRatio = aspectRatio,
    )
}

/**
 * Swift's `stride(from:through:by:)` over doubles: each value `from + i·by` with one rounding, as Swift's
 * `addingProduct` (a fused multiply-add) computes it rather than by repeated addition, through `through` when a value
 * lands on it exactly.
 */
internal fun strideThrough(from: Double, through: Double, by: Double): List<Double> {
    require(by != 0.0) { "a stride moves" }
    val result = mutableListOf<Double>()
    var index = 0L
    while (true) {
        val value = if (index == 0L) from else fusedMultiplyAdd(index.toDouble(), by, from)
        if (if (by > 0) value > through else value < through) break
        result.add(value)
        index++
    }
    return result
}

/**
 * `a * b + c` rounded once, as Swift's `addingProduct` (and so its float `stride`) computes it. `Math.fma` needs
 * API 33; the exact decimal sum rounds the same way on every API level.
 */
internal fun fusedMultiplyAdd(a: Double, b: Double, c: Double): Double =
    java.math.BigDecimal(a).multiply(java.math.BigDecimal(b)).add(java.math.BigDecimal(c)).toDouble()
