package com.hoiekim.turnip.trickdetection

import com.hoiekim.turnip.foundation.TimeInterval
import kotlin.math.truncate

/**
 * The one "2.4s"-style renderer for clip-window durations, shared by the clip list's tiles (duration and range
 * timeline) and the clip editor (its duration label and the trim timeline's timestamps) — one implementation so the
 * screens can't drift apart.
 *
 * Integer math pins exactly one decimal place: string-formatting the `Double` would lean on its shortest
 * round-trip rendering for the trailing `.0`, and the decimal separator must never follow the device locale (a
 * German-locale "2,4s" would read as a list separator next to the clip count).
 */
object ClipDurationFormatter {
    /**
     * "2.4s"-style label for a duration in seconds. Whole seconds keep the trailing `.0` — "3.0s", not "3s" — so the
     * same clip reads identically on every screen. Degenerate inputs (negative, NaN, infinite) render as "0.0s",
     * mirroring `VideoDurationFormatter`'s floor.
     */
    fun string(duration: TimeInterval): String {
        val tenths = tenths(duration)
        return "${tenths / 10}.${tenths % 10}s"
    }

    /**
     * Spoken form for TalkBack labels: "2.4 seconds", "1 second", "3 seconds". The "2.4s" badge reads as "two point
     * four s" through a screen reader, so accessibility labels take this instead — the same split
     * `VideoDurationFormatter` makes for the Home grid's tiles. Built from the same integer tenths, so the two forms
     * can never disagree about a window.
     */
    fun accessibilityString(duration: TimeInterval): String {
        val tenths = tenths(duration)
        if (tenths % 10 == 0) {
            val whole = tenths / 10
            return if (whole == 1) "1 second" else "$whole seconds"
        }
        return "${tenths / 10}.${tenths % 10} seconds"
    }

    private fun tenths(duration: TimeInterval): Int {
        val seconds = if (duration.isFinite()) maxOf(0.0, duration) else 0.0
        return (seconds * 10).roundedAwayFromZero().toInt()
    }
}

/**
 * Swift's `rounded()`: to the nearest whole number, halves away from zero (`.toNearestOrAwayFromZero`). Kotlin's
 * `round` takes halves to even and `Math.round` takes them up, so neither reproduces "1.15 → 1.2" or a negative half.
 * Subtracting the truncated part is exact in binary floating point, so the comparison with 0.5 is too.
 */
internal fun Double.roundedAwayFromZero(): Double {
    if (!isFinite()) return this
    val whole = truncate(this)
    val fraction = this - whole
    return when {
        fraction >= 0.5 -> whole + 1
        fraction <= -0.5 -> whole - 1
        else -> whole
    }
}
