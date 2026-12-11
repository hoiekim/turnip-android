package com.hoiekim.turnip.livepose

import com.hoiekim.turnip.foundation.TurnipLog

/**
 * Where the live pose path reports what it measured. The acceptance gate in docs/LIVE_POSE.md is read from these
 * lines: record on the device, then collect the log (`adb logcat -s Turnip.LivePose`).
 */
object LivePoseLogger {
    private val logger = TurnipLog("LivePose")

    /** One line per finished recording, at info level so a release build keeps it in logcat. */
    fun log(outcome: LivePoseOutcome) {
        logger.notice(outcome.metrics.summaryLine)
        val errorMessage = outcome.errorMessage
        if (errorMessage != null) {
            logger.error("Live pose inference stopped: $errorMessage")
        }
    }

    fun logModelLoadFailure(error: Throwable) {
        logger.error("Live pose unavailable: ${error.message ?: error.toString()}")
    }

    /**
     * The stored frames could not be read back after a clean drain, so the take goes to Processing with no clips
     * and no partial. Logged, not shown: a store that cannot be read after a clean drain is a device I/O fault, not
     * a problem with the take.
     */
    fun logStoreLoadFailure(error: Throwable) {
        logger.error("Live pose results unreadable: ${error.message ?: error.toString()}")
    }
}
