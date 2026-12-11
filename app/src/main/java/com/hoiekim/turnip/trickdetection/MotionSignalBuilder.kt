package com.hoiekim.turnip.trickdetection

import com.hoiekim.turnip.foundation.CGSize
import com.hoiekim.turnip.foundation.TimeInterval
import com.hoiekim.turnip.pose.PoseFrameResult
import com.hoiekim.turnip.pose.PoseKeypoint
import com.hoiekim.turnip.pose.VideoFrameSampler
import kotlin.math.sqrt

/** How fast the athlete's body moved between two consecutive scored frames. */
data class MotionSample(
    /** Timestamp of the earlier frame of the pair. */
    val startTime: TimeInterval,
    /** Timestamp of the later frame of the pair. */
    val endTime: TimeInterval,
    /**
     * Torso lengths per second. `null` when the pair could not be measured — too few joints located in both frames,
     * or no torso nearby to scale by. Motion is *unknown* there rather than zero, and peak detection distinguishes
     * the two.
     */
    val speed: Float?,
)

/**
 * Collapses per-frame pose output into the 1D motion signal peak detection runs on (docs/DESIGN.md's pipeline step
 * 4): how fast the whole body moves, in torso lengths per second.
 *
 * - Whole body, joint by joint: a trick is as much limbs and rotation as travel, and a kick barely moves the hips.
 *   Each joint is compared only with itself, so no fixed offset between two different body points can read as
 *   motion.
 * - Torso lengths: the same trick covers far less of the frame when the athlete stands far from the camera, and a
 *   passer-by at the lens crosses more of it walking than the athlete does flipping. A body with no torso in view —
 *   legs passing the lens — has no scale, and its motion stays unknown.
 * - Pixels, not frame fractions: a portrait frame's fractions are 1.78x longer vertically, which would weigh a jump
 *   below a walk.
 * - Per second: the analysis granularity setting changes how finely motion is sampled, not how fast it has to be.
 */
object MotionSignalBuilder {
    /**
     * Joints located in both frames of a pair before the pair is measured: below this the mean is a few joints'
     * noise rather than the body's motion.
     */
    const val minimumSharedJoints = 6

    /**
     * Half-width of the window the body scale is the median torso length over. A torso foreshortens as the athlete
     * bends or tumbles; the median over a few seconds holds the athlete's size through that.
     */
    const val scaleHalfWindow: TimeInterval = 2.0

    /** Torso measurements a scale needs inside its window. */
    const val minimumScaleMeasurements = 3

    /**
     * Half-width of the median filter — one sample either side at the default 10 samples/sec. A median rather than a
     * mean: a mean spreads one glitched sample over its neighbours, which lets a single bad frame pass for sustained
     * motion.
     */
    const val smoothingHalfWindow: TimeInterval = 0.1

    /**
     * The motion signal over [frames], built by streaming them through [StreamingMotionSignal] one at a time: the
     * batch form is the streaming form fed the whole list, so the two can never drift — the detector the pipeline
     * streams and the one the camera's hand-off calls over lists read the same signal.
     */
    fun buildSignal(frames: List<PoseFrameResult>, renderedPixelSize: CGSize): List<MotionSample> {
        val stream = StreamingMotionSignal(renderedPixelSize)
        for (frame in frames) {
            stream.consume(frame)
        }
        return stream.finish()
    }

    // Joints

    /** A joint in pixels: Swift's `SIMD2<Double>`. */
    data class Point(val x: Double, val y: Double)

    /**
     * Left/right joint pairs. Pose models trade the two labels when an athlete turns side-on or spins, which would
     * read a still athlete's crossed labels as both joints jumping.
     */
    private val mirroredPairs = listOf("eye", "ear", "shoulder", "elbow", "wrist", "hip", "knee", "ankle")
        .map { "left_$it" to "right_$it" }

