package com.hoiekim.turnip.designsystem

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Which chips a one-line row shows, and how wide: whole while they fit, the first that doesn't cut short so it ends
 * in an ellipsis, the rest left out.
 */
class ChipLineTests {
    private fun widths(ideal: List<Double>, available: Double): List<Double?> =
        ChipLine.widths(ideal = ideal, spacing = 4.0, available = available, minimumCutWidth = 28.0)

    @Test
    fun chipsThatFitKeepTheirOwnWidths() {
        assertEquals(listOf(30.0, 40.0), widths(listOf(30.0, 40.0), 100.0))
        assertEquals(
            "two chips and the gap fill the line exactly",
            listOf(48.0, 48.0),
            widths(listOf(48.0, 48.0), 100.0),
        )
        assertEquals(emptyList<Double?>(), widths(emptyList(), 100.0))
    }

    @Test
    fun theFirstChipThatDoesntFitIsCutToTheRoomLeftAndTheRestLeftOut() {
        assertEquals(listOf(30.0, 66.0), widths(listOf(30.0, 80.0), 100.0))
        assertEquals(
            "a chip after the cut one is left out",
            listOf(30.0, 66.0, null),
            widths(listOf(30.0, 80.0, 20.0), 100.0),
        )
    }

    /**
     * Too little room to show a cut chip's ellipsis: it is left out, and the chip before it is cut instead, so the
     * line still ends in one.
     */
    @Test
    fun tooLittleRoomCutsTheChipBefore() {
        assertEquals(listOf(30.0, 39.0, null), widths(listOf(30.0, 40.0, 50.0), 100.0))
    }

    @Test
    fun aFirstChipWiderThanTheLineIsCutToIt() {
        assertEquals(listOf(100.0), widths(listOf(150.0), 100.0))
        assertEquals(listOf(100.0, null), widths(listOf(150.0, 20.0), 100.0))
    }
}
