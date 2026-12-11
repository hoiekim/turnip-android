package com.hoiekim.turnip.profile

import com.hoiekim.turnip.clipeditor.ClipEditorResult
import com.hoiekim.turnip.cliplist.ClipListItem
import com.hoiekim.turnip.cliplist.ClipListViewModel
import com.hoiekim.turnip.cliplist.ClipSaveError
import com.hoiekim.turnip.cliplist.RecordSavedClips
import com.hoiekim.turnip.cliplist.SaveOneClipToPhotos
import com.hoiekim.turnip.cliplist.StoreSourcePose
import com.hoiekim.turnip.contribution.TrickVocabulary
import com.hoiekim.turnip.foundation.TimeInterval
import com.hoiekim.turnip.foundation.uuidString
import com.hoiekim.turnip.personalization.KeepFixture
import com.hoiekim.turnip.pose.PoseFixture
import com.hoiekim.turnip.pose.PoseFrameResult
import com.hoiekim.turnip.pose.PoseTrack
import com.hoiekim.turnip.settings.TurnipSettings
import com.hoiekim.turnip.trickdetection.NormalizedRect
import com.hoiekim.turnip.trickdetection.TrickWindow
import com.hoiekim.turnip.trickmodel.ModelProposal
import com.hoiekim.turnip.trickmodel.WindowEmbeddings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Test
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Trashed trick-model proposals, kept as dismissed windows (`docs/PERSONALIZATION_DESIGN.md` §3): what Name Clips'
 * save hands the library, and how long the library keeps them.
 */
class DismissedWindowTests {
    private lateinit var directory: File
    private val fileURL: File get() = File(directory, "library.json")

    @Before
    fun setUp() {
        Dispatchers.setMain(StandardTestDispatcher())
        directory = File(System.getProperty("java.io.tmpdir"), "turnip-dismissed-test-${UUID.randomUUID().uuidString}")
    }

    @After
    fun tearDown() {
        directory.deleteRecursively()
        Dispatchers.resetMain()
    }

    private fun makeLibrary(): ClipLibrary =
        ClipLibrary(fileURL = fileURL, vocabulary = { TrickVocabulary.seed }, announce = {})

    private fun clip(start: TimeInterval, poseID: String?): LibrarySave.Clip = LibrarySave.Clip(
        id = UUID.randomUUID(),
        window = TrickWindow(startTime = start, endTime = start + 1.5),
        exportAssetID = "export",
        names = emptyList(),
        isMe = true,
        isAutoDetected = true,
        proposal = null,
        poseID = poseID,
    )

    private fun dismissed(start: Int, poseID: String = "pose-a", source: String = "source-1"): DismissedWindow =
        DismissedWindow(sourceAssetID = source, poseID = poseID, startFrame = start, endFrame = start + 15)

    private fun save(
        clips: List<LibrarySave.Clip>,
        dismissed: List<DismissedWindow>,
        source: String = "source-1",
    ): LibrarySave =
        LibrarySave(sourceAssetID = source, sourceDuration = 30.0, clips = clips, dismissedWindows = dismissed)

    private fun readJson(): JsonObject = Json.parseToJsonElement(fileURL.readText()).jsonObject

    // region The library

    @Test
    fun testATrashedProposalIsKeptWithItsPoseAcrossLaunches() {
        makeLibrary().record(
            save(listOf(clip(2.0, poseID = "pose-a")), dismissed = listOf(dismissed(60))),
            sourceRecordedAt = null,
        )
        assertEquals(listOf(dismissed(60)), makeLibrary().dismissedWindows)
    }

    /** The record holds the source, the pose and two frame indices, and nothing else. */
    @Test
    fun testTheRecordHoldsNothingButItsSourcePoseAndFrames() {
        makeLibrary().record(
            save(listOf(clip(2.0, poseID = "pose-a")), dismissed = listOf(dismissed(60))),
            sourceRecordedAt = null,
        )
        val records = readJson().getValue("dismissedWindows").jsonArray.map { it.jsonObject }
        assertEquals(1, records.size)
        assertEquals(setOf("sourceAssetID", "poseID", "startFrame", "endFrame"), records[0].keys)
    }

