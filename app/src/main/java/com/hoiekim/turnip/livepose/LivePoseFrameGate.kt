package com.hoiekim.turnip.livepose

import com.hoiekim.turnip.foundation.TimeInterval
import com.hoiekim.turnip.pose.VideoFrameSampler

/**
 * Decides which live frames are kept for inference. Keyed on presentation time, not on a frame counter: with
 * `ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST` the analyzer never sees the frames that arrive while a kept frame is
 * still being preprocessed, so counting delivered frames would undersample by however many were skipped. Time
 * cannot be skipped.
 *
 * Kept frames land on a grid one interval apart, anchored at the first kept frame. A frame that arrives after a gap
 * longer than one interval (a long stall) re-anchors the grid rather than admitting a burst of frames to "catch up".
 * A change of interval applies from the last kept frame, so halving the rate under thermal pressure takes effect at
 * once.
 *
 * [defaultInterval] is `1 / VideoFrameSampler.targetSamplesPerSecond`; [LivePoseFrameTap.arm] passes
 * `1 / sampleRate` instead when armed with the Settings screen's analysis granularity, so the live path samples at
 * whatever rate the file path is configured for, not always the shipped default. Thermal backoff widens whichever
 * interval is in force.
 *
 * Owned by one tap session and mutated in place under its lock (Swift's `mutating` members).
 */
class LivePoseFrameGate(val baseInterval: TimeInterval = defaultInterval) {
    var thermal: LivePoseThermalPolicy.Response = LivePoseThermalPolicy.Response.normal

    /** Grid position of the last kept frame. */
    private var lastSlot: TimeInterval? = null

    init {
        require(baseInterval > 0) { "LivePoseFrameGate needs a positive interval (got $baseInterval)" }
    }

    /** The interval currently in force, or null while thermal policy has stopped sampling. */
    val currentInterval: TimeInterval?
        get() = LivePoseThermalPolicy.sampleInterval(baseInterval, thermal)

    /** True when the frame at [presentationTime] should be kept. Frames must arrive in presentation order. */
    fun admits(presentationTime: TimeInterval): Boolean {
        val interval = currentInterval ?: return false
        val lastSlot = this.lastSlot
        if (lastSlot == null) {
            this.lastSlot = presentationTime
            return true
        }
        val nextSlot = lastSlot + interval
        if (presentationTime < nextSlot - slotTolerance) {
            return false
        }
        this.lastSlot = if (presentationTime - nextSlot < interval) nextSlot else presentationTime
        return true
    }

    companion object {
        val defaultInterval: TimeInterval = 1.0 / VideoFrameSampler.targetSamplesPerSecond.toDouble()

        /**
         * Slack for a frame whose timestamp rounds to a hair before its slot. Capture timestamps are milliseconds
         * apart, so a microsecond cannot admit a neighbouring frame by mistake.
         */
        const val slotTolerance: TimeInterval = 1e-6
    }
}
