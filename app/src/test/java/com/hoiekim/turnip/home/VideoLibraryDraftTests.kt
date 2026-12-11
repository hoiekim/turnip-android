package com.hoiekim.turnip.home

import com.hoiekim.turnip.cliplist.ClipListItem
import com.hoiekim.turnip.drafts.Draft
import com.hoiekim.turnip.drafts.DraftAnalysis
import com.hoiekim.turnip.drafts.DraftStore
import com.hoiekim.turnip.foundation.uuidString
import com.hoiekim.turnip.pose.PoseFrameResult
import com.hoiekim.turnip.processing.VideoTrashOutcome
import com.hoiekim.turnip.trickdetection.NormalizedRect
import com.hoiekim.turnip.trickdetection.TrickWindow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.util.UUID

/**
 * Home's side of a draft (`VideoLibraryViewModel`): opening a camera take's draft, reopening one from the Drafts row
 * where it was left, its trash, and its files going once it is done with.
 */
class VideoLibraryDraftTests {
    @get:Rule
    val main = MainDispatcherRule()

    @get:Rule
    val temporary = AppDirectoriesRule()

    private lateinit var directory: File

    @Before
    fun setUp() {
        directory = File(temporary.root, "turnip-home-drafts-${UUID.randomUUID().uuidString}")
    }

    private fun model(store: DraftStore, deleteVideos: suspend (List<String>) -> Unit = { }) =
        VideoLibraryViewModel(library = FakePhotoLibrary(), drafts = store, deleteVideos = deleteVideos)

    private suspend fun makeDraft(store: DraftStore): Draft {
        val take = File(temporary.root, "take-${UUID.randomUUID().uuidString}.mov")
        take.writeText("take")
        return store.create(take)
    }

    private fun folderExists(draft: Draft): Boolean = File(directory, draft.id.uuidString).exists()

    /**
     * Waits for a reopen's read of the draft's analysis to land the draft on `path`: drains the main thread's
     * queue, and gives work the store moved off it real time to finish.
     */
    private suspend fun TestScope.waitForPath(model: VideoLibraryViewModel) {
        var attempts = 0
        while (true) {
            advanceUntilIdle()
            if (model.path.isNotEmpty() || attempts == 200) break
            withContext(Dispatchers.Default) { delay(10) }
            attempts += 1
        }
        assertFalse("The draft never opened", model.path.isEmpty())
    }

    private fun clip(start: Double) = ClipListItem(
        window = TrickWindow(startTime = start, endTime = start + 2),
        cropRect = NormalizedRect(minX = 0f, maxX = 1f, minY = 0f, maxY = 1f),
    )

    @Test
    fun aTakeOpensAsItsDraftWithNothingToResolve() = runTest {
        val store = DraftStore(directory)
        val draft = makeDraft(store)
        val model = model(store)

        model.open(draft, detectedClips = null, partialPose = null)

        val video = unwrap(model.path.lastOrNull())
        assertEquals(draft.id, video.draftID)
        assertEquals(draft.assetIdentifier, video.assetIdentifier)
        assertEquals(store.videoURL(draft.id)?.toURI(), video.asset.url)
        assertNull(video.detectedClips)
        assertNull(video.draftClips)
    }

    /** Leaving a draft keeps it; leaving one that is done with deletes it. */
    @Test
    fun leavingADraftKeepsItUnlessItIsDoneWith() = runTest {
        val store = DraftStore(directory)
        val kept = makeDraft(store)
        val saved = makeDraft(store)
        val model = model(store)

        model.open(kept, detectedClips = null, partialPose = null)
        model.path = emptyList()
        model.open(saved, detectedClips = null, partialPose = null)
        store.finish(saved.id)
        assertTrue("Still on screen", folderExists(saved))
        model.path = emptyList()

        assertTrue(folderExists(kept))
        assertFalse(folderExists(saved))
        assertEquals(listOf(kept.id), store.drafts.map { it.id })
    }

    /** A draft's trash deletes the draft, never anything in the library, and the screen leaves. */
    @Test
    fun trashingADraftDeletesTheDraftAlone() = runTest {
        val store = DraftStore(directory)
        val draft = makeDraft(store)
        val photos = PhotosDeletions()
        val model = model(store) { photos.record(it) }
        model.open(draft, detectedClips = null, partialPose = null)
        val video = unwrap(model.path.lastOrNull())

        if (model.trash(video) !is VideoTrashOutcome.Close) {
            return@runTest fail("a trashed draft's screen leaves")
        }
        assertEquals(emptyList<List<String>>(), photos.batches())
        assertEquals(emptyList<Draft>(), store.drafts)
        model.path = emptyList()
        assertFalse(folderExists(draft))
    }

    /**
     * A draft that reached the clip list analyzed reopens there, with its clips, even when the reopen comes before
     * the analysis has finished writing.
     */
    @Test
    fun anAnalyzedDraftReopensOnItsClips() = runTest {
        val store = DraftStore(directory)
        val draft = makeDraft(store)
        val clips = listOf(clip(1.0), clip(5.0))
        store.update(draft.id) { it.copy(clips = clips) }
        val frame = PoseFrameResult(frameIndex = 3, timestamp = 0.1, keypoints = emptyList())
        store.saveAnalysis(DraftAnalysis(poseFrames = listOf(frame)), draft.id)
        val model = model(store)

        model.reopen(draft)
        waitForPath(model)

        val video = unwrap(model.path.lastOrNull())
        assertEquals(clips, video.draftClips)
        assertEquals(0, video.detectedClips?.clips?.size)
        assertEquals(listOf(3), video.detectedClips?.poseFrames?.map { it.frameIndex })
    }

    /**
     * One that went to the clip list by "Clip it", with no analysis kept, reopens on Processing, where the analysis
     * can still run.
     */
    @Test
    fun aDraftNeverAnalyzedReopensOnProcessing() = runTest {
        val store = DraftStore(directory)
        val draft = makeDraft(store)
        store.update(draft.id) { it.copy(clips = listOf(clip(1.0))) }
        val model = model(store)

        model.reopen(draft)
        waitForPath(model)

        val video = unwrap(model.path.lastOrNull())
        assertNull(video.detectedClips)
        assertNull(video.draftClips)
        assertEquals(draft.id, video.draftID)
    }

    /** `XCTUnwrap`. */
    private fun <T : Any> unwrap(value: T?): T {
        assertNotNull(value)
        return value!!
    }
}

private class PhotosDeletions {
    private val mutex = Mutex()
    private val recorded = mutableListOf<List<String>>()

    suspend fun record(batch: List<String>) {
        mutex.withLock { recorded.add(batch) }
    }

    suspend fun batches(): List<List<String>> = mutex.withLock { recorded.toList() }
}