    /**
     * Only on a pose the library keeps: one whose clips weren't saved, or whose pose couldn't be written, keeps
     * nothing.
     */
    @Test
    fun testATrashedProposalOnAPoseTheLibraryDoesntKeepIsDropped() {
        val library = makeLibrary()
        library.record(
            save(
                listOf(clip(2.0, poseID = "pose-a"), clip(5.0, poseID = null)),
                dismissed = listOf(dismissed(60, poseID = "pose-b")),
            ),
            sourceRecordedAt = null,
        )
        assertEquals(emptyList<DismissedWindow>(), library.dismissedWindows)
    }

    /** A retry after a partial failure hands the same trashed proposals over again. */
    @Test
    fun testTheSameTrashedProposalIsKeptOnce() {
        val library = makeLibrary()
        library.record(
            save(listOf(clip(2.0, poseID = "pose-a")), dismissed = listOf(dismissed(60))),
            sourceRecordedAt = null,
        )
        library.record(
            save(listOf(clip(2.0, poseID = "pose-a")), dismissed = listOf(dismissed(60), dismissed(90))),
            sourceRecordedAt = null,
        )
        assertEquals(listOf(dismissed(60), dismissed(90)), library.dismissedWindows)
    }

    /** Deleted with their pose, when its last clip leaves the library, and not before. */
    @Test
    fun testTrashedProposalsGoWithTheirPose() {
        val library = makeLibrary()
        val first = clip(2.0, poseID = "pose-a")
        val second = clip(8.0, poseID = "pose-a")
        val other = clip(4.0, poseID = "pose-b")
        library.record(
            save(listOf(first, second, other), dismissed = listOf(dismissed(60), dismissed(30, poseID = "pose-b"))),
            sourceRecordedAt = null,
        )

        library.delete(first.id)
        assertEquals(2, library.dismissedWindows.size)
        library.delete(second.id)
        assertEquals(listOf(dismissed(30, poseID = "pose-b")), library.dismissedWindows)
        assertEquals(listOf(dismissed(30, poseID = "pose-b")), makeLibrary().dismissedWindows)
    }

    @Test
    fun testRemovingThemForgetsEveryTrashedProposal() {
        val library = makeLibrary()
        library.record(
            save(listOf(clip(2.0, poseID = "pose-a")), dismissed = listOf(dismissed(60))),
            sourceRecordedAt = null,
        )
        library.removeDismissedWindows()
        assertEquals(emptyList<DismissedWindow>(), library.dismissedWindows)
        assertEquals(emptyList<DismissedWindow>(), makeLibrary().dismissedWindows)
        assertEquals(1, makeLibrary().clips.size)
    }

    /** A library written before it kept trashed proposals has no such key, and reads whole. */
    @Test
    fun testALibraryFromBeforeTrashedProposalsWereKeptStillLoads() {
        makeLibrary().record(
            save(listOf(clip(2.0, poseID = "pose-a")), dismissed = listOf(dismissed(60))),
            sourceRecordedAt = null,
        )
        fileURL.writeText(JsonObject(readJson() - "dismissedWindows").toString())

        val older = makeLibrary()
        assertEquals(1, older.clips.size)
        assertEquals(emptyList<DismissedWindow>(), older.dismissedWindows)
        val siblings = directory.list()!!.toList()
        assertFalse(siblings.any { it.startsWith("library-unreadable") })
    }

    // endregion

    // region Name Clips' save

