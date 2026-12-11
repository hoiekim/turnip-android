package com.hoiekim.turnip.cliplist

import com.hoiekim.turnip.clipeditor.ClipEditorResult
import com.hoiekim.turnip.drafts.Draft
import com.hoiekim.turnip.drafts.DraftStore
import com.hoiekim.turnip.foundation.uuidString
import com.hoiekim.turnip.profile.LibrarySave
import com.hoiekim.turnip.settings.TurnipSettings
import com.hoiekim.turnip.trickdetection.ClipPhotosSaveError
import com.hoiekim.turnip.trickdetection.NormalizedRect
import com.hoiekim.turnip.trickdetection.TrickWindow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.time.Instant
import java.util.UUID

/**
 * What Save Clips does with a draft's take ([ClipListDraft]): the Original tile's Keep/Discard, what each saves to the
 * gallery and names as the clips' source, and the draft written as it goes.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ClipListDraftTests {
    private lateinit var directory: File
    private val fullFrame = NormalizedRect(minX = 0f, maxX = 1f, minY = 0f, maxY = 1f)

    @Before
    fun setUp() {
        Dispatchers.setMain(StandardTestDispatcher())
        directory = File(tmp, "turnip-cliplist-drafts-${UUID.randomUUID().uuidString}")
    }

    @After
    fun tearDown() {
        directory.deleteRecursively()
        Dispatchers.resetMain()
    }

    /** Everything the gallery was asked to save, in order: `original:<file>` or `clip:<file>`. */
    private class PhotosRecorder {
        val saves = mutableListOf<String>()
        val originalDates = mutableListOf<Instant>()

        /** Every file a take's save was handed, failed saves included, with what it held then. */
        val handedTakes = mutableListOf<Pair<File, ByteArray?>>()

        fun handTake(url: File) {
            handedTakes.add(url to (if (url.exists()) url.readBytes() else null))
        }

        fun original(url: File, date: Instant) {
            saves.add("original:${url.name}")
            originalDates.add(date)
        }

        fun clip(url: File) {
            saves.add("clip:${url.name}")
        }
    }

    private suspend fun makeDraft(): Pair<DraftStore, Draft> {
        val store = DraftStore(directory = directory, readDuration = { null })
        val take = File(tmp, "take-${UUID.randomUUID().uuidString}.mov")
        take.writeText("take")
        return store to store.create(take)
    }

    private fun clip(start: Double, end: Double): ClipListItem =
        ClipListItem(window = TrickWindow(startTime = start, endTime = end), cropRect = fullFrame)

    private fun makeViewModel(
        store: DraftStore,
        draft: Draft,
        items: List<ClipListItem>,
        recorder: PhotosRecorder,
        failingClipStart: Double? = null,
        originalFails: Boolean = false,
        scratchDirectory: File? = null,
        recordSaved: RecordSavedClips = { emptyList() },
    ): ClipListViewModel = ClipListViewModel(
        items = items,
        asset = File("/dev/null").toURI(),
        assetIdentifier = draft.assetIdentifier,
        duration = 30.0,
        draft = ClipListDraft(store = store, draft = draft, analysis = null),
        assetReader = UnreadableClipAsset,
        exportClip = { spec, _, directory, _ ->
            if (spec.window.startTime == failingClipStart) {
                throw ClipSaveError.ExportFailed(reason = "boom")
            }
            directory.resolve("clip-${spec.window.startTime.toInt()}.mp4")
        },
        saveToPhotos = { url, _ ->
            recorder.clip(url)
            "photos-${url.nameWithoutExtension}"
        },
        saveOriginal = { url, date ->
            recorder.handTake(url)
            if (originalFails) throw ClipSaveError.PhotosSaveFailed(reason = "denied")
            recorder.original(url, date)
            "photos-original"
        },
        recordSaved = recordSaved,
        storePose = { _, _ -> null },
        makeDirectory = { scratchDirectory ?: File(tmp, "turnip-test-${UUID.randomUUID().uuidString}") },
        settingsProvider = { TurnipSettings() },
        announce = { },
        announceAfterScreenChange = { },
    )

    // Discard

    @Test
    fun discardSavesTheClipsAloneUnderTheDraftsOwnSource() = runTest {
        val (store, draft) = makeDraft()
        val recorder = PhotosRecorder()
        val saves = mutableListOf<LibrarySave>()
        val viewModel = makeViewModel(
            store = store,
            draft = draft,
            items = listOf(clip(2.0, 5.0)),
            recorder = recorder,
            recordSaved = {
                saves.add(it)
                emptyList()
            },
        )
        assertTrue(viewModel.isDraft)
        assertFalse("Discard is the default", viewModel.keepsOriginal)

        val saved = viewModel.save()

        assertTrue(saved)
        assertEquals(listOf("clip:clip-2.mp4"), recorder.saves)
        assertEquals(draft.assetIdentifier, saves.lastOrNull()?.sourceAssetID)
        assertEquals(draft.recordedAt, saves.lastOrNull()?.sourceRecordedAt)
        assertNull("A saved draft is done with", store.draft(draft.id))
        assertEquals(emptyList<Draft>(), store.drafts)
    }

    // Keep

    @Test
    fun keepSavesTheTakeFirstDatedWhenItWasRecordedAndNamesItTheSource() = runTest {
        val (store, draft) = makeDraft()
        val recorder = PhotosRecorder()
        val saves = mutableListOf<LibrarySave>()
        val viewModel = makeViewModel(
            store = store,
            draft = draft,
            items = listOf(clip(2.0, 5.0), clip(8.0, 10.0)),
            recorder = recorder,
            recordSaved = {
                saves.add(it)
                emptyList()
            },
        )

        viewModel.toggleKeepsOriginal()
        assertTrue(viewModel.keepsOriginal)
        assertEquals("The choice is written at once", true, store.draft(draft.id)?.keepsOriginal)
        val saved = viewModel.save()

        assertTrue(saved)
        assertEquals(listOf("original:take.mov", "clip:clip-2.mp4", "clip:clip-8.mp4"), recorder.saves)
        assertEquals(listOf(draft.recordedAt), recorder.originalDates)
        assertEquals("photos-original", viewModel.originalAssetID)
        assertEquals("photos-original", saves.lastOrNull()?.sourceAssetID)
        assertNull(store.draft(draft.id))
    }

    /** A kept take with no clip is saved on its own, and that finishes the draft. */
    @Test
    fun keepWithNoClipSavesTheTakeAlone() = runTest {
        val (store, draft) = makeDraft()
        val recorder = PhotosRecorder()
        val viewModel = makeViewModel(store = store, draft = draft, items = emptyList(), recorder = recorder)

        viewModel.toggleKeepsOriginal()
        val saved = viewModel.save()

        assertTrue(saved)
        assertEquals(listOf("original:take.mov"), recorder.saves)
        assertNull(store.draft(draft.id))
    }

    /**
     * The gallery is handed a copy of the take in the run's scratch directory, never the draft's own file in
     * Application Support, and the copy goes with the run.
     */
    @Test
    fun keepHandsPhotosACopyOfTheTakeFromTheRunsScratchDirectory() = runTest {
        val (store, draft) = makeDraft()
        val scratch = File(tmp, "turnip-test-${UUID.randomUUID().uuidString}")
        val recorder = PhotosRecorder()
        val viewModel = makeViewModel(
            store = store,
            draft = draft,
            items = listOf(clip(2.0, 5.0)),
            recorder = recorder,
            scratchDirectory = scratch,
        )

        viewModel.toggleKeepsOriginal()
        val saved = viewModel.save()

        assertTrue(saved)
        val handed = recorder.handedTakes
        assertEquals(1, handed.size)
        val take = handed.first()
        assertEquals(scratch.path, take.first.parentFile?.path)
        assertEquals("the gallery keeps the take's own name", "take.mov", take.first.name)
        assertArrayEquals("take".toByteArray(), take.second)
        assertFalse("The copy goes with the run", scratch.exists())
    }

    /** A take no longer on disk fails as `ClipPhotosSaver` reports one, without asking the gallery. */
    @Test
    fun aMissingTakeFailsWithoutAskingPhotos() = runTest {
        val (store, draft) = makeDraft()
        val take = store.videoURL(draft.id)
        assertNotNull(take)
        assertTrue(take!!.delete())
        val recorder = PhotosRecorder()
        val viewModel = makeViewModel(store = store, draft = draft, items = listOf(clip(2.0, 5.0)), recorder = recorder)

        viewModel.toggleKeepsOriginal()
        val saved = viewModel.save()

        assertFalse(saved)
        assertEquals(0, recorder.handedTakes.size)
        assertEquals(emptyList<String>(), recorder.saves)
        val message = viewModel.saveFailureMessage
        assertNotNull(message)
        val missing = ClipPhotosSaveError.MissingInputFile(take).message
        assertNotNull(missing)
        assertTrue(message, message!!.contains(missing!!))
    }

    /**
     * The take that failed to save leaves every clip unsaved, so a retry starts from it again, and the choice stays
     * open. The draft keeps its own file; only the copy the gallery was handed goes.
     */
    @Test
    fun aFailedTakeSaveSavesNothingElseAndKeepsTheDraft() = runTest {
        val (store, draft) = makeDraft()
        val recorder = PhotosRecorder()
        val viewModel = makeViewModel(
            store = store,
            draft = draft,
            items = listOf(clip(2.0, 5.0)),
            recorder = recorder,
            originalFails = true,
        )

        viewModel.toggleKeepsOriginal()
        val saved = viewModel.save()

        assertFalse(saved)
        assertEquals(emptyList<String>(), recorder.saves)
        val take = store.videoURL(draft.id)
        assertNotNull(take)
        assertArrayEquals("The draft keeps its take", "take".toByteArray(), take!!.readBytes())
        assertEquals(listOf(false), recorder.handedTakes.map { it.first.exists() })
        val message = viewModel.saveFailureMessage
        assertNotNull(message)
        assertTrue(message, message!!.startsWith(ClipListAccessibility.originalSaveFailure(reason = "")))
        assertTrue(message, message.contains("denied"))
        assertTrue(viewModel.canChangeKeepsOriginal)
        assertEquals(listOf(draft.id), store.drafts.map { it.id })
    }

    // A save cut short

    /**
     * Once a clip is in the gallery it names its source in the library, so Keep/Discard holds from then on, and the
     * draft records what landed for a retry, even one after a kill.
     */
    @Test
    fun aPartialSaveHoldsTheChoiceAndRecordsWhatLanded() = runTest {
        val (store, draft) = makeDraft()
        val recorder = PhotosRecorder()
        val first = clip(2.0, 5.0)
        val viewModel = makeViewModel(
            store = store,
            draft = draft,
            items = listOf(first, clip(8.0, 10.0)),
            recorder = recorder,
            failingClipStart = 8.0,
        )

        val saved = viewModel.save()

        assertFalse(saved)
        assertFalse(viewModel.canChangeKeepsOriginal)
        viewModel.toggleKeepsOriginal()
        assertFalse(viewModel.keepsOriginal)
        val stored = store.draft(draft.id)
        assertNotNull(stored)
        assertFalse(stored!!.isFinished)
        assertEquals(draft.assetIdentifier, stored.sourceAssetID)
        assertEquals("photos-clip-2", stored.exportAssetIDs[first.id])
        assertEquals(listOf(true, false), stored.clips?.map { it.isSaved })
    }

    /**
     * A reopened draft picks up where the save left off: the clip already in the gallery isn't written again, and the
     * library keeps the source the first save named.
     */
    @Test
    fun aReopenedDraftSavesOnlyWhatIsLeft() = runTest {
        val (store, draft) = makeDraft()
        val first = clip(2.0, 5.0)
        val firstRun = makeViewModel(
            store = store,
            draft = draft,
            items = listOf(first, clip(8.0, 10.0)),
            recorder = PhotosRecorder(),
            failingClipStart = 8.0,
        )
        firstRun.save()
        val left = store.draft(draft.id)
        assertNotNull(left)

        val recorder = PhotosRecorder()
        val saves = mutableListOf<LibrarySave>()
        val reopened = makeViewModel(
            store = store,
            draft = left!!,
            items = left.clips!!,
            recorder = recorder,
            recordSaved = {
                saves.add(it)
                emptyList()
            },
        )
        val saved = reopened.save()

        assertTrue(saved)
        assertEquals(listOf("clip:clip-8.mp4"), recorder.saves)
        assertEquals(draft.assetIdentifier, saves.lastOrNull()?.sourceAssetID)
        assertEquals(2, saves.lastOrNull()?.clips?.size)
    }

    // Writing the draft

    @Test
    fun theDraftFollowsTheClipsAsTheyChange() = runTest {
        val (store, draft) = makeDraft()
        val first = clip(2.0, 5.0)
        val viewModel = makeViewModel(
            store = store,
            draft = draft,
            items = listOf(first, clip(8.0, 10.0)),
            recorder = PhotosRecorder(),
        )
        assertEquals(listOf(2.0, 8.0), store.draft(draft.id)?.clips?.map { it.window.startTime })

        viewModel.applyEditorResult(
            ClipEditorResult(window = TrickWindow(startTime = 1.0, endTime = 4.0), cropRect = fullFrame),
            first.id,
        )
        assertEquals(listOf(1.0, 8.0), store.draft(draft.id)?.clips?.map { it.window.startTime })

        viewModel.delete(first.id)
        assertEquals(listOf(8.0), store.draft(draft.id)?.clips?.map { it.window.startTime })
    }

    /** A list over a video already in the gallery has no Original tile and nothing to keep. */
    @Test
    fun aVideoInPhotosIsNoDraft() {
        val viewModel = ClipListViewModel(
            items = listOf(clip(2.0, 5.0)),
            asset = File("/dev/null").toURI(),
            assetIdentifier = "asset-1",
            duration = 30.0,
            assetReader = UnreadableClipAsset,
            settingsProvider = { TurnipSettings() },
        )

        assertFalse(viewModel.isDraft)
        assertFalse(viewModel.canChangeKeepsOriginal)
        viewModel.toggleKeepsOriginal()
        assertFalse(viewModel.keepsOriginal)
    }

    private companion object {
        val tmp = File(System.getProperty("java.io.tmpdir"))
    }
}