    /** The frame's confident joints, in pixels. */
    fun located(frame: PoseFrameResult, renderedPixelSize: CGSize): Map<String, Point> {
        // An unknown size still yields a scale-relative signal, just not an isotropic one.
        val width = if (renderedPixelSize.width > 0) renderedPixelSize.width else 1.0
        val height = if (renderedPixelSize.height > 0) renderedPixelSize.height else 1.0
        val joints = LinkedHashMap<String, Point>()
        for (keypoint in frame.keypoints) {
            if (keypoint.confidence > PoseKeypoint.confidenceThreshold) {
                joints[keypoint.name] = Point(keypoint.x.toDouble() * width, keypoint.y.toDouble() * height)
            }
        }
        return joints
    }

    /** Shoulder midpoint to hip midpoint, when all four are located. */
    fun torsoLength(joints: Map<String, Point>): Double? {
        val leftShoulder = joints["left_shoulder"] ?: return null
        val rightShoulder = joints["right_shoulder"] ?: return null
        val leftHip = joints["left_hip"] ?: return null
        val rightHip = joints["right_hip"] ?: return null
        return distance(
            Point((leftHip.x + rightHip.x) / 2, (leftHip.y + rightHip.y) / 2),
            Point((leftShoulder.x + rightShoulder.x) / 2, (leftShoulder.y + rightShoulder.y) / 2),
        )
    }

    /** The median torso length within [scaleHalfWindow] of each frame. Frames are in time order. */
    fun bodyScales(torsos: List<Double?>, times: List<TimeInterval>): List<Double?> {
        var lower = 0
        var upper = 0
        val scales = ArrayList<Double?>(times.size)
        for (time in times) {
            while (times[lower] < time - scaleHalfWindow) lower += 1
            while (upper < times.size && times[upper] <= time + scaleHalfWindow) upper += 1
            val measured = torsos.subList(lower, upper).filterNotNull()
            scales.add(if (measured.size >= minimumScaleMeasurements) measured.median else null)
        }
        return scales
    }

    // Speed

    /** Mean distance the joints located in both frames moved, in body scales per second. */
    fun speed(earlier: Map<String, Point>, later: Map<String, Point>, seconds: TimeInterval, scale: Double?): Float? {
        if (scale == null || !(scale > 0) || !(seconds > 0)) return null
        val moved = LinkedHashMap<String, Double>()
        for ((name, origin) in earlier) {
            val destination = later[name]
            if (destination != null) moved[name] = distance(origin, destination)
        }
        if (moved.size < minimumSharedJoints) return null
        for ((left, right) in mirroredPairs) {
            val leftMoved = moved[left] ?: continue
            val rightMoved = moved[right] ?: continue
            val leftFrom = earlier[left] ?: continue
            val rightFrom = earlier[right] ?: continue
            val leftTo = later[left] ?: continue
            val rightTo = later[right] ?: continue
            val crossed = (distance(leftFrom, rightTo) + distance(rightFrom, leftTo)) / 2
            if (crossed < (leftMoved + rightMoved) / 2) {
                moved[left] = crossed
                moved[right] = crossed
            }
        }
        return (moved.values.fold(0.0) { sum, value -> sum + value } / moved.size.toDouble() / scale / seconds)
            .toFloat()
    }

    private fun distance(origin: Point, destination: Point): Double {
        val dx = destination.x - origin.x
        val dy = destination.y - origin.y
        return sqrt(dx * dx + dy * dy)
    }

    // Smoothing

    /**
     * Median of each known sample and its known neighbours within [smoothingHalfWindow]. A gap stays a gap: filling
     * it would hand peak detection a speed for a frame pair where the athlete was never measured.
     */
    fun smoothed(samples: List<MotionSample>): List<MotionSample> {
        val radius = maxOf(1, (smoothingHalfWindow / samples.typicalSpacing).roundedAwayFromZero().toInt())
        return samples.indices.map { index ->
            val sample = samples[index]
            if (sample.speed == null) return@map sample
            val neighbours = samples.subList(maxOf(0, index - radius), minOf(samples.size - 1, index + radius) + 1)
            MotionSample(
                startTime = sample.startTime,
                endTime = sample.endTime,
                speed = neighbours.mapNotNull { it.speed?.toDouble() }.median.toFloat(),
            )
        }
    }
}