    private fun proposal(start: TimeInterval, personID: Int? = null): ClipListItem = ClipListItem(
        window = TrickWindow(startTime = start, endTime = start + 1.5),
        cropRect = NormalizedRect(minX = 0f, maxX = 1f, minY = 0f, maxY = 1f),
        personID = personID,
        isAutoDetected = true,
        proposal = ModelProposal(modelVersion = "v1", suggestedNames = emptyList(), suggestionsWithheld = false),
        proposedFrames = (start * 10).toInt() until (start * 10).toInt() + 15,
    )

    private fun handAdded(start: TimeInterval): ClipListItem = ClipListItem(
        window = TrickWindow(startTime = start, endTime = start + 1.5),
        cropRect = NormalizedRect(minX = 0f, maxX = 1f, minY = 0f, maxY = 1f),
    )

    private fun frames(count: Int): List<PoseFrameResult> = PoseFixture.frames(hipXPositions = List(count) { 0.5f })

    private fun nameClipsModel(
        items: List<ClipListItem>,
        recordSaved: RecordSavedClips,
        people: List<PoseTrack> = emptyList(),
        windowEmbeddings: List<WindowEmbeddings> = emptyList(),
        learnsFromClips: Boolean = true,
        storePose: StoreSourcePose = { frames, _ -> if (frames.isEmpty()) null else "pose-${frames.size}" },
        saveToPhotos: SaveOneClipToPhotos = { url, _ -> "asset-${url.name}" },
    ): ClipListViewModel = ClipListViewModel(
        items = items,
        poseFrames = frames(20),
        people = people,
        windowEmbeddings = windowEmbeddings,
        asset = File("/dev/null").toURI(),
        assetIdentifier = "source-1",
        duration = 30.0,
        exportClip = { spec, _, directory, _ -> File(directory, "clip-${spec.window.startTime.toInt()}.mp4") },
        saveToPhotos = saveToPhotos,
        recordSaved = recordSaved,
        storePose = storePose,
        makeDirectory = { File(System.getProperty("java.io.tmpdir"), "turnip-test-${UUID.randomUUID().uuidString}") },
        settingsProvider = { TurnipSettings(learnsFromClips = learnsFromClips) },
        announce = {},
        announceAfterScreenChange = {},
    )

    /**
     * A proposal trashed on Name Clips reaches the library as the frames the model proposed, on the pose the save
     * stored, however the tile was trimmed before it went.
     */
    @Test
    fun testATrashedProposalIsSavedAsTheFramesTheModelProposed() = runTest {
        val saves = mutableListOf<LibrarySave>()
        val model = nameClipsModel(
            listOf(proposal(2.0), proposal(6.0)),
            recordSaved = {
                saves.add(it)
                emptyList()
            },
        )
        val trashed = model.clipsToName[1]
        model.applyEditorResult(
            ClipEditorResult(
                window = TrickWindow(startTime = 6.2, endTime = 7.0),
                cropRect = trashed.cropRect,
                followCrop = null,
            ),
            id = trashed.id,
        )
        model.delete(trashed.id)

        model.save()

        assertEquals(
            listOf(DismissedWindow(sourceAssetID = "source-1", poseID = "pose-20", startFrame = 60, endFrame = 75)),
            saves.lastOrNull()?.dismissedWindows,
        )
    }

    /** Clips added with "+", and clips the heuristic proposed, are no proposal of the model's. */
    @Test
    fun testATrashedClipTheModelDidntProposeLeavesNothing() = runTest {
        val saves = mutableListOf<LibrarySave>()
        val model = nameClipsModel(
            listOf(proposal(2.0), handAdded(6.0)),
            recordSaved = {
                saves.add(it)
                emptyList()
            },
        )
        model.delete(model.clipsToName[1].id)

        model.save()

        assertEquals(emptyList<DismissedWindow>(), saves.lastOrNull()?.dismissedWindows)
    }

