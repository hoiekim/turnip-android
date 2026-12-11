package com.hoiekim.turnip.home

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pins the two decisions `VideoLibraryViewModel.apply(change)` makes about a library change, as plain values: the
 * change itself comes from a live library.
 */
class VideoLibraryChangeUpdateTests {
    @Test
    fun prefixNeverShrinksBelowWhatTheUserHasScrolledThrough() {
        val update = VideoLibraryViewModel.libraryChangeUpdate(
            loadedCount = 180,
            hasIncrementalChanges = true,
            changedIdentifiers = { emptyList() },
        )

        assertEquals(180, update.prefixCount)
    }

    @Test
    fun prefixIsAtLeastOnePageWhenLessThanAPageIsLoaded() {
        val update = VideoLibraryViewModel.libraryChangeUpdate(
            loadedCount = 4,
            hasIncrementalChanges = true,
            changedIdentifiers = { emptyList() },
        )

        assertEquals(VideoLibraryViewModel.pageSize, update.prefixCount)
    }

    @Test
    fun incrementalChangeInvalidatesExactlyTheChangedAssets() {
        val update = VideoLibraryViewModel.libraryChangeUpdate(
            loadedCount = 60,
            hasIncrementalChanges = true,
            changedIdentifiers = { listOf("asset-3", "asset-7") },
        )

        assertEquals(setOf("asset-3", "asset-7"), update.invalidatedIdentifiers)
    }

    @Test
    fun nonIncrementalChangeInvalidatesNothingAndNeverReadsChangedObjects() {
        // `changedObjects` is only meaningful for an incremental change; reading it otherwise would invalidate an
        // arbitrary set of tiles.
        var readChangedObjects = false
        val update = VideoLibraryViewModel.libraryChangeUpdate(
            loadedCount = 60,
            hasIncrementalChanges = false,
            changedIdentifiers = {
                readChangedObjects = true
                listOf("asset-3")
            },
        )

        assertTrue(update.invalidatedIdentifiers.isEmpty())
        assertFalse(readChangedObjects)
    }
}