/**
 * The median time between consecutive frames: the sample rate actually achieved, which the sampler quantizes to
 * whole-frame strides and the live path can drift from.
 */
val List<MotionSample>.typicalSpacing: TimeInterval
    get() {
        val spacing = map { it.endTime - it.startTime }.filter { it > 0 }.median
        return if (spacing > 0) spacing else 1 / VideoFrameSampler.targetSamplesPerSecond.toDouble()
    }

/** The middle value, or the mean of the middle two; 0 when empty. */
val List<Double>.median: Double
    get() {
        if (isEmpty()) return 0.0
        val ordered = sorted()
        val middle = ordered.size / 2
        return if (ordered.size % 2 == 0) (ordered[middle - 1] + ordered[middle]) / 2 else ordered[middle]
    }

/**
 * Builds the motion signal one frame at a time, holding only the frames inside the lookahead the scale and bridging
 * steps need: a frame's scale needs torsos up to `scaleHalfWindow` ahead of it, and a single-frame dropout is bridged
 * from the frames either side of it, so a frame leaves once its scale is final and no later step can still read it.
 * A long take's memory is then a few seconds of frames plus the signal itself — one small sample per frame pair —
 * not the take.
 *
 * The signal is exactly [MotionSignalBuilder.buildSignal]'s: the batch form is this streamer fed the whole list, and
 * the existing signal tests pin the values. The pieces that need the whole take — the smoothing radius from the
 * median spacing — run over the finished samples in [finish], never over the frames.
 *
 * A Swift value type with `mutating` members; here a class, owned by one caller at a time.
 */
class StreamingMotionSignal(private val renderedPixelSize: CGSize) {
    /**
     * One buffered frame: what the scale step still needs of it. The joints leave with the entry; [recent] below
     * carries the joints the sample and bridging steps still need after that, so a gap of any length between two
     * frames cannot strand a sample.
     */
    private class Buffered(
        val timestamp: TimeInterval,
        val joints: Map<String, MotionSignalBuilder.Point>,
        val torso: Double?,
    ) {
        var scale: Double? = null
        var scaleFinalized = false
    }

    private class Recent(val joints: Map<String, MotionSignalBuilder.Point>, val timestamp: TimeInterval)

    private val buffered = ArrayList<Buffered>()

    /** Overall frame index of `buffered[0]`; entries leave from the front. */
    private var firstBufferedIndex = 0

    /** Offset into [buffered] of the first entry whose scale is not final. */
    private var firstUnfinalized = 0

    /** Emitted samples in pair order, with bridging applied as scales finalize. */
    private val samples = ArrayList<MotionSample>()

    /**
     * The pre-bridge speed of each emitted sample, in the same order: bridging decides from these, never from an
     * already-bridged value, so a bridge cannot feed the next one — the same rule the batch form's separate pass
     * enforces.
     */
    private val rawSpeeds = ArrayList<Float?>()

    /**
     * The joints and times of the last two finalized frames, oldest first: the pair a sample is emitted for, and the
     * bridge source one frame further back.
     */
    private val recent = ArrayList<Recent>()

    /** Feeds one frame, in time order. */
    fun consume(frame: PoseFrameResult) {
        val joints = MotionSignalBuilder.located(frame, renderedPixelSize)
        buffered.add(
            Buffered(
                timestamp = frame.timestamp,
                joints = joints,
                torso = MotionSignalBuilder.torsoLength(joints),
            ),
        )
        finalizeScales()
        dropStaleEntries()
    }

    /**
     * The finished signal: the remaining scales finalize against the frames that arrived — no more are coming — then
     * the remaining samples and bridges, then the smoothing over the completed samples, exactly as the batch form
     * runs it.
     */
    fun finish(): List<MotionSample> {
        while (firstUnfinalized < buffered.size) {
            finalizeScale(firstUnfinalized)
            firstUnfinalized += 1
        }
        return MotionSignalBuilder.smoothed(samples.toList())
    }

