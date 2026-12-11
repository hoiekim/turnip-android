package com.hoiekim.turnip.livepose

import androidx.annotation.CheckResult
import com.hoiekim.turnip.foundation.TimeInterval
import java.util.Locale

/**
 * Running mean and maximum of a set of durations, for the two per-sample costs the acceptance gate needs to tell
 * apart: preprocess (on the analysis thread) and inference (in the model). Without both, a slow preprocess loop reads
 * as a slow model.
 *
 * A value: [record] returns the stats with one more duration in them (Swift's `mutating func record(_:)`), so a
 * copy of [LivePoseMetrics] handed across threads never shares state with the one still being filled in.
 */
data class DurationStats(
    val count: Int = 0,
    val total: TimeInterval = 0.0,
    val maximum: TimeInterval = 0.0,
) {
    @CheckResult
    fun record(duration: TimeInterval): DurationStats =
        DurationStats(count = count + 1, total = total + duration, maximum = maxOf(maximum, duration))

    val mean: TimeInterval
        get() = if (count == 0) 0.0 else total / count.toDouble()

    /** "6.1 ms avg / 12.0 max". */
    val millisecondsLabel: String
        get() = String.format(Locale.US, "%.1f ms avg / %.1f max", mean * 1000, maximum * 1000)
}

/**
 * What one live-inference recording measured, in the terms docs/LIVE_POSE.md "Acceptance gate" is written in.
 * Filled in by the capture side ([LivePoseFrameTap]) and the inference side ([LivePoseRecording]), logged by
 * [LivePoseLogger], and read by [LivePoseCoverage].
 *
 * Its `var`s are filled in place by the one tap session that owns an instance; a hand-off passes a `copy()`.
 */
data class LivePoseMetrics(
    /** Analysis callbacks received while the recorder was recording. */
    var framesDelivered: Int = 0,
    /**
     * Samples the queue accepted: frames the gate admitted, reduced to tensors, and pushed before Stop closed the
     * queue. Counted by the channel, not at admission: a frame admitted just as Stop lands is still being
     * letterboxed when the queue closes, so its push is refused, and counting it at admission would leave a sample
     * "kept" that nothing could ever score.
     */
    var framesKept: Int = 0,
    /** Frames the model actually scored. Below [framesKept] when the queue overflowed. */
    var framesInferred: Int = 0,
    /**
     * Frames the camera delivered that the analyzer never saw because it was still busy with an earlier one. CameraX
     * reports no drops, so these are read off the gaps between delivered frames' timestamps ([LivePoseFrameTap]).
     */
    var lateFrameDrops: Int = 0,
    /** Frames whose letterbox or repack threw; they never reached the queue. */
    var preprocessFailures: Int = 0,
    var queueDrops: Int = 0,
    var maxQueueDepth: Int = 0,
    /** File-relative timestamp of the last frame delivered while recording. */
    var recordingDuration: TimeInterval = 0.0,
    var secondsAtSerious: TimeInterval = 0.0,
    var stoppedForThermal: Boolean = false,
    /**
     * The recording was abandoned before its consumer drained, so there is nothing to review. An inference failure
     * ends the drain too, but is reported through [LivePoseOutcome.errorMessage].
     */
    var wasCancelled: Boolean = false,
    var preprocess: DurationStats = DurationStats(),
    var inference: DurationStats = DurationStats(),
) {
    val samplesPerSecond: Double
        get() = if (recordingDuration > 0) framesKept.toDouble() / recordingDuration else 0.0

    /** One log line per recording, gate figures first. */
    val summaryLine: String
        get() {
            val parts = mutableListOf(
                "Live: $framesKept samples in ${oneDecimal(recordingDuration)} s " +
                    "(${oneDecimal(samplesPerSecond)}/s)",
                "inferred $framesInferred",
                "queue drops $queueDrops (max depth $maxQueueDepth)",
                "late frames $lateFrameDrops",
                "preprocess ${preprocess.millisecondsLabel}",
                "inference ${inference.millisecondsLabel}",
                String.format(Locale.US, "%.0f s at serious", secondsAtSerious),
            )
            if (preprocessFailures > 0) {
                parts.add("preprocess failures $preprocessFailures")
            }
            if (stoppedForThermal) {
                parts.add("stopped: critical thermal state")
            }
            if (wasCancelled) {
                parts.add("cancelled")
            }
            return parts.joinToString(" · ")
        }

    private fun oneDecimal(value: Double): String = String.format(Locale.US, "%.1f", value)
}

/** Everything one live-inference recording produced, available once the consumer has drained. */
data class LivePoseOutcome(
    /**
     * In timestamp order: the analysis callback is serial and the queue is FIFO. Everyone the model found in each
     * sample, since which mode the take is detected in is read at the hand-off. The frames are packed and on disk,
     * not in memory — the drain appends as it scores, and the consumer reads the store back (and discards it) at the
     * hand-off.
     */
    val results: PoseFrameStore,
    val metrics: LivePoseMetrics,
    val errorMessage: String?,
)
