package com.hoiekim.turnip.livepose

import com.hoiekim.turnip.foundation.CGSize
import com.hoiekim.turnip.foundation.TimeInterval
import kotlin.math.floor

/**
 * Whether a live-inference recording scored the whole take the way the file path would have, so its results can
 * stand in for a post-recording analysis. Anything short of that sends the take through Processing instead: the
 * user must never get a worse clip list than the file path gives, only a faster one.
 */
object LivePoseCoverage {
    /**
     * How many samples a complete recording may be short of the grid's count and still count as complete: the first
     * slot at zero is a frame or two after the file's own start, and the last slot can fall in the frames after
     * Stop that the tap never sees.
     */
    const val sampleTolerance: Int = 2

    /** The number of samples the frame gate lays down over [duration] at [interval], counting the one at zero. */
    fun expectedSamples(duration: TimeInterval, interval: TimeInterval = LivePoseFrameGate.defaultInterval): Int {
        if (!(duration > 0) || !(interval > 0)) return 0
        return floor(duration / interval).toInt() + 1
    }

    /**
     * True when the recording's results cover it end to end at [interval]'s rate (the caller's configured
     * granularity, not necessarily the shipped default). Any time under `serious` disqualifies: the stretch it
     * sampled at half the rate is coarser than the file path samples, so it goes to Processing, which fills it back
     * to the full rate (`PoseBackfill`).
     */
    fun isComplete(outcome: LivePoseOutcome, interval: TimeInterval = LivePoseFrameGate.defaultInterval): Boolean {
        val metrics = outcome.metrics
        val clean = outcome.errorMessage == null &&
            !metrics.wasCancelled &&
            !metrics.stoppedForThermal &&
            metrics.secondsAtSerious == 0.0 &&
            metrics.queueDrops == 0 &&
            metrics.preprocessFailures == 0 &&
            metrics.framesInferred == metrics.framesKept &&
            metrics.framesInferred > 0
        if (!clean) return false
        val expected = expectedSamples(metrics.recordingDuration, interval)
        return metrics.framesInferred >= expected - sampleTolerance
    }

    /**
     * The pixel size the live keypoints are normalized against, in the file's display orientation: the sensor-
     * oriented recording size, transposed when the recorder turns the picture a quarter-turn. This is what the crop
     * step measures its aspect ratio and minimum extent against, the way the file path uses the composition's
     * render size.
     */
    fun renderedPixelSize(sensorWidth: Int, sensorHeight: Int, movieRotationDegrees: Int): CGSize {
        val quarterTurn = (movieRotationDegrees % 180 + 180) % 180 == 90
        return if (quarterTurn) {
            CGSize(sensorHeight.toDouble(), sensorWidth.toDouble())
        } else {
            CGSize(sensorWidth.toDouble(), sensorHeight.toDouble())
        }
    }
}