    /**
     * Finalizes the scales whose windows are complete: a scale needs torsos up to `scaleHalfWindow` past its frame, so
     * it is final once a frame arrives past that bound. Strictly past: a frame at exactly the bound still belongs in
     * the window.
     */
    private fun finalizeScales() {
        val newest = buffered.lastOrNull()?.timestamp ?: return
        while (firstUnfinalized < buffered.size &&
            newest > buffered[firstUnfinalized].timestamp + MotionSignalBuilder.scaleHalfWindow
        ) {
            finalizeScale(firstUnfinalized)
            firstUnfinalized += 1
        }
    }

    /**
     * Finalizes one entry's scale against the buffered torsos — the window's members are all here by the finalization
     * condition — then emits its sample and decides the bridge its scale unlocks, in the same order the batch form
     * does.
     */
    private fun finalizeScale(offset: Int) {
        val scales = MotionSignalBuilder.bodyScales(
            torsos = buffered.map { it.torso },
            times = buffered.map { it.timestamp },
        )
        val entry = buffered[offset]
        entry.scale = scales[offset]
        entry.scaleFinalized = true
        val index = firstBufferedIndex + offset
        emitSample(index, entry)
        decideBridge(index, entry)
        recent.add(Recent(joints = entry.joints, timestamp = entry.timestamp))
        if (recent.size > 2) {
            recent.removeAt(0)
        }
    }

    /**
     * The sample pairing the previous frame with this one, emitted when this frame's scale finalizes. The previous
     * frame's joints ride in [recent], so the sample does not depend on the buffer still holding it.
     */
    private fun emitSample(index: Int, entry: Buffered) {
        if (index < 1) return
        val previous = recent.lastOrNull() ?: return
        val speed = MotionSignalBuilder.speed(
            earlier = previous.joints,
            later = entry.joints,
            seconds = entry.timestamp - previous.timestamp,
            scale = entry.scale,
        )
        samples.add(MotionSample(startTime = previous.timestamp, endTime = entry.timestamp, speed = speed))
        rawSpeeds.add(speed)
    }

    /**
     * The bridge the just-finalized scale unlocks: the frame before this one dropped out on its own, so the two
     * samples around it are unknown and the frames either side can be measured straight across it. Decided from the
     * raw speeds, in increasing frame order, so overlapping bridges overwrite in the same order the batch form's loop
     * does.
     */
    private fun decideBridge(index: Int, entry: Buffered) {
        // The dropped frame is `index - 1`: its scale is the one just finalized, and the samples around it are the
        // two most recently emitted.
        if (index < 2 || rawSpeeds[index - 2] != null || rawSpeeds[index - 1] != null) return
        val acrossBase = recent.firstOrNull() ?: return
        val across = MotionSignalBuilder.speed(
            earlier = acrossBase.joints,
            later = entry.joints,
            seconds = entry.timestamp - acrossBase.timestamp,
            scale = entry.scale,
        ) ?: return
        for (sample in listOf(index - 2, index - 1)) {
            samples[sample] = MotionSample(
                startTime = samples[sample].startTime,
                endTime = samples[sample].endTime,
                speed = across,
            )
        }
    }

    /**
     * Drops entries no later step can still read: finalized, and older than the oldest unfinalized frame's scale
     * window (or the newest frame's, when everything is final). Their torsos cannot enter any future window, and
     * their joints were consumed at finalization.
     */
    private fun dropStaleEntries() {
        val threshold: TimeInterval = if (firstUnfinalized < buffered.size) {
            buffered[firstUnfinalized].timestamp - MotionSignalBuilder.scaleHalfWindow
        } else {
            val newest = buffered.lastOrNull()?.timestamp ?: return
            newest - MotionSignalBuilder.scaleHalfWindow
        }
        var dropped = 0
        while (dropped < buffered.size && buffered[dropped].scaleFinalized && buffered[dropped].timestamp < threshold) {
            dropped += 1
        }
        if (dropped <= 0) return
        buffered.subList(0, dropped).clear()
        firstBufferedIndex += dropped
        firstUnfinalized -= dropped
    }
}
