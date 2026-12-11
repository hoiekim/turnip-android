package com.hoiekim.turnip.livepose

import com.hoiekim.turnip.foundation.TimeInterval

/**
 * Rebases live presentation timestamps, which are on the camera's sensor clock, onto the written file's timeline,
 * which starts near zero at the first sample the recorder wrote.
 *
 * The anchor is the first timestamp offered after recording is confirmed started, per docs/LIVE_POSE.md
 * "Timestamps". That is within a frame or two of the file's first sample — under 10 ms at 240 fps — which is inside
 * the 100 ms resolution the pipeline samples at.
 */
class LivePoseTimestampAnchor {
    var anchor: TimeInterval? = null
        private set

    /** [presentationTime] expressed relative to the anchor; the first call defines the anchor and returns zero. */
    fun fileRelative(presentationTime: TimeInterval): TimeInterval {
        val anchor = this.anchor ?: presentationTime
        this.anchor = anchor
        return presentationTime - anchor
    }
}
