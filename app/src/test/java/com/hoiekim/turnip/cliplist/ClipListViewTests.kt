package com.hoiekim.turnip.cliplist

import com.hoiekim.turnip.clipeditor.ClipEditorResult
import com.hoiekim.turnip.clipeditor.ClipEditorSource
import com.hoiekim.turnip.trickdetection.NormalizedRect
import com.hoiekim.turnip.trickdetection.TrickWindow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The pure logic the Clip List views keep beside them: titles, the delete's cut, and the cards' and flight's math. */
class ClipListViewTests {
    // ClipListView

    @Test
    fun titleNamesTheModeAndTheMarkedCount() {
        assertEquals("Clips", ClipListView.title(isSelecting = false, selectedCount = 3))
        assertEquals("Select Clips", ClipListView.title(isSelecting = true, selectedCount = 0))
        assertEquals("2 Selected", ClipListView.title(isSelecting = true, selectedCount = 2))
    }

    @Test
    fun deleteSlidesWhileTheLastTileLeftIsNextToTheScreen() {
        // Ten clips over two columns, the screen from the fourth row (clips 6 and 7): six left end on row 2.
        assertFalse(
            ClipListView.emptiesRowsAboveScreen(
                leadingSlots = 0,
                clipCount = 10,
                removedCount = 4,
                firstOnScreen = 6,
                gridColumns = 2,
            ),
        )
    }

    @Test
    fun deleteCutsWhenAWholeEmptiedRowLiesAboveTheScreen() {
        // Four left end on row 1; the screen starts on row 3, past the emptied row 2.
        assertTrue(
            ClipListView.emptiesRowsAboveScreen(
                leadingSlots = 0,
                clipCount = 10,
                removedCount = 6,
                firstOnScreen = 6,
                gridColumns = 2,
            ),
        )
    }

    @Test
    fun theOriginalTileTakesTheFirstSlot() {
        // With the Original first, three left fill slots 1 to 3 (rows 0 and 1), and clip 4 sits in slot 5, row 2:
        // next to the last row left, so the delete slides.
        assertFalse(
            ClipListView.emptiesRowsAboveScreen(
                leadingSlots = 1,
                clipCount = 8,
                removedCount = 5,
                firstOnScreen = 4,
                gridColumns = 2,
            ),
        )
        // Without it, the same three end on row 1 and clip 6 starts row 3.
        assertTrue(
            ClipListView.emptiesRowsAboveScreen(
                leadingSlots = 0,
                clipCount = 8,
                removedCount = 5,
                firstOnScreen = 6,
                gridColumns = 2,
            ),
        )
    }

    @Test
    fun deleteSlidesWhenEveryClipGoesOrNoneIsOnScreen() {
        assertFalse(
            ClipListView.emptiesRowsAboveScreen(
                leadingSlots = 0,
                clipCount = 6,
                removedCount = 6,
                firstOnScreen = 4,
                gridColumns = 2,
            ),
        )
        assertFalse(
            ClipListView.emptiesRowsAboveScreen(
                leadingSlots = 0,
                clipCount = 10,
                removedCount = 8,
                firstOnScreen = null,
                gridColumns = 2,
            ),
        )
    }

    @Test
    fun aTileIsOnScreenFromHalfItsHeight() {
        assertTrue(ClipListView.isHalfOnScreen(itemStart = 0, itemEnd = 100, viewportStart = 0, viewportEnd = 800))
        assertTrue(ClipListView.isHalfOnScreen(itemStart = 750, itemEnd = 850, viewportStart = 0, viewportEnd = 800))
        assertFalse(ClipListView.isHalfOnScreen(itemStart = 760, itemEnd = 860, viewportStart = 0, viewportEnd = 800))
        assertFalse(ClipListView.isHalfOnScreen(itemStart = -60, itemEnd = 40, viewportStart = 0, viewportEnd = 800))
        assertFalse(ClipListView.isHalfOnScreen(itemStart = 10, itemEnd = 10, viewportStart = 0, viewportEnd = 800))
    }

    // ClipCard

