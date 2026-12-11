package com.hoiekim.turnip.home

import org.junit.Assert.assertEquals
import org.junit.Test

class VideoDurationFormatterTests {
    @Test
    fun minutesAndSecondsWithoutHours() {
        assertEquals("0:00", VideoDurationFormatter.string(0.0))
        assertEquals("0:07", VideoDurationFormatter.string(7.0))
        assertEquals("1:05", VideoDurationFormatter.string(65.0))
        assertEquals("59:59", VideoDurationFormatter.string(3599.0))
    }

    @Test
    fun hoursOnlyWhenNeeded() {
        assertEquals("1:00:00", VideoDurationFormatter.string(3600.0))
        assertEquals("1:02:03", VideoDurationFormatter.string(3723.0))
    }

    @Test
    fun roundsToNearestSecond() {
        assertEquals("0:07", VideoDurationFormatter.string(7.4))
        assertEquals("0:08", VideoDurationFormatter.string(7.6))
        // Rounding must carry into the minutes field, not print "0:60".
        assertEquals("1:00", VideoDurationFormatter.string(59.7))
    }

    @Test
    fun degenerateInputsFormatAsZero() {
        assertEquals("0:00", VideoDurationFormatter.string(-5.0))
        assertEquals("0:00", VideoDurationFormatter.string(Double.NaN))
        assertEquals("0:00", VideoDurationFormatter.string(Double.POSITIVE_INFINITY))
    }

    // MARK: - accessibilityString

    @Test
    fun spokenSeconds() {
        assertEquals("0 seconds", VideoDurationFormatter.accessibilityString(0.0))
        assertEquals("1 second", VideoDurationFormatter.accessibilityString(1.0))
        assertEquals("7 seconds", VideoDurationFormatter.accessibilityString(7.0))
        assertEquals("59 seconds", VideoDurationFormatter.accessibilityString(59.0))
    }

    @Test
    fun spokenMinutesAndHours() {
        assertEquals("1 minute", VideoDurationFormatter.accessibilityString(60.0))
        assertEquals("1 minute, 1 second", VideoDurationFormatter.accessibilityString(61.0))
        assertEquals("1 minute, 5 seconds", VideoDurationFormatter.accessibilityString(65.0))
        assertEquals("1 hour", VideoDurationFormatter.accessibilityString(3600.0))
        assertEquals("1 hour, 2 minutes, 3 seconds", VideoDurationFormatter.accessibilityString(3723.0))
        assertEquals("1 hour, 1 minute, 1 second", VideoDurationFormatter.accessibilityString(3661.0))
    }

    @Test
    fun spokenZeroUnitsAreOmitted() {
        // Only nonzero units are named — "1 hour", not "1 hour, 0 minutes, 0 seconds".
        assertEquals("2 minutes", VideoDurationFormatter.accessibilityString(120.0))
        assertEquals("2 hours", VideoDurationFormatter.accessibilityString(7200.0))
    }

    @Test
    fun spokenDegenerateInputs() {
        assertEquals("0 seconds", VideoDurationFormatter.accessibilityString(-5.0))
        assertEquals("0 seconds", VideoDurationFormatter.accessibilityString(Double.NaN))
        assertEquals("0 seconds", VideoDurationFormatter.accessibilityString(Double.POSITIVE_INFINITY))
    }

    @Test
    fun spokenRoundsToNearestSecond() {
        assertEquals("8 seconds", VideoDurationFormatter.accessibilityString(7.6))
        // Rounding must carry into the minutes field, not print "0 minutes, 60 seconds".
        assertEquals("1 minute", VideoDurationFormatter.accessibilityString(59.7))
    }
}
