package com.hoiekim.turnip.home

import com.hoiekim.turnip.media.AVURLAsset
import com.hoiekim.turnip.media.SelectedVideo
import com.hoiekim.turnip.photos.PhotoLibraryError
import com.hoiekim.turnip.processing.BrowseSwipe
import com.hoiekim.turnip.processing.VideoTrashOutcome
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import java.io.File

/**
 * Processing's trash (`VideoLibraryViewModel.trash`) against an injected deleter, so no media library or prompt is
 * reached. The video is in no loaded grid, so it has no neighbor to slide to, except where a test loads one of
 * stand-in assets.
 */
class VideoLibraryTrashTests {
    @get:Rule
    val main = MainDispatcherRule()

    private val video = SelectedVideo(
        assetIdentifier = "asset-1",
        asset = AVURLAsset(File("/tmp/turnip-trash.mov")),
        duration = 4.0,
    )

    private fun model(deleteVideos: suspend (List<String>) -> Unit) =
        VideoLibraryViewModel(library = FakePhotoLibrary(), deleteVideos = deleteVideos)

    @Test
    fun deletingTheVideoAsksPhotosForItAlone() = runTest {
        val deleted = DeletedIdentifiers()
        val model = model { deleted.append(it) }

        model.trash(video)

        assertEquals(listOf(listOf("asset-1")), deleted.identifiers())
    }

    @Test
    fun aVideoWithNoNeighborClosesTheScreenOnceDeleted() = runTest {
        val model = model { }

        if (model.trash(video) !is VideoTrashOutcome.Close) {
            fail("with no video beside it, the screen leaves")
        }
    }

    /** Declining the system's own confirmation is the user changing their mind: nothing to report. */
    @Test
    fun decliningPhotosConfirmationKeepsTheVideo() = runTest {
        val model = model { throw PhotoLibraryError(PhotoLibraryError.Code.userCancelled) }

        if (model.trash(video) !is VideoTrashOutcome.Kept) {
            fail("a declined delete keeps the video and the screen")
        }
    }

    /** The next video in the grid takes the deleted one's place, as a swipe toward it would bring it. */
    @Test
    fun theNextVideoSlidesIntoTheDeletedOnesPlace() = runTest {
        val model = gridModel(listOf("asset-0", "asset-1", "asset-2"))

        val outcome = model.trash(video)
        if (outcome !is VideoTrashOutcome.Slide || outcome.value != BrowseSwipe.Direction.next) {
            return@runTest fail("a video with one after it slides the next in")
        }
        assertTrue(outcome.browse())
        assertEquals("asset-2", model.resolution?.assetIdentifier)
        model.cancelSelection()
    }

    /** At the grid's end, the one before it comes in from the other side. */
    @Test
    fun thePreviousVideoSlidesInAtTheGridsEnd() = runTest {
        val model = gridModel(listOf("asset-0", "asset-1"))

        val outcome = model.trash(video)
        if (outcome !is VideoTrashOutcome.Slide || outcome.value != BrowseSwipe.Direction.previous) {
            return@runTest fail("the last video in the grid slides the previous in")
        }
        assertTrue(outcome.browse())
        assertEquals("asset-0", model.resolution?.assetIdentifier)
        model.cancelSelection()
    }

    @Test
    fun aFailedDeleteSaysWhy() = runTest {
        class Refused : Exception("The library refused.")
        val model = model { throw Refused() }

        val outcome = model.trash(video)
        if (outcome !is VideoTrashOutcome.Failed) {
            return@runTest fail("a failed delete reports its reason")
        }
        assertEquals("The library refused.", outcome.value)
    }
}

/** A model whose grid holds [identifiers] in order, resolving into a manager that never answers. */
private fun gridModel(identifiers: List<String>): VideoLibraryViewModel {
    val model = VideoLibraryViewModel(
        library = FakePhotoLibrary(),
        // Takes a request and never answers it, so a browse stays resolving for the test to read.
        resolver = PhotoVideoResolver(StubImageManager()),
        deleteVideos = { },
    )
    model.replaceVideos(identifiers.map { stubAsset(it) })
    return model
}

private class DeletedIdentifiers {
    private val mutex = Mutex()
    private val batches = mutableListOf<List<String>>()

    suspend fun append(batch: List<String>) = mutex.withLock { batches.add(batch) }

    suspend fun identifiers(): List<List<String>> = mutex.withLock { batches.toList() }
}
