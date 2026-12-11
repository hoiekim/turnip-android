package com.hoiekim.turnip.home

import com.hoiekim.turnip.foundation.TimeInterval
import java.util.Locale

/**
 * Formats a clip length the way a gallery labels its video tiles: `m:ss`, with an hours field only when needed
 * (`0:07`, `1:05`, `1:02:03`). Rounds to the nearest whole second.
 */
object VideoDurationFormatter {
    fun string(duration: TimeInterval): String {
        val totalSeconds = totalSeconds(duration)
        val hours = totalSeconds / SECONDS_PER_HOUR
        val minutes = (totalSeconds % SECONDS_PER_HOUR) / SECONDS_PER_MINUTE
        val seconds = totalSeconds % SECONDS_PER_MINUTE

        // Western digits whatever the locale, as Foundation's `String(format:)` writes them.
        if (hours > 0) {
            return String.format(Locale.ROOT, "%d:%02d:%02d", hours, minutes, seconds)
        }
        return String.format(Locale.ROOT, "%d:%02d", minutes, seconds)
    }

    /**
     * Spoken form of a duration for TalkBack labels: "12 seconds", "1 minute, 5 seconds", "1 hour, 2 minutes,
     * 3 seconds". The `m:ss` badge format reads badly through a screen reader ("0:12" is announced "zero twelve"),
     * so tile accessibility labels use this instead. Same rounding and degenerate-input handling as [string].
     */
    fun accessibilityString(duration: TimeInterval): String {
        val totalSeconds = totalSeconds(duration)
        val hours = totalSeconds / SECONDS_PER_HOUR
        val minutes = (totalSeconds % SECONDS_PER_HOUR) / SECONDS_PER_MINUTE
        val seconds = totalSeconds % SECONDS_PER_MINUTE

        val parts = mutableListOf<String>()
        if (hours > 0) {
            parts += spokenUnit(hours, singular = "hour", plural = "hours")
        }
        if (minutes > 0) {
            parts += spokenUnit(minutes, singular = "minute", plural = "minutes")
        }
        if (seconds > 0 || parts.isEmpty()) {
            parts += spokenUnit(seconds, singular = "second", plural = "seconds")
        }
        return parts.joinToString(", ")
    }

    /**
     * Whole seconds, rounded half away from zero as Swift's `rounded()` does; negative, NaN and infinite
     * durations are zero.
     */
    private fun totalSeconds(duration: TimeInterval): Int {
        if (!duration.isFinite()) return 0
        return Math.round(duration).coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()
    }

    /**
     * Names one duration unit with singular/plural agreement. Branched in code rather than via a plurals
     * resource: v1 ships English-only, and keeping the branch here makes the one place that names units obvious.
     * A translator adds the plurals — and their per-language rules — when a second language lands.
     */
    private fun spokenUnit(value: Int, singular: String, plural: String): String {
        if (value == 1) {
            return "1 $singular"
        }
        return "$value $plural"
    }

    private const val SECONDS_PER_MINUTE = 60
    private const val SECONDS_PER_HOUR = 3600
}
