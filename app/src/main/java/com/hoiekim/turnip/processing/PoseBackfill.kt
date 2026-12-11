package com.hoiekim.turnip.processing

import com.hoiekim.turnip.foundation.CGSize
import com.hoiekim.turnip.foundation.TimeInterval
import com.hoiekim.turnip.livepose.*
import com.hoiekim.turnip.pose.*
import kotlin.math.abs

/**
 * The pose frames the camera scored live for a take its live pass did not cover end to end (docs/LIVE_POSE.md
 * "From results to clips"): a thermal backoff, a shed sample, a drain cut short. They are valid where they exist,
 * so Processing keeps them and analyzes only the stretches they miss ([PoseBackfill]) instead of decoding the whole
 * take again.
 *
 * Held on the pushed `SelectedVideo` and in `VideoLibraryViewModel`'s per-session store as a [PoseFrameStore]:
 * packed frames in a temporary scratch file, deleted when the partial is discarded and swept at launch when a
 * session died before that (docs/PRIVACY.md). Never backed up, never off the device.
 */
data class PartialPoseFrames(
    /**
     * The live-scored frames, packed and on disk, shared by reference: copies of this value read the same file.
     * Equality is by store identity: two partials are equal when they carry the same stored recording, not merely
     * the same frames.
     */
    val store: PoseFrameStore,
    /**
     * The spacing the live pass sampled at: 1 / the granularity it was armed with. The gaps are filled at this
     * spacing too, not at whatever granularity Processing is set to by the time it runs, so the merged take is one
     * grid and its motion signal one rate.
     */
    val interval: TimeInterval,
    /**
     * What the live keypoints are normalized against (`LivePoseCoverage.renderedPixelSize`), for the crop step when
     * nothing needs filling and no file frame supplies a render size.
     */
    val renderedPixelSize: CGSize,
) {
    /**
     * A partial from frames already in memory — for tests and for call sites that build one without a drain.
     * Writes the frames to a fresh store.
     */
    constructor(frames: List<MultiPoseFrame>, interval: TimeInterval, renderedPixelSize: CGSize) :
        this(PoseFrameStore(frames), interval, renderedPixelSize)
}

/**
 * Plans and merges the file samples that fill the gaps in a take's live pose frames. Pure, so the grid arithmetic
 * is testable without a video file.
 */
object PoseBackfill {
    /**
     * Consecutive samples further apart than this many intervals have a gap between them. Above 1 because live
     * spacing jitters by up to a capture frame around the grid (a 24 fps capture at 10 samples/s lands kept frames
     * 0.083–0.125 s apart); below 2 so a stretch at the halved thermal rate counts as gaps.
     */
    const val gapFactor = 1.5

    /**
     * The file times to sample so that, together with [scored], the take reads as one grid at [interval] over
     * `0 until duration`. Each gap is filled forward from the sample before it, one interval at a time, stopping
     * more than half an interval short of the sample after it; a gap at the head is filled backward from the first
     * sample, and one at the tail forward to the end of the file. No scored samples at all means the whole take.
     */
    fun wantedTimes(scored: List<TimeInterval>, interval: TimeInterval, duration: TimeInterval): List<TimeInterval> {
        if (interval <= 0 || duration <= 0) return emptyList()
        val first = scored.firstOrNull() ?: return grid(0.0, interval) { it < duration }
        val last = scored.last()
        val wanted = grid(first - interval, -interval) { it > -interval / 2 }
            .map { maxOf(it, 0.0) }
            .reversed()
            .toMutableList()
        for ((earlier, later) in scored.zipWithNext()) {
            if (later - earlier > interval * gapFactor) {
                wanted += grid(earlier + interval, interval) { it < later - interval / 2 }
            }
        }
        wanted += grid(last + interval, interval) { it < duration }
        return wanted
    }

    /**
     * [wanted] less the times past the start of the file's last frame, for which a sampler that hands over the
     * first frame at or after each time (within its own slack) has nothing: a tail filled at a spacing a little off
     * the file's own (29.97 or 25 fps sampled at 10 a second) lands one there, and a take scored whole would never
     * read as whole. A [frameDuration] of 0, unknown, drops nothing.
     */
    fun sampleable(
        wanted: List<TimeInterval>,
        duration: TimeInterval,
        frameDuration: TimeInterval,
    ): List<TimeInterval> {
        if (frameDuration <= 0) return wanted
        val lastFrameStart = duration - frameDuration
        return wanted.filter { it <= lastFrameStart + VideoFrameSampler.wantedTimeTolerance }
    }

    /**
     * [live] and [backfilled] as one timestamp-ordered take. A file frame lands at or after the time it was wanted
     * for, so it can drift up against the live sample after its gap; one closer than half an interval to any live
     * sample is dropped, because the motion signal divides displacement by the time between samples and keypoint
     * jitter over a few milliseconds reads as a burst.
     *
     * Swift writes this once, generic over a `TimestampedSample` protocol that the pose types conform to from this
     * file. Kotlin can't add a supertype to another domain's class, so the generic form takes the timestamp as a
     * function and the two frame types get overloads of their own.
     */
    fun <Frame> merged(
        live: List<Frame>,
        backfilled: List<Frame>,
        interval: TimeInterval,
        timestamp: (Frame) -> TimeInterval,
    ): List<Frame> {
        val liveTimes = live.map(timestamp).sorted()
        val kept = backfilled.filter { frame ->
            distanceToNearest(timestamp(frame), liveTimes) >= interval / 2
        }
        return (live + kept).sortedBy(timestamp)
    }

    @JvmName("mergedPoseFrameResults")
    fun merged(
        live: List<PoseFrameResult>,
        backfilled: List<PoseFrameResult>,
        interval: TimeInterval,
    ): List<PoseFrameResult> = merged(live, backfilled, interval) { it.timestamp }

