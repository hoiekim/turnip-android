package com.hoiekim.turnip.profile

import org.junit.Assert.assertEquals
import org.junit.Test

/** Needs a name's primary button, who-is-in-it carrying to a video's later clips, and where a removal lands. */
class LibraryNamingViewTests {
    @Test
    fun primaryButtonSaysDoneOnTheLastClip() {
        assertEquals("Done", LibraryNamingView.primaryTitle(isLast = true, clip = libraryClip(), draft = ""))
        assertEquals("Done", LibraryNamingView.primaryTitle(isLast = true, clip = null, draft = ""))
    }

    @Test
    fun primaryButtonSkipsAClipLeftWithoutAName() {
        assertEquals("Skip", LibraryNamingView.primaryTitle(isLast = false, clip = libraryClip(), draft = ""))
        assertEquals("Skip", LibraryNamingView.primaryTitle(isLast = false, clip = libraryClip(), draft = "   "))
        assertEquals("Skip", LibraryNamingView.primaryTitle(isLast = false, clip = null, draft = "cork"))
        assertEquals("Next", LibraryNamingView.primaryTitle(isLast = false, clip = libraryClip(), draft = "cork"))
        assertEquals(
            "Next",
            LibraryNamingView.primaryTitle(isLast = false, clip = libraryClip(names = listOf("cork")), draft = ""),
        )
    }

    @Test
    fun whoIsInItCarriesFromAVideosFirstClipToItsLaterOnesThatMatched() {
        val first = libraryClip(source = "a")
        val other = libraryClip(source = "b")
        val second = libraryClip(source = "a")
        val someoneElse = libraryClip(source = "a", isMe = false)
        val clips = listOf(first, other, second, someoneElse)
        assertEquals(listOf(second), LibraryNamingView.isMeFollowers(clips, first))
        assertEquals(emptyList<LibraryClip>(), LibraryNamingView.isMeFollowers(clips, second))
        assertEquals(emptyList<LibraryClip>(), LibraryNamingView.isMeFollowers(clips, other))
    }

    @Test
    fun aRemovalLandsInPlaceOrOnTheNewLastClip() {
        assertEquals(1, LibraryNamingView.indexAfterRemoval(index = 1, remaining = 3))
        assertEquals(1, LibraryNamingView.indexAfterRemoval(index = 2, remaining = 2))
        assertEquals(0, LibraryNamingView.indexAfterRemoval(index = 0, remaining = 1))
    }

    @Test
    fun aFlickIsPredictedAQuarterSecondAhead() {
        assertEquals(50.0, PagingDrag.predictedEndTranslation(translation = 0.0, velocity = 200.0), 1e-9)
        assertEquals(-130.0, PagingDrag.predictedEndTranslation(translation = -30.0, velocity = -400.0), 1e-9)
        assertEquals(12.0, PagingDrag.predictedEndTranslation(translation = 12.0, velocity = 0.0), 0.0)
    }
}
