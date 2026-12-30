package com.hoiekim.turnip.profile

import com.hoiekim.turnip.contribution.TrickVocabulary
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDate

/** A gallery row's grid: its titles, its selection, the tricks "Same Trick As…" offers, and its tiles' hints. */
class TrickClipsViewTests {
    private val day = LocalDate.of(2026, 12, 1)

    @Test
    fun titleNamesTheRowOrCountsTheSelection() {
        assertEquals("Gainer", TrickClipsView.title(isSelecting = false, selectedCount = 2, rowTitle = "Gainer"))
        assertEquals("Select Clips", TrickClipsView.title(isSelecting = true, selectedCount = 0, rowTitle = "Gainer"))
        assertEquals("3 Selected", TrickClipsView.title(isSelecting = true, selectedCount = 3, rowTitle = "Gainer"))
    }

    @Test
    fun rowTitleFallsBackToTheScopesKeyAndDay() {
        val scope = TrickGallery.Scope(filter = TrickGallery.Filter.mine, day = day, trickKey = "gainer")
        val expected = "Gainer · ${ProfileAccessibility.galleryDay(day)}"
        assertEquals(expected, TrickClipsView.rowTitle(row = null, scope = scope))
        val all = TrickGallery.Scope(filter = TrickGallery.Filter.mine, day = null, trickKey = null)
        assertEquals("All tricks", TrickClipsView.rowTitle(row = null, scope = all))
    }

    @Test
    fun selectionKeepsOnlyClipsStillInTheGrid() {
        val kept = libraryClip(names = listOf("gainer"))
        val other = libraryClip(names = listOf("gainer"))
        val gone = libraryClip(names = listOf("gainer"))
        val scope = TrickGallery.Scope(filter = TrickGallery.Filter.mine, day = null, trickKey = "gainer")
        val row = TrickGallery.Row(scope = scope, trick = Trick("gainer", "gainer"), clips = listOf(kept, other))
        assertEquals(listOf(kept), TrickClipsView.selectedClips(row, setOf(kept.id, gone.id)))
        assertEquals(emptyList<LibraryClip>(), TrickClipsView.selectedClips(null, setOf(kept.id)))
    }

    @Test
    fun deleteButtonCountsTheMarkedClips() {
        assertEquals("Delete", TrickClipsView.deleteTitle(0))
        assertEquals("Delete 1 clip", TrickClipsView.deleteTitle(1))
        assertEquals("Delete 4 clips", TrickClipsView.deleteTitle(4))
    }

    @Test
    fun ownTricksSpanBothFiltersOnceEach() {
        val clips = listOf(
            libraryClip(names = listOf("gainer")),
            libraryClip(names = listOf("cork"), isMe = false),
            libraryClip(names = listOf("gainer"), isMe = false),
        )
        val vocabulary = TrickVocabulary(taxonomyVersion = 1, entries = emptyList())
        val keys = TrickClipsView.ownTricks(clips, vocabulary).map { it.key }
        assertEquals(keys.toSet().size, keys.size)
        assertEquals(setOf("gainer", "cork"), keys.toSet())
        assertEquals("gainer", keys.first())
    }

    @Test
    fun tileHintSaysWhatATapDoes() {
        assertEquals("Opens the clip", LibraryClipTile.hint(null))
        assertEquals("Marks the clip for deleting", LibraryClipTile.hint(false))
        assertEquals("Marks the clip for deleting", LibraryClipTile.hint(true))
    }

    @Test
    fun spinachSelectionPreservesTapOrderAndDropsMissingClips() {
        val first = libraryClip(names = listOf("gainer"))
        val second = libraryClip(names = listOf("gainer"))
        val gone = libraryClip(names = listOf("gainer"))
        val scope = TrickGallery.Scope(filter = TrickGallery.Filter.mine, day = null, trickKey = "gainer")
        val row = TrickGallery.Row(scope = scope, trick = Trick("gainer", "gainer"), clips = listOf(first, second))

        assertEquals(
            listOf(second, first),
            TrickClipsView.selectedSpinachClips(row, listOf(second.id, gone.id, first.id)),
        )
        assertEquals(emptyList<LibraryClip>(), TrickClipsView.selectedSpinachClips(null, listOf(first.id)))
        assertEquals("Spinach", TrickClipsView.spinachTitle(0))
        assertEquals("2 Selected", TrickClipsView.spinachTitle(2))
    }
}