    @JvmName("mergedMultiPoseFrames")
    fun merged(
        live: List<MultiPoseFrame>,
        backfilled: List<MultiPoseFrame>,
        interval: TimeInterval,
    ): List<MultiPoseFrame> = merged(live, backfilled, interval) { it.timestamp }

    /** Binary search: a long take has thousands of samples on each side. */
    private fun distanceToNearest(time: TimeInterval, sorted: List<TimeInterval>): TimeInterval {
        var low = 0
        var high = sorted.size
        while (low < high) {
            val middle = (low + high) / 2
            if (sorted[middle] < time) {
                low = middle + 1
            } else {
                high = middle
            }
        }
        val after = if (low < sorted.size) sorted[low] - time else Double.POSITIVE_INFINITY
        val before = if (low > 0) time - sorted[low - 1] else Double.POSITIVE_INFINITY
        return minOf(after, before)
    }

    /**
     * `start`, `start + step`, … for as long as [condition] holds. Multiplied out from `start` rather than
     * accumulated, so a long gap does not drift off the grid.
     */
    private fun grid(
        start: TimeInterval,
        step: TimeInterval,
        condition: (TimeInterval) -> Boolean,
    ): List<TimeInterval> {
        val times = mutableListOf<TimeInterval>()
        var index = 0.0
        while (condition(start + index * step)) {
            times += start + index * step
            index += 1
        }
        return times
    }
}

/**
 * The live and backfilled frames as one timestamp-ordered take, streamed: the iterator pulls from whichever store
 * is earlier, dropping a backfilled frame that lands within half an interval of a live sample — the same rule
 * [PoseBackfill.merged] applies, so the two agree frame for frame. Re-iterable: each iteration opens fresh store
 * sequences, so the pipeline can pass over the merged take once for the signal and again for the crop frames,
 * without ever holding it as a list.
 */
class MergedPoseFrames(
    private val live: PoseFrameStore,
    private val backfilled: PoseFrameStore,
    private val interval: TimeInterval,
    /**
     * Frames at or past the end of the file are dropped on either side, as `backfill` drops the live ones: the
     * camera keeps scoring between Stop and its hand-off, and a backfilled sample past the end is no frame at all.
     */
    private val duration: TimeInterval,
) : Sequence<MultiPoseFrame> {
    override fun iterator(): kotlin.collections.Iterator<MultiPoseFrame> =
        Iterator(live.frames().iterator(), backfilled.frames().iterator(), interval, duration)

    class Iterator(
        private val live: kotlin.collections.Iterator<MultiPoseFrame>,
        private val backfilled: kotlin.collections.Iterator<MultiPoseFrame>,
        private val interval: TimeInterval,
        private val duration: TimeInterval,
    ) : AbstractIterator<MultiPoseFrame>() {
        private var livePeek: MultiPoseFrame? = null
        private var backfilledPeek: MultiPoseFrame? = null

        /**
         * The last live frame emitted: with [livePeek] (the next live frame) it brackets any backfilled frame, so the
         * nearest live time is one of the two — both sequences are timestamp-ordered, so no other live frame can be
         * nearer.
         */
        private var previousLive: MultiPoseFrame? = null

        override fun computeNext() {
            val frame = nextFrame()
            if (frame == null) done() else setNext(frame)
        }

        private fun nextFrame(): MultiPoseFrame? {
            while (true) {
                if (livePeek == null) {
                    livePeek = nextLive()
                }
                if (backfilledPeek == null) {
                    backfilledPeek = nextBackfilled()
                }
                val backfilledFrame = backfilledPeek
                if (backfilledFrame == null) {
                    // No backfilled frame left: the rest is live, in order.
                    val frame = livePeek
                    livePeek = null
                    if (frame != null) {
                        previousLive = frame
                    }
                    return frame
                }
                val liveFrame = livePeek
                if (liveFrame == null) {
                    // No live frame left (or none within the file): the rest is backfilled, kept unless it lands on
                    // a live sample already emitted.
                    backfilledPeek = null
                    val previous = previousLive
                    if (previous != null && abs(backfilledFrame.timestamp - previous.timestamp) < interval / 2) {
                        continue
                    }
                    return backfilledFrame
                }
                if (liveFrame.timestamp <= backfilledFrame.timestamp) {
                    livePeek = null
                    previousLive = liveFrame
                    return liveFrame
                }
                // The backfilled frame is earlier than the next live frame: keep it unless it lands within half an
                // interval of the live frame either side of it.
                backfilledPeek = null
                val before = previousLive?.let { abs(backfilledFrame.timestamp - it.timestamp) }
                    ?: Double.POSITIVE_INFINITY
                val after = liveFrame.timestamp - backfilledFrame.timestamp
                if (minOf(before, after) < interval / 2) {
                    continue
                }
                return backfilledFrame
            }
        }

        /** The next live frame inside the file, skipping the ones past its end. */
        private fun nextLive(): MultiPoseFrame? {
            while (live.hasNext()) {
                val frame = live.next()
                if (frame.timestamp < duration) {
                    return frame
                }
            }
            return null
        }

        /**
         * The next backfilled frame inside the file, skipping the ones past its end. The sampler only asks for times
         * inside the file, so this is a guard, not a path the backfill flow reaches — the merge keeps the same
         * contract on both sides rather than trusting one of them.
         */
        private fun nextBackfilled(): MultiPoseFrame? {
            while (backfilled.hasNext()) {
                val frame = backfilled.next()
                if (frame.timestamp < duration) {
                    return frame
                }
            }
            return null
        }
    }
}