    @Test
    fun loopTimeCountsFromTheWindowStart() {
        assertEquals(2.5, ClipCard.loopTime(windowStart = 2.0, positionMillis = 500)!!, 1e-9)
        assertEquals(2.0, ClipCard.loopTime(windowStart = 2.0, positionMillis = 0)!!, 1e-9)
        assertNull(ClipCard.loopTime(windowStart = 2.0, positionMillis = -1))
    }

    // ClipRangeTimelineView

    @Test
    fun timelineDescribesTheWindowInTheVideo() {
        assertEquals(
            "Clip from 2.0s to 5.5s of 15.0s",
            ClipRangeTimelineView.accessibilityDescription(TrickWindow(startTime = 2.0, endTime = 5.5), 15.0),
        )
    }

    @Test
    fun timelinePositionsClampOntoTheTrack() {
        assertEquals(50.0, ClipRangeTimelineView.position(time = 5.0, span = 10.0, width = 100.0), 1e-9)
        assertEquals(0.0, ClipRangeTimelineView.position(time = -1.0, span = 10.0, width = 100.0), 1e-9)
        assertEquals(100.0, ClipRangeTimelineView.position(time = 12.0, span = 10.0, width = 100.0), 1e-9)
    }

    // OriginalTakeTile

    @Test
    fun originalStateReadsSavedOverWhatTheSaveDoes() {
        assertEquals("Keep", OriginalTakeTile.stateLabel(keeps = true, isSaved = false))
        assertEquals("Discard", OriginalTakeTile.stateLabel(keeps = false, isSaved = false))
        assertEquals("Saved", OriginalTakeTile.stateLabel(keeps = false, isSaved = true))
    }

    // ClipExpansionContainer

    @Test
    fun predictedEndProjectsTheFlickPastTheLift() {
        assertEquals(100.0, ClipExpansionContainer.predictedEndTranslation(translation = 100.0, velocity = 0.0), 1e-9)
        // 1000 dp/s decays by 0.998 a millisecond: 0.998 / 0.002 = 499 ms' worth at 1 dp/ms.
        assertEquals(
            100.0 + 499.0,
            ClipExpansionContainer.predictedEndTranslation(translation = 100.0, velocity = 1000.0),
            1e-6,
        )
    }

    @Test
    fun closingFlightLandsWhereTheLoopPausedWhenNothingChanged() {
        val source = editorSource(TrickWindow(startTime = 2.0, endTime = 5.0))
        val result = ClipEditorResult(window = source.window, cropRect = source.cropRect)
        assertEquals(3.2, ClipExpansionContainer.landingTime(source, result, duration = 10.0, sourceTime = 3.2), 1e-9)
    }

    @Test
    fun closingFlightComparesWithTheWindowTheEditorClampedTo() {
        // The detector's trailing buffer ran past the file: the editor opened on the clamped window.
        val source = editorSource(TrickWindow(startTime = 8.0, endTime = 12.0))
        val result = ClipEditorResult(window = TrickWindow(startTime = 8.0, endTime = 10.0), cropRect = source.cropRect)
        assertEquals(9.1, ClipExpansionContainer.landingTime(source, result, duration = 10.0, sourceTime = 9.1), 1e-9)
    }

    @Test
    fun closingFlightLandsOnTheNewPosterFrameAfterAnEdit() {
        val source = editorSource(TrickWindow(startTime = 2.0, endTime = 5.0))
        val trimmed = ClipEditorResult(window = TrickWindow(startTime = 3.0, endTime = 5.0), cropRect = source.cropRect)
        assertEquals(4.0, ClipExpansionContainer.landingTime(source, trimmed, duration = 10.0, sourceTime = 3.2), 1e-9)
        val reframed = ClipEditorResult(window = source.window, cropRect = NormalizedRect(0.1f, 0.9f, 0f, 1f))
        assertEquals(3.5, ClipExpansionContainer.landingTime(source, reframed, duration = 10.0, sourceTime = 3.2), 1e-9)
    }

    private fun editorSource(window: TrickWindow) = ClipEditorSource(
        window = window,
        cropRect = NormalizedRect(minX = 0f, maxX = 1f, minY = 0f, maxY = 1f),
        asset = "file:///dev/null",
        poseFrames = emptyList(),
    )
}
