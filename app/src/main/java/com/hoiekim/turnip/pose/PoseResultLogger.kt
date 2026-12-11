package com.hoiekim.turnip.pose

import com.hoiekim.turnip.foundation.TurnipLog
import java.math.BigDecimal
import java.math.RoundingMode

object PoseResultLogger {
    /** The category log collection filters (`adb logcat`) match on; renaming it silently empties them. */
    private val logger = TurnipLog("PoseDiagnostic")

    /**
     * The per-frame pose line, rendered as a plain `String` so tests can assert on the exact emitted text. The
     * numbers are formatted as `String(format: "%.2f")` does — a `.` whatever the locale, exact ties to even.
     */
    fun line(result: PoseFrameResult): String {
        val timestamp = twoDecimals(result.timestamp)
        val confidence = twoDecimals(result.averageConfidence)
        val usable = "${result.usableKeypointCount}/${PoseKeypoint.names.size}"
        return "frame ${result.frameIndex} t=${timestamp}s avgConfidence=$confidence usableKeypoints=$usable"
    }

    /**
     * The live recording logs each sample's most confident person (`MultiPoseFrame.primary`) whichever person mode
     * the take is in, so following everyone the line describes one of the people the overlay draws, not all of them.
     * At notice level (`Log.i`), so entries are kept for the record-first-then-collect workflow.
     */
    fun log(result: PoseFrameResult) {
        logger.notice(line(result))
    }

    private fun twoDecimals(value: Double): String = if (value.isFinite()) {
        BigDecimal(value).setScale(2, RoundingMode.HALF_EVEN).toPlainString()
    } else {
        value.toString()
    }
}
