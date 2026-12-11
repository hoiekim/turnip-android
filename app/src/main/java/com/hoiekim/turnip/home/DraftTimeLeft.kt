package com.hoiekim.turnip.home

import com.hoiekim.turnip.foundation.TimeInterval
import kotlin.math.ceil
import kotlin.math.max

/** How long a draft has left of its day, as its Drafts tile says it. */
object DraftTimeLeft {
    /** "23h left" down to the last hour, then "59m left" to "1m left". */
    fun string(interval: TimeInterval): String {
        val minutes = minutesLeft(interval)
        if (minutes >= 60) {
            return "${minutes / 60}h left"
        }
        return "${minutes}m left"
    }

    /** "Draft, 42 seconds, deleted in 23 hours": the tile's label, read whole so a translator can order it. */
    fun accessibilityLabel(spokenDuration: String, interval: TimeInterval): String {
        val minutes = minutesLeft(interval)
        val spokenTimeLeft = if (minutes >= 60) {
            if (minutes / 60 == 1) "1 hour" else "${minutes / 60} hours"
        } else {
            if (minutes == 1) "1 minute" else "$minutes minutes"
        }
        return "Draft, $spokenDuration, deleted in $spokenTimeLeft"
    }

    /** Whole minutes left, rounded up, never less than one. */
    private fun minutesLeft(interval: TimeInterval): Int = max(1, ceil(max(interval, 0.0) / 60).toInt())
}
