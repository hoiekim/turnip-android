package com.hoiekim.turnip.cliplist

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The Clip List's TalkBack wording is its own contract: nothing crashes when a label drops the clip's position or
 * miscounts a save, the screen just lies to a listener. Each case pins the full string so a dropped clause fails
 * rather than degrades.
 */
class ClipListAccessibilityTests {
    @Test
    fun cardLabelCountsOffTheClipsPosition() {
        assertEquals(
            "Clip 2 of 3, 2.4 seconds",
            ClipListAccessibility.cardLabel(
                clipNumber = 2,
                clipCount = 3,
                spokenDuration = "2.4 seconds",
                hasThumbnail = true,
            ),
        )
    }

    /**
     * The UI-test harness waits on this clause to prove the thumbnail fallback engaged, and a listener otherwise has
     * no way to know the tile is showing a grey square.
     */
    @Test
    fun cardLabelReportsAMissingThumbnail() {
        assertEquals(
            "Clip 1 of 1, 2.4 seconds, thumbnail placeholder",
            ClipListAccessibility.cardLabel(
                clipNumber = 1,
                clipCount = 1,
                spokenDuration = "2.4 seconds",
                hasThumbnail = false,
            ),
        )
    }

    /**
     * A run that found clips announces nothing of its own, so this label is where its result reaches a listener —
     * including the zero case, which must not read as an empty screen.
     */
    @Test
    fun gridLabelCountsTheDetectedClips() {
        assertEquals("3 clips", ClipListAccessibility.gridLabel(clipCount = 3))
        assertEquals("1 clip", ClipListAccessibility.gridLabel(clipCount = 1))
        assertEquals("No clips", ClipListAccessibility.gridLabel(clipCount = 0))
    }

    /** A Clip List tile's names reach a listener only through its label, since its caption is skipped. */
    @Test
    fun namesLabelReadsATilesNamesAsAList() {
        assertEquals("named cork", ClipListAccessibility.namesLabel(listOf("cork")))
        assertEquals("named cork and gainer", ClipListAccessibility.namesLabel(listOf("cork", "gainer")))
    }

    /** The selection's delete button says how many clips go, in the count's own number. */
    @Test
    fun deleteClipsCountsTheMarkedClips() {
        assertEquals("Delete 1 Clip", ClipListAccessibility.deleteClips(count = 1))
        assertEquals("Delete 3 Clips", ClipListAccessibility.deleteClips(count = 3))
    }

    @Test
    fun doneValueCountsWhatTheTapCommitsTo() {
        assertEquals("Saves 3 clips to your gallery", ClipListAccessibility.saveClipsValue(clipCount = 3))
        assertEquals("Saves 1 clip to your gallery", ClipListAccessibility.saveClipsValue(clipCount = 1))
    }

    @Test
    fun saveAnnouncementsAgreeInNumber() {
        assertEquals("Saving 1 clip to your gallery", ClipListAccessibility.saveStarting(clipCount = 1))
        assertEquals("Saving 4 clips to your gallery", ClipListAccessibility.saveStarting(clipCount = 4))
        assertEquals("Saved 1 clip to your gallery", ClipListAccessibility.saveFinished(clipCount = 1))
        assertEquals("Saved 4 clips to your gallery", ClipListAccessibility.saveFinished(clipCount = 4))
    }

    /**
     * A run reports its failures together, so an unnumbered reason leaves a listener unable to tell which clip it
     * belongs to.
     */
    @Test
    fun saveFailureNumbersTheClipItBelongsTo() {
        assertEquals(
            "Clip 2 of 3: Export failed",
            ClipListAccessibility.saveFailure(clipNumber = 2, clipCount = 3, reason = "Export failed"),
        )
    }

    /** A one-clip run has nothing to disambiguate, so the number would only add words to read. */
    @Test
    fun saveFailureDropsTheNumberForASingleClipRun() {
        assertEquals(
            "Export failed",
            ClipListAccessibility.saveFailure(clipNumber = 1, clipCount = 1, reason = "Export failed"),
        )
    }
}
