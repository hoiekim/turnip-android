package com.hoiekim.turnip.profile

import com.hoiekim.turnip.processing.BrowseSwipe
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.UUID

/** The Clip view's pager, its swipe up, and what its pages say. */
class LibraryClipViewTests {
    @Test
    fun pagesThroughTheGridAsItOpenedLessDeletedClips() {
        val a = libraryClip()
        val b = libraryClip()
        val c = libraryClip()
        val library = listOf(c, a) // `b` was deleted; the library's order is not the grid's
        assertEquals(listOf(a, c), LibraryClipView.clips(a.id, listOf(a.id, b.id, c.id), library))
    }

    @Test
    fun aClipMissingFromItsGridPagesAlone() {
        val a = libraryClip()
        val b = libraryClip()
        assertEquals(listOf(a), LibraryClipView.clips(a.id, listOf(b.id), listOf(a, b)))
        assertEquals(emptyList<LibraryClip>(), LibraryClipView.clips(UUID.randomUUID(), emptyList(), listOf(a, b)))
    }

    @Test
    fun aSwipeUpGoesAsFarOrAsFastAsAPageTurn() {
        assertTrue(LibraryClipView.isSwipeUp(-BrowseSwipe.commitDistance, 0.0))
        assertTrue(LibraryClipView.isSwipeUp(-10.0, -BrowseSwipe.flickDistance))
        assertFalse(LibraryClipView.isSwipeUp(-BrowseSwipe.commitDistance + 1, -BrowseSwipe.flickDistance + 1))
        assertFalse(LibraryClipView.isSwipeUp(BrowseSwipe.commitDistance, BrowseSwipe.flickDistance))
    }

    @Test
    fun namesButtonJoinsTheNamesOrAsksForOne() {
        assertEquals("Add a name", LibraryClipView.title(libraryClip()))
        assertEquals("Cork + Hook", LibraryClipView.title(libraryClip(names = listOf("Cork", "Hook"))))
    }

    @Test
    fun detailsGiveTheRecordingTimeAndLength() {
        val clip = libraryClip(duration = 1.5)
        val date = DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)
            .withZone(ZoneOffset.UTC)
            .format(clip.recordedAt)
        assertEquals("Recorded $date · 1.5s", LibraryClipView.details(clip, ZoneOffset.UTC))
    }
}
