package com.hoiekim.turnip.trickdetection

import com.hoiekim.turnip.cliplist.ClipListItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ClipDurationFormatterTests {
    @Test
    fun testWholeSecondsKeepTheTrailingZero() {
        // The whole-seconds decision, made once: "3.0s", not "3s", on every screen.
        assertEquals("3.0s", ClipDurationFormatter.string(3.0))
        assertEquals("0.0s", ClipDurationFormatter.string(0.0))
    }

    @Test
    fun testFractionalSecondsRoundToOneDecimalPlace() {
        assertEquals("2.4s", ClipDurationFormatter.string(2.4))
        assertEquals("2.4s", ClipDurationFormatter.string(2.37))
        assertEquals("2.3s", ClipDurationFormatter.string(2.34))
    }

    @Test
    fun testHalfTenthsRoundAwayFromZero() {
        // (1.15 * 10) is exactly 11.5 in binary floating point, and Swift's .rounded() takes halves away from zero —
        // pinning the rule the implementation inherits from the original integer-math version.
        assertEquals("1.2s", ClipDurationFormatter.string(1.15))
        assertEquals("30.0s", ClipDurationFormatter.string(29.95))
    }

    @Test
    fun testDegenerateInputsRenderAsZero() {
        // Mirrors VideoDurationFormatter's floor: never a "-2.-4s" or "nans".
        assertEquals("0.0s", ClipDurationFormatter.string(-2.0))
        assertEquals("0.0s", ClipDurationFormatter.string(Double.NaN))
        assertEquals("0.0s", ClipDurationFormatter.string(Double.POSITIVE_INFINITY))
    }

    @Test
    fun testDecimalSeparatorNeverFollowsTheLocale() {
        // Hand-built from integers, never a NumberFormat: a German-locale device must not print "2,4s".
        val label = ClipDurationFormatter.string(2.4)
        assertTrue(label.contains("."))
        assertFalse(label.contains(","))
    }

    @Test
    fun testTriageCardReadsTheSameAsTheFormatter() {
        // One window, read through the card's label.
        val window = TrickWindow(startTime = 2.0, endTime = 5.0)
        val item = ClipListItem(window = window, cropRect = NormalizedRect(minX = 0f, maxX = 1f, minY = 0f, maxY = 1f))
        assertEquals("3.0s", item.durationLabel)
        assertEquals(ClipDurationFormatter.string(3.0), item.durationLabel)
    }
}

/**
 * "2.4s" reads as "two point four s" through a screen reader, so the card label and the trim handles take a spoken
 * form instead. Built from the same integer tenths as the badge, so a window can never read as two different lengths
 * on the same screen.
 */
class ClipDurationSpokenFormTests {
    @Test
    fun testSpeaksTenthsOfASecond() {
        assertEquals("2.4 seconds", ClipDurationFormatter.accessibilityString(2.4))
        assertEquals("0.7 seconds", ClipDurationFormatter.accessibilityString(0.7))
    }

    /**
     * A whole second drops the decimal the badge keeps ("3.0s"): "three point zero seconds" is the badge's own
     * problem restated.
     */
    @Test
    fun testWholeSecondsDropTheDecimal() {
        assertEquals("3 seconds", ClipDurationFormatter.accessibilityString(3.0))
        assertEquals("1 second", ClipDurationFormatter.accessibilityString(1.0))
    }

    @Test
    fun testDegenerateInputsFloorAtZero() {
        assertEquals("0 seconds", ClipDurationFormatter.accessibilityString(0.0))
        assertEquals("0 seconds", ClipDurationFormatter.accessibilityString(-4.0))
        assertEquals("0 seconds", ClipDurationFormatter.accessibilityString(Double.NaN))
        assertEquals("0 seconds", ClipDurationFormatter.accessibilityString(Double.POSITIVE_INFINITY))
    }

    /**
     * Both forms round the same way off the same tenths, so the badge and the spoken label cannot disagree about
     * which tenth a window lands on.
     */
    @Test
    fun testRoundsTheSameWayAsTheBadge() {
        assertEquals("2.5s", ClipDurationFormatter.string(2.46))
        assertEquals("2.5 seconds", ClipDurationFormatter.accessibilityString(2.46))
        assertEquals("3.0s", ClipDurationFormatter.string(2.96))
        assertEquals("3 seconds", ClipDurationFormatter.accessibilityString(2.96))
    }
}