    @Test
    fun testWithLearnFromMyClipsOffNothingTrashedIsKept() = runTest {
        val saves = mutableListOf<LibrarySave>()
        val model = nameClipsModel(
            listOf(proposal(2.0), proposal(6.0)),
            recordSaved = {
                saves.add(it)
                emptyList()
            },
            learnsFromClips = false,
        )
        model.delete(model.clipsToName[1].id)

        model.save()

        assertEquals(emptyList<DismissedWindow>(), saves.lastOrNull()?.dismissedWindows)
    }

    /**
     * Following everyone, a trashed proposal goes with its own person's pose, and only when that person has a saved
     * clip for the library to keep their pose by.
     */
    @Test
    fun testFollowingEveryoneATrashedProposalGoesWithItsOwnPersonsPose() = runTest {
        val saves = mutableListOf<LibrarySave>()
        val model = nameClipsModel(
            listOf(proposal(2.0, personID = 0), proposal(4.0, personID = 0), proposal(6.0, personID = 3)),
            recordSaved = {
                saves.add(it)
                emptyList()
            },
            people = listOf(PoseTrack(id = 0, frames = frames(5)), PoseTrack(id = 3, frames = frames(7))),
        )
        model.delete(model.clipsToName[1].id)
        model.delete(model.clipsToName[1].id)

        model.save()

        assertEquals(listOf("pose-5"), saves.lastOrNull()?.dismissedWindows?.map { it.poseID })
        assertEquals(listOf(40), saves.lastOrNull()?.dismissedWindows?.map { it.startFrame })
    }

    /**
     * Backing out of Name Clips saves nothing, so a trashed proposal goes nowhere; and a save with no clip in the
     * gallery writes no source, so it keeps none either.
     */
    @Test
    fun testASaveWithNothingInPhotosKeepsNoTrashedProposal() = runTest {
        val saves = mutableListOf<LibrarySave>()
        val model = nameClipsModel(
            listOf(proposal(2.0), proposal(6.0)),
            recordSaved = {
                saves.add(it)
                emptyList()
            },
            saveToPhotos = { _, _ -> throw ClipSaveError.PhotosSaveFailed(reason = "denied") },
        )
        model.delete(model.clipsToName[1].id)

        model.save()

        assertEquals(0, saves.size)
    }

    /** A clip already in the gallery stays a saved clip, whatever the list does with it afterward. */
    @Test
    fun testAProposalTrashedAfterItWasSavedIsNoDismissal() = runTest {
        val saves = mutableListOf<LibrarySave>()
        val isRejecting = AtomicBoolean(true)
        val model = nameClipsModel(
            listOf(proposal(2.0), proposal(6.0)),
            recordSaved = {
                saves.add(it)
                emptyList()
            },
            saveToPhotos = { url, _ ->
                if (url.name == "clip-6.mp4" && isRejecting.get()) {
                    throw ClipSaveError.PhotosSaveFailed(reason = "denied")
                }
                "asset-${url.name}"
            },
        )
        model.save()
        model.delete(model.clipsToName[0].id)
        isRejecting.set(false)
        model.saveFailureMessage = null

        model.save()

        assertEquals(emptyList<DismissedWindow>(), saves.lastOrNull()?.dismissedWindows)
    }

    /** The save hands the personal layer each stored pose's run, by the pose's ID. */
    @Test
    fun testASaveCarriesEachStoredPosesRun() = runTest {
        val saves = mutableListOf<LibrarySave>()
        val athlete = KeepFixture.run(scores = listOf(0.4f), axes = listOf(0), personID = 0)
        val bystander = KeepFixture.run(scores = listOf(0.6f), axes = listOf(1), personID = 3)
        val model = nameClipsModel(
            listOf(proposal(2.0, personID = 0)),
            recordSaved = {
                saves.add(it)
                emptyList()
            },
            people = listOf(PoseTrack(id = 0, frames = frames(5)), PoseTrack(id = 3, frames = frames(7))),
            windowEmbeddings = listOf(athlete, bystander),
        )

        model.save()

        assertEquals(mapOf("pose-5" to athlete), saves.lastOrNull()?.runs)
    }

    // endregion
}
