package com.hoiekim.turnip.home

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pins the arithmetic behind the grid's paging. `reload()` and `loadNextPage()` themselves go through a live
 * library fetch, so the value seams are the reachable surface — the same shape as `libraryChangeUpdate`.
 */
class VideoLibraryPagingTests {
    private val threshold = VideoLibraryViewModel.loadMoreThreshold

    @Test
    fun theTileExactlyAtTheThresholdAsksForTheNextPage() {
        assertTrue(VideoLibraryViewModel.shouldLoadNextPage(tileIndex = 60 - threshold, loadedCount = 60))
    }

    @Test
    fun theTileOneShortOfTheThresholdDoesNotAskForTheNextPage() {
        assertFalse(VideoLibraryViewModel.shouldLoadNextPage(tileIndex = 60 - threshold - 1, loadedCount = 60))
    }

    @Test
    fun thePageRangeBeginsWhereTheLoadedPrefixEnds() {
        assertEquals(60..<120, VideoLibraryViewModel.pageRange(loadedCount = 60, total = 500, pageSize = 60))
    }

    /** The first load is the same arithmetic with nothing loaded yet, which is why there is one helper, not two. */
    @Test
    fun theFirstPageIsAPageStartingAtZero() {
        assertEquals(0..<60, VideoLibraryViewModel.pageRange(loadedCount = 0, total = 500, pageSize = 60))
    }

    @Test
    fun thePageRangeStopsAtTheEndOfTheLibrary() {
        assertEquals(60..<75, VideoLibraryViewModel.pageRange(loadedCount = 60, total = 75, pageSize = 60))
    }

    /**
     * Nil rather than an empty range: a fetch result is never worth asking for zero objects, and this is the guard
     * that keeps the first load of an empty library from doing it.
     */
    @Test
    fun thereIsNoPageWhenTheLibraryIsEmpty() {
        assertNull(VideoLibraryViewModel.pageRange(loadedCount = 0, total = 0, pageSize = 60))
    }

    @Test
    fun thereIsNoPageOnceEverythingIsLoaded() {
        assertNull(VideoLibraryViewModel.pageRange(loadedCount = 500, total = 500, pageSize = 60))
    }

    /** A library that shrank under the grid — assets deleted between pages — must not produce a backwards range. */
    @Test
    fun thereIsNoPageWhenTheLibraryShrankBelowTheLoadedPrefix() {
        assertNull(VideoLibraryViewModel.pageRange(loadedCount = 500, total = 120, pageSize = 60))
    }

    // MARK: - Processing's swipe-to-browse neighbor lookup

    @Test
    fun aNegativeOffsetStepsToTheIndexBefore() {
        assertEquals(4, VideoLibraryViewModel.neighborIndex(currentIndex = 5, offset = -1, count = 10))
    }

    @Test
    fun aPositiveOffsetStepsToTheIndexAfter() {
        assertEquals(6, VideoLibraryViewModel.neighborIndex(currentIndex = 5, offset = 1, count = 10))
    }

    @Test
    fun thereIsNoNeighborBeforeTheFirstVideo() {
        assertNull(VideoLibraryViewModel.neighborIndex(currentIndex = 0, offset = -1, count = 10))
    }

    @Test
    fun thereIsNoNeighborAfterTheLastVideo() {
        assertNull(VideoLibraryViewModel.neighborIndex(currentIndex = 9, offset = 1, count = 10))
    }

    /** Not a wraparound carousel: stepping off either end of the grid stays off it, however far the offset reaches. */
    @Test
    fun anOffsetPastBothEndsStaysNil() {
        assertNull(VideoLibraryViewModel.neighborIndex(currentIndex = 0, offset = -3, count = 10))
        assertNull(VideoLibraryViewModel.neighborIndex(currentIndex = 9, offset = 3, count = 10))
    }

    @Test
    fun thereIsNoNeighborInAnEmptyLibrary() {
        assertNull(VideoLibraryViewModel.neighborIndex(currentIndex = 0, offset = 1, count = 0))
    }

    // MARK: - On-demand prefix growth for a browse past the loaded grid

    @Test
    fun growthReachesExactlyTheRequestedMinimum() {
        assertEquals(60..<65, VideoLibraryViewModel.growthRange(loadedCount = 60, total = 500, minimumCount = 65))
    }

    /**
     * The range math isn't limited to one page at a time, even though the only real caller (`browseToNeighbor`)
     * only ever asks for a single asset past the loaded prefix.
     */
    @Test
    fun growthCanReachPastAFullPage() {
        assertEquals(60..<150, VideoLibraryViewModel.growthRange(loadedCount = 60, total = 500, minimumCount = 150))
    }

    @Test
    fun growthStopsAtTheEndOfTheLibrary() {
        assertEquals(60..<75, VideoLibraryViewModel.growthRange(loadedCount = 60, total = 75, minimumCount = 200))
    }

    @Test
    fun thereIsNoGrowthOnceTheLoadedPrefixAlreadyReachesTheMinimum() {
        assertNull(VideoLibraryViewModel.growthRange(loadedCount = 60, total = 500, minimumCount = 60))
    }

    /**
     * The same shrink guard as `pageRange`: a library that lost assets between browses must not produce a
     * backwards range.
     */
    @Test
    fun thereIsNoGrowthWhenTheLibraryShrankBelowTheLoadedPrefix() {
        assertNull(VideoLibraryViewModel.growthRange(loadedCount = 500, total = 120, minimumCount = 600))
    }
}
