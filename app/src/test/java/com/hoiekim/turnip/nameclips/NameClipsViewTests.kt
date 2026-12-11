package com.hoiekim.turnip.nameclips

import androidx.compose.foundation.gestures.Orientation
import org.junit.Assert.assertEquals
import org.junit.Test

/** The pure logic [NameClipsView] keeps beside it: its title and the axis a drag commits to. */
class NameClipsViewTests {
    @Test
    fun titleCountsThePageOrSaysClipsWithNoneLeft() {
        assertEquals("1 of 4", NameClipsView.title(index = 0, count = 4))
        assertEquals("4 of 4", NameClipsView.title(index = 3, count = 4))
        assertEquals("Clips", NameClipsView.title(index = 0, count = 0))
    }

    @Test
    fun dragGoesAcrossOnlyWhenItMovedMoreAcrossThanDown() {
        assertEquals(Orientation.Horizontal, NameClipsView.dragAxis(dx = -30.0, dy = 10.0))
        assertEquals(Orientation.Vertical, NameClipsView.dragAxis(dx = 10.0, dy = -30.0))
        // A tie reads as a scroll: the page's own scroll keeps it.
        assertEquals(Orientation.Vertical, NameClipsView.dragAxis(dx = 20.0, dy = 20.0))
    }
}
