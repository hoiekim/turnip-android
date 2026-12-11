package com.hoiekim.turnip.profile

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.ImageBitmapConfig
import androidx.compose.ui.graphics.colorspace.ColorSpace
import androidx.compose.ui.graphics.colorspace.ColorSpaces
import androidx.media3.common.Player
import com.hoiekim.turnip.cliplist.ClipListItem
import com.hoiekim.turnip.cliplist.ClipListViewModel
import com.hoiekim.turnip.cliplist.ClipSaveError
import com.hoiekim.turnip.cliplist.RecordSavedClips
import com.hoiekim.turnip.cliplist.SaveOneClipToPhotos
import com.hoiekim.turnip.cliplist.StoreSourcePose
import com.hoiekim.turnip.contribution.ClipName
import com.hoiekim.turnip.contribution.ContributionPose
import com.hoiekim.turnip.contribution.LabelOrigin
import com.hoiekim.turnip.contribution.TrickVocabulary
import com.hoiekim.turnip.designsystem.AccessibilityAnnouncing
import com.hoiekim.turnip.foundation.AppDirectories
import com.hoiekim.turnip.foundation.TimeInterval
import com.hoiekim.turnip.foundation.uuidString
import com.hoiekim.turnip.home.VideoResolutionError
import com.hoiekim.turnip.photos.PhotoLibraryError
import com.hoiekim.turnip.pose.PoseFixture
import com.hoiekim.turnip.pose.PoseFrameResult
import com.hoiekim.turnip.pose.PoseTrack
import com.hoiekim.turnip.settings.TurnipSettings
import com.hoiekim.turnip.trickdetection.NormalizedRect
import com.hoiekim.turnip.trickdetection.TrickWindow
import com.hoiekim.turnip.trickmodel.ModelProposal
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.yield
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.io.File
import java.lang.reflect.Proxy
import java.net.URI
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.UUID

class ClipLibraryTests {
    private lateinit var directory: File
    private val fileURL: File get() = File(directory, "library.json")
    private val recorded = Instant.ofEpochSecond(1_790_000_000)
    private var clock = Instant.ofEpochSecond(1_800_000_000)
    private var spoken = mutableListOf<String>()

    @Before
    fun setUp() {
        Dispatchers.setMain(StandardTestDispatcher())
        directory = File(System.getProperty("java.io.tmpdir"), "turnip-library-test-${UUID.randomUUID().uuidString}")
        spoken = mutableListOf()
    }

    @After
    fun tearDown() {
        directory.deleteRecursively()
        AppDirectories.useRootForTests(null)
        Dispatchers.resetMain()
    }

    private fun makeLibrary(): ClipLibrary = ClipLibrary(
        fileURL = fileURL,
        vocabulary = { TrickVocabulary.seed },
        zone = { ZoneOffset.UTC },
        now = { clock },
        announce = { spoken.add(it) },
    )

    private fun savedClip(
        start: TimeInterval,
        export: String = "export-1",
        names: List<String> = emptyList(),
        isMe: Boolean = true,
        id: UUID = UUID.randomUUID(),
        proposal: ModelProposal? = null,
        poseID: String? = null,
    ): LibrarySave.Clip = LibrarySave.Clip(
        id = id,
        window = TrickWindow(startTime = start, endTime = start + 1.5),
        exportAssetID = export,
        names = names.map { ClipName(name = it, origin = LabelOrigin.typed) },
        isMe = isMe,
        isAutoDetected = true,
        proposal = proposal,
        poseID = poseID,
    )

    private fun save(clips: List<LibrarySave.Clip>, source: String = "source-1"): LibrarySave =
        LibrarySave(sourceAssetID = source, sourceDuration = 30.0, clips = clips)

    private fun Instant.adding(seconds: Long): Instant = plusSeconds(seconds)

    private fun readJson(): JsonObject = Json.parseToJsonElement(fileURL.readText()).jsonObject

    // region Recording a save

    @Test
    fun testASaveIsReadBackByTheNextLaunch() {
        val library = makeLibrary()
        library.record(
            save(listOf(savedClip(4.0, names = listOf("gainer")), savedClip(9.0, export = "export-2"))),
            sourceRecordedAt = recorded,
        )

        val relaunched = makeLibrary()
        assertEquals(library.clips, relaunched.clips)
        assertEquals(2, relaunched.clips.size)
        assertEquals(
            listOf(LibrarySource(assetID = "source-1", recordedAt = recorded, duration = 30.0)),
            relaunched.sources,
        )
        assertEquals(library.earned, relaunched.earned)
    }

    /**
     * A clip is dated by when its trick happened — the video's recording date plus its offset — so a session that
     * runs past midnight counts on both days.
     */
    @Test
    fun testAClipIsDatedByItsSourcePlusItsOffset() {
        val library = makeLibrary()
        library.record(save(listOf(savedClip(42.0))), sourceRecordedAt = recorded)
        assertEquals(recorded.adding(42), library.clips.firstOrNull()?.recordedAt)
        assertEquals(clock, library.clips.firstOrNull()?.savedAt)
    }

    @Test
    fun testAVideoWithoutARecordingDateDatesItsClipsBySave() {
        val library = makeLibrary()
        library.record(save(listOf(savedClip(42.0))), sourceRecordedAt = null)
        assertEquals(clock, library.clips.firstOrNull()?.recordedAt)
    }

    /**
     * A retry after a partial failure, or a clip edited and saved again, updates the record it already has: its new
     * asset and names, its first save's date kept.
     */
    @Test
    fun testSavingAClipAgainUpdatesItsRecordInPlace() {
        val library = makeLibrary()
        val id = UUID.randomUUID()
        library.record(save(listOf(savedClip(4.0, export = "first", id = id))), sourceRecordedAt = recorded)
        val firstSave = clock
        clock = clock.adding(60)
        library.record(
            save(listOf(savedClip(5.0, export = "second", names = listOf("cork"), id = id))),
            sourceRecordedAt = recorded,
        )

        assertEquals(1, library.clips.size)
        assertEquals("second", library.clips.firstOrNull()?.exportAssetID)
        assertEquals(listOf("cork"), library.clips.firstOrNull()?.names?.map { it.name })
        assertEquals(5.0, library.clips.first().startTime, 0.0)
        assertEquals(firstSave, library.clips.firstOrNull()?.savedAt)
    }

    /** A save's achievements are returned for the save's own announcement, not spoken twice. */
    @Test
    fun testASaveReturnsWhatItEarnedWithoutAnnouncingIt() {
        val library = makeLibrary()
        val earned = library.record(save(listOf(savedClip(4.0, names = listOf("gainer")))), sourceRecordedAt = recorded)
        assertEquals(
            listOf(EarnedAchievement(trick = "gainer", kind = AchievementKind.level, step = 1, earnedAt = clock)),
            earned,
        )
        assertEquals(emptyList<String>(), spoken)
    }

    // endregion

    // region Recent names

    /**
     * The names given most recently lead, by save or on the Profile's screens; a clip's later name before its earlier
     * one.
     */
    @Test
    fun testRecentNamesAreTheMostRecentlyGivenFirst() {
        val library = makeLibrary()
        val first = UUID.randomUUID()
        library.record(save(listOf(savedClip(4.0, names = listOf("gainer"), id = first))), sourceRecordedAt = recorded)
        clock = clock.adding(60)
        library.record(
            save(listOf(savedClip(4.0, names = listOf("hook"))), source = "source-2"),
            sourceRecordedAt = recorded,
        )
        assertEquals(listOf("hook", "gainer"), library.recentNames)

        clock = clock.adding(60)
        library.addName("scoot", origin = LabelOrigin.typed, id = first)
        assertEquals(listOf("scoot", "gainer", "hook"), library.recentNames)
        assertEquals("the order survives a relaunch", listOf("scoot", "gainer", "hook"), makeLibrary().recentNames)
    }

    /** Spellings of one trick take one place, under the one given last; a combo stays whole. */
    @Test
    fun testRecentNamesGiveEachTrickOnePlace() {
        val library = makeLibrary()
        library.record(save(listOf(savedClip(4.0, names = listOf("cork")))), sourceRecordedAt = recorded)
        clock = clock.adding(60)
        library.record(
            save(listOf(savedClip(4.0, names = listOf("Corkscrew", "hook - scoot"))), source = "source-2"),
            sourceRecordedAt = recorded,
        )
        assertEquals(listOf("hook - scoot", "Corkscrew"), library.recentNames)
    }

    /** A save again with the same names gives none; a name taken off every clip drops out. */
    @Test
    fun testRecentNamesKeepOnlyNamesGivenAndStillOnAClip() {
        val library = makeLibrary()
        val first = UUID.randomUUID()
        library.record(save(listOf(savedClip(4.0, names = listOf("gainer"), id = first))), sourceRecordedAt = recorded)
        clock = clock.adding(60)
        library.record(
            save(listOf(savedClip(4.0, names = listOf("hook"))), source = "source-2"),
            sourceRecordedAt = recorded,
        )
        clock = clock.adding(60)
        library.record(save(listOf(savedClip(4.0, names = listOf("gainer"), id = first))), sourceRecordedAt = recorded)
        assertEquals(listOf("hook", "gainer"), library.recentNames)

        library.removeName(ClipName(name = "gainer", origin = LabelOrigin.typed), id = first)
        assertEquals(listOf("hook"), library.recentNames)
    }

    // endregion

    // region The file

    /**
     * A file this build can't read is moved aside, never overwritten: a later build, or a fix, may still read what it
     * holds.
     */
    @Test
    fun testAnUnreadableFileIsSetAsideAndTheLibraryStartsEmpty() {
        directory.mkdirs()
        fileURL.writeBytes("not json".toByteArray())

        val library = makeLibrary()
        assertEquals(emptyList<LibraryClip>(), library.clips)
        library.record(save(listOf(savedClip(1.0))), sourceRecordedAt = recorded)

        val setAside = directory.list()!!.filter { it.startsWith("library-unreadable-") }
        assertEquals(1, setAside.size)
        val kept = File(directory, setAside[0]).readBytes()
        assertEquals("not json", kept.toString(Charsets.UTF_8))
        assertEquals(1, makeLibrary().clips.size)
    }

    /**
     * How the model proposed a clip outlives the launch, for a contribution of it later; a file written before clips
     * carried it reads as clips without one.
     */
    @Test
    fun testAClipsProposalIsReadBackAndAnOlderFileHasNone() {
        val proposal =
            ModelProposal(modelVersion = "trick-v1.3", suggestedNames = listOf("cork"), suggestionsWithheld = true)
        makeLibrary().record(save(listOf(savedClip(4.0, proposal = proposal))), sourceRecordedAt = recorded)
        assertEquals(proposal, makeLibrary().clips.firstOrNull()?.proposal)

        val json = readJson()
        val clips = json.getValue("clips").jsonArray.map { it.jsonObject }.toMutableList()
        clips[0] = JsonObject(clips[0] - "proposal")
        fileURL.writeText(JsonObject(json + ("clips" to JsonArray(clips))).toString())
        val older = makeLibrary()
        assertEquals(1, older.clips.size)
        assertNull(older.clips.firstOrNull()?.proposal)
    }

    @Test
    fun testAFileFromANewerSchemaIsSetAside() {
        directory.mkdirs()
        val newer = """{"schemaVersion": 2, "sources": [], "clips": [], "earned": [], "favorites": []}"""
        fileURL.writeText(newer)

        makeLibrary()

        val names = directory.list()!!.toList()
        assertFalse(names.contains("library.json"))
        assertEquals(1, names.count { it.startsWith("library-unreadable-") })
    }

    @Test
    fun testTheFileCarriesItsSchemaVersion() {
        makeLibrary().record(save(listOf(savedClip(1.0))), sourceRecordedAt = recorded)
        assertEquals(ClipLibrary.schemaVersion, readJson()["schemaVersion"]?.jsonPrimitive?.int)
    }

    /**
     * Outside the device backup and never evicted: `noBackupFilesDir` ([AppDirectories.applicationSupport]), not the
     * cache. (iOS keeps it in `Library/Application Support/`.)
     */
    @Test
    fun testTheLibraryLivesInApplicationSupport() {
        AppDirectories.useRootForTests(directory)
        val path = checkNotNull(ClipLibrary.defaultFileURL)
        assertEquals(File(File(AppDirectories.applicationSupport, "ClipLibrary"), "library.json"), path)
        assertTrue(path.path, path.path.contains("/ApplicationSupport/"))
    }

    // endregion

    // region Editing saved clips

    @Test
    fun testNamingASavedClipPersistsAndAnnouncesWhatItEarned() {
        val library = makeLibrary()
        library.record(save(listOf(savedClip(4.0))), sourceRecordedAt = recorded)
        val id = library.clips[0].id

        library.addName(" Gainer ", origin = LabelOrigin.typed, id = id)
        library.addName("gainer", origin = LabelOrigin.vocabulary, id = id)

        assertEquals(
            listOf(ClipName(name = "Gainer", origin = LabelOrigin.typed)),
            makeLibrary().clips.firstOrNull()?.names,
        )
        assertEquals(listOf("Earned Gainer, level 1"), spoken)
    }

    @Test
    fun testRemovingAndCorrectingNamesFollowNameClipsRules() {
        val library = makeLibrary()
        library.record(save(listOf(savedClip(4.0, names = listOf("corck", "gainer")))), sourceRecordedAt = recorded)
        val id = library.clips[0].id

        library.replaceName(ClipName(name = "corck", origin = LabelOrigin.typed), canonical = "cork", id = id)
        library.removeName(ClipName(name = "gainer", origin = LabelOrigin.typed), id = id)

        assertEquals(listOf(ClipName(name = "cork", origin = LabelOrigin.vocabulary)), library.clip(id)?.names)
    }

    /** A clip marked as someone else's counts toward nothing, but what it earned stays earned. */
    @Test
    fun testMarkingAClipSomeoneElsesKeepsWhatItEarned() {
        val library = makeLibrary()
        library.record(save(listOf(savedClip(4.0, names = listOf("gainer")))), sourceRecordedAt = recorded)
        library.setIsMe(false, id = library.clips[0].id)

        assertEquals(false, library.clips.firstOrNull()?.isMe)
        assertEquals(listOf(1), library.earned.map { it.step })
        val progress = Achievements.progress(
            counts = Achievements.counts(library.clips, TrickVocabulary.seed, zone = ZoneId.systemDefault()),
            earned = library.earned,
            vocabulary = TrickVocabulary.seed,
        )
        assertEquals(1, progress.firstOrNull()?.level)
        assertEquals(0, progress.firstOrNull()?.sessions)
    }

    @Test
    fun testDeletingAVideosLastClipRemovesTheVideoButNotWhatItEarned() {
        val library = makeLibrary()
        library.record(
            save(listOf(savedClip(1.0, names = listOf("cork")), savedClip(5.0))),
            sourceRecordedAt = recorded,
        )
        library.delete(library.clips[0].id)
        assertEquals(1, library.sources.size)
        library.delete(library.clips[0].id)

        assertEquals(emptyList<LibraryClip>(), library.clips)
        assertEquals(emptyList<LibrarySource>(), library.sources)
        assertEquals(listOf("cork"), makeLibrary().earned.map { it.trick })
    }

    /**
     * Several clips go in one call, each as one delete takes it: a video keeps its record while any clip of it stays,
     * and an ID no clip has is skipped.
     */
    @Test
    fun testDeletingSeveralClipsAtOnceKeepsWhatTheRestNeed() {
        val library = makeLibrary()
        library.record(
            save(listOf(savedClip(1.0, names = listOf("cork")), savedClip(5.0))),
            sourceRecordedAt = recorded,
        )
        library.record(save(listOf(savedClip(2.0)), source = "source-2"), sourceRecordedAt = recorded)
        val keep = library.clips[1]
        library.delete(setOf(library.clips[0].id, library.clips[2].id, UUID.randomUUID()))

        assertEquals(listOf(keep), library.clips)
        assertEquals(listOf("source-1"), library.sources.map { it.assetID })
        val reloaded = makeLibrary()
        assertEquals(listOf(keep), reloaded.clips)
        assertEquals(listOf("cork"), reloaded.earned.map { it.trick })
    }

    @Test
    fun testDeletingNoKnownClipWritesNothing() {
        val library = makeLibrary()
        library.delete(setOf(UUID.randomUUID()))
        assertFalse(fileURL.exists())
    }

    /** The clips' videos go from the gallery first when asked, all in one call, and the clips only once they have. */
    @Test
    fun testRemovingClipsDeletesTheirVideosFirstWhenAsked() = runTest {
        val library = makeLibrary()
        library.record(
            save(
                listOf(
                    savedClip(1.0, export = "export-a"),
                    savedClip(5.0, export = "export-b"),
                    savedClip(9.0, export = "export-c"),
                ),
            ),
            sourceRecordedAt = recorded,
        )
        val deleted = mutableListOf<List<String>>()
        val removal = LibraryClipRemoval(library = library, deleteVideos = { deleted.add(it) })
        val removed = library.clips.take(2)

        val didRemove = removal.remove(removed, alsoFromPhotos = true)

        assertTrue(didRemove)
        assertEquals(listOf(listOf("export-a", "export-b")), deleted)
        assertEquals(listOf("export-c"), library.clips.map { it.exportAssetID })
    }

    @Test
    fun testRemovingClipsFromTheProfileAloneLeavesPhotosAlone() = runTest {
        val library = makeLibrary()
        library.record(save(listOf(savedClip(1.0))), sourceRecordedAt = recorded)
        val deleted = mutableListOf<List<String>>()
        val removal = LibraryClipRemoval(library = library, deleteVideos = { deleted.add(it) })

        removal.remove(library.clips, alsoFromPhotos = false)

        assertEquals(emptyList<List<String>>(), deleted)
        assertEquals(emptyList<LibraryClip>(), library.clips)
    }

    /**
     * The gallery's own confirmation declined: the user changed their mind, so every clip stays and nothing is
     * reported.
     */
    @Test
    fun testADeclinedPhotosDeleteKeepsEveryClipQuietly() = runTest {
        val library = makeLibrary()
        library.record(save(listOf(savedClip(1.0), savedClip(5.0))), sourceRecordedAt = recorded)
        val removal = LibraryClipRemoval(
            library = library,
            deleteVideos = { throw PhotoLibraryError(PhotoLibraryError.Code.userCancelled) },
        )

        val didRemove = removal.remove(library.clips, alsoFromPhotos = true)

        assertFalse(didRemove)
        assertEquals(2, library.clips.size)
    }

    /** Any other failure to delete the videos is reported, and keeps every clip too. */
    @Test
    fun testAFailedPhotosDeleteThrowsAndKeepsEveryClip() = runTest {
        class Failed : Exception()
        val library = makeLibrary()
        library.record(save(listOf(savedClip(1.0), savedClip(5.0))), sourceRecordedAt = recorded)
        val removal = LibraryClipRemoval(library = library, deleteVideos = { throw Failed() })

        try {
            removal.remove(library.clips, alsoFromPhotos = true)
            fail("A failed delete throws")
        } catch (error: Failed) {
            // Reported.
        }
        assertEquals(2, library.clips.size)
    }

    /** "Needs a name" opens on the most recent video first, each video's clips in the order they happen. */
    @Test
    fun testUnnamedClipsComeNewestVideoFirstInClipOrder() {
        val library = makeLibrary()
        library.record(
            save(listOf(savedClip(8.0), savedClip(2.0), savedClip(5.0, names = listOf("hook"))), source = "old"),
            sourceRecordedAt = recorded,
        )
        library.record(save(listOf(savedClip(3.0)), source = "new"), sourceRecordedAt = recorded.adding(86_400))

        assertEquals(listOf("new", "old", "old"), library.unnamedClips.map { it.sourceAssetID })
        assertEquals(listOf(3.0, 2.0, 8.0), library.unnamedClips.map { it.startTime })
    }

    @Test
    fun testNamesUsedOnAVideoComeOnceInClipOrder() {
        val library = makeLibrary()
        library.record(
            save(
                listOf(
                    savedClip(9.0, names = listOf("cork")),
                    savedClip(1.0, names = listOf("Gainer", "cork")),
                    savedClip(5.0),
                ),
            ),
            sourceRecordedAt = recorded,
        )
        library.record(
            save(listOf(savedClip(1.0, names = listOf("hook"))), source = "other"),
            sourceRecordedAt = recorded,
        )
        val unnamed = library.unnamedClips[0]
        assertEquals(listOf("Gainer", "cork"), library.namesUsed(unnamed))
    }

    // endregion

    // region Pose

    private val poseStore: SourcePoseStore get() = SourcePoseStore.besideLibraryFile(fileURL)

    private fun storedPose(value: Float): String =
        checkNotNull(poseStore.store(ContributionPose(sampleRate = 10f, slots = listOf(List(51) { value }, null))))

    @Test
    fun testAClipKeepsItsPoseAcrossLaunches() {
        val poseID = storedPose(0.2f)
        makeLibrary().record(save(listOf(savedClip(4.0, poseID = poseID))), sourceRecordedAt = recorded)
        assertEquals(poseID, makeLibrary().clips.firstOrNull()?.poseID)
    }

    /** A library written before pose was kept has no such key. */
    @Test
    fun testAClipSavedBeforePoseWasKeptLoadsWithoutOne() {
        makeLibrary().record(save(listOf(savedClip(4.0))), sourceRecordedAt = recorded)
        val older = fileURL.readText()
        assertFalse(older.contains("poseID"))
        assertNull(makeLibrary().clips.firstOrNull()?.poseID)
    }

    @Test
    fun testDeletingTheLastClipOfAPoseDeletesThePose() {
        val poseID = storedPose(0.2f)
        val library = makeLibrary()
        library.record(save(listOf(savedClip(4.0, poseID = poseID))), sourceRecordedAt = recorded)
        library.delete(checkNotNull(library.clips.firstOrNull()?.id))
        assertNull(poseStore.pose(poseID))
    }

    @Test
    fun testDeletingOneClipKeepsAPoseAnotherClipNames() {
        val poseID = storedPose(0.2f)
        val library = makeLibrary()
        library.record(
            save(listOf(savedClip(4.0, poseID = poseID), savedClip(9.0, poseID = poseID))),
            sourceRecordedAt = recorded,
        )
        library.delete(checkNotNull(library.clips.firstOrNull()?.id))
        assertNotNull(poseStore.pose(poseID))
    }

    /**
     * Stored pose keeps only the people with a saved clip, so a person goes with their last clip even while the video
     * stays for someone else's.
     */
    @Test
    fun testDeletingOnePersonsLastClipLeavesTheOtherPersonsPose() {
        val first = storedPose(0.2f)
        val second = storedPose(0.7f)
        val library = makeLibrary()
        library.record(
            save(listOf(savedClip(4.0, poseID = first), savedClip(9.0, poseID = second))),
            sourceRecordedAt = recorded,
        )
        library.delete(checkNotNull(library.clips.firstOrNull { it.poseID == first }?.id))

        assertNull(poseStore.pose(first))
        assertNotNull(poseStore.pose(second))
        assertEquals(1, library.sources.size)
    }

    /** Two analyses of one video: each clip stays with the pose it was cut from. */
    @Test
    fun testASecondAnalysisOfAVideoLeavesTheFirstsClipsTheirPose() {
        val first = storedPose(0.2f)
        val second = storedPose(0.7f)
        val library = makeLibrary()
        val earlier = savedClip(4.0, poseID = first)
        library.record(save(listOf(earlier)), sourceRecordedAt = recorded)
        library.record(save(listOf(savedClip(9.0, poseID = second))), sourceRecordedAt = recorded)

        assertEquals(first, library.clip(earlier.id)?.poseID)
        assertEquals(setOf(first, second), library.clips.mapNotNull { it.poseID }.toSet())
    }

    /** A retry whose pose write failed this time keeps what the clip already has. */
    @Test
    fun testSavingAClipAgainWithoutAPoseKeepsTheOneItHas() {
        val poseID = storedPose(0.2f)
        val library = makeLibrary()
        val id = UUID.randomUUID()
        library.record(save(listOf(savedClip(4.0, id = id, poseID = poseID))), sourceRecordedAt = recorded)
        library.record(save(listOf(savedClip(4.0, id = id))), sourceRecordedAt = recorded)
        assertEquals(poseID, library.clip(id)?.poseID)
    }

    /** A clip whose pose never reached the library deletes like any other. */
    @Test
    fun testDeletingAClipWithNoPoseTouchesNoPose() {
        val other = storedPose(0.2f)
        val library = makeLibrary()
        library.record(save(listOf(savedClip(4.0))), sourceRecordedAt = recorded)
        library.delete(checkNotNull(library.clips.firstOrNull()?.id))
        assertNotNull(poseStore.pose(other))
    }

    // endregion

    // region Name Clips' save writes the library

    /** Stands in for the gallery: rejects one clip until told to accept it. */
    private class Photos {
        @Volatile
        var isRejecting = true
            private set

        fun accept() {
            isRejecting = false
        }
    }

    private fun nameClipsModel(
        items: List<ClipListItem>,
        saveToPhotos: SaveOneClipToPhotos = { url, _ -> "asset-${url.name}" },
        recordSaved: RecordSavedClips,
        poseFrames: List<PoseFrameResult> = emptyList(),
        people: List<PoseTrack> = emptyList(),
        storePose: StoreSourcePose = { _, _ -> null },
        asset: URI = File("/dev/null").toURI(),
        announceAfterScreenChange: AccessibilityAnnouncing = {},
    ): ClipListViewModel = ClipListViewModel(
        items = items,
        poseFrames = poseFrames,
        people = people,
        asset = asset,
        assetIdentifier = "source-1",
        duration = 30.0,
        exportClip = { spec, _, directory, _ -> File(directory, "clip-${spec.window.startTime.toInt()}.mp4") },
        saveToPhotos = saveToPhotos,
        recordSaved = recordSaved,
        storePose = storePose,
        makeDirectory = { File(System.getProperty("java.io.tmpdir"), "turnip-test-${UUID.randomUUID().uuidString}") },
        settingsProvider = { TurnipSettings() },
        announce = {},
        announceAfterScreenChange = announceAfterScreenChange,
    )

    private fun item(
        start: TimeInterval,
        names: List<String> = emptyList(),
        isMe: Boolean = true,
        personID: Int? = null,
    ): ClipListItem = ClipListItem(
        window = TrickWindow(startTime = start, endTime = start + 1),
        cropRect = NormalizedRect(minX = 0f, maxX = 1f, minY = 0f, maxY = 1f),
        personID = personID,
        names = names.map { ClipName(name = it, origin = LabelOrigin.vocabulary) },
        isMe = isMe,
        isAutoDetected = true,
    )

    /** A gallery save that rejects `clip-6.mp4` while [photos] is rejecting. */
    private fun rejectingClip6(photos: Photos): SaveOneClipToPhotos = { url, _ ->
        if (url.name == "clip-6.mp4" && photos.isRejecting) {
            throw ClipSaveError.PhotosSaveFailed(reason = "denied")
        }
        "asset-${url.name}"
    }

    @Test
    fun testSaveRecordsEachClipWithItsPhotosAssetAndNames() = runTest {
        val saves = mutableListOf<LibrarySave>()
        val model = nameClipsModel(
            listOf(item(2.0, names = listOf("gainer")), item(6.0, isMe = false)),
            recordSaved = {
                saves.add(it)
                emptyList()
            },
        )

        val saved = model.save()

        assertTrue(saved)
        assertEquals(1, saves.size)
        assertEquals("source-1", saves[0].sourceAssetID)
        assertEquals(listOf("asset-clip-2.mp4", "asset-clip-6.mp4"), saves[0].clips.map { it.exportAssetID })
        assertEquals(model.clipsToName.map { it.id }, saves[0].clips.map { it.id })
        assertEquals(
            listOf(listOf(ClipName(name = "gainer", origin = LabelOrigin.vocabulary)), emptyList()),
            saves[0].clips.map { it.names },
        )
        assertEquals(listOf(true, false), saves[0].clips.map { it.isMe })
    }

    /**
     * A clip that landed in the gallery is in the library even when another clip failed, and a name given before the
     * retry reaches the library with the retry.
     */
    @Test
    fun testAPartialFailureRecordsWhatLandedAndTheRetryCarriesNewNames() = runTest {
        val saves = mutableListOf<LibrarySave>()
        val photos = Photos()
        val model = nameClipsModel(
            listOf(item(2.0), item(6.0)),
            saveToPhotos = rejectingClip6(photos),
            recordSaved = {
                saves.add(it)
                emptyList()
            },
        )

        val first = model.save()
        assertFalse(first)
        assertEquals(listOf("asset-clip-2.mp4"), saves.lastOrNull()?.clips?.map { it.exportAssetID })

        model.addName("cork", origin = LabelOrigin.typed, id = model.clipsToName[0].id)
        photos.accept()
        model.saveFailureMessage = null
        val second = model.save()

        assertTrue(second)
        assertEquals(
            listOf("asset-clip-2.mp4", "asset-clip-6.mp4"),
            saves.lastOrNull()?.clips?.map { it.exportAssetID },
        )
        assertEquals(listOf("cork"), saves.lastOrNull()?.clips?.firstOrNull()?.names?.map { it.name })
    }

    // endregion

    // region Name Clips' save keeps the pose

    /**
     * Stands in for the store: remembers what it was asked to keep, and names a pose by how many frames it holds, the
     * way the real one has nothing to name when there are no frames.
     */
    private class PoseRecorder {
        private val lock = Any()
        private val storedFrames = mutableListOf<List<PoseFrameResult>>()
        private val storedDurations = mutableListOf<TimeInterval>()

        @Volatile
        private var isFailing = false

        val stored: List<List<PoseFrameResult>> get() = synchronized(lock) { storedFrames.toList() }
        val durations: List<TimeInterval> get() = synchronized(lock) { storedDurations.toList() }

        fun store(frames: List<PoseFrameResult>, duration: TimeInterval): String? {
            synchronized(lock) {
                storedFrames.add(frames)
                storedDurations.add(duration)
            }
            return if (frames.isEmpty() || isFailing) null else "pose-${frames.size}"
        }

        fun setFailing(failing: Boolean) {
            isFailing = failing
        }
    }

    private fun frames(count: Int): List<PoseFrameResult> = PoseFixture.frames(hipXPositions = List(count) { 0.5f })

    @Test
    fun testFollowingOnePersonKeepsEveryScoredFrameOnceForAllTheirClips() = runTest {
        val saves = mutableListOf<LibrarySave>()
        val recorder = PoseRecorder()
        val model = nameClipsModel(
            listOf(item(2.0), item(6.0)),
            recordSaved = {
                saves.add(it)
                emptyList()
            },
            poseFrames = frames(12),
            storePose = { frames, duration -> recorder.store(frames, duration) },
        )

        model.save()

        assertEquals(listOf(12), recorder.stored.map { it.size })
        assertEquals(listOf(30.0), recorder.durations)
        assertEquals(listOf("pose-12", "pose-12"), saves.lastOrNull()?.clips?.map { it.poseID })
    }

    // testThePoseIsLaidOnTheVideosOwnDuration writes and reads a real video: androidTest's ClipLibraryTests.

    @Test
    fun testFollowingEveryoneKeepsEachPersonsOwnTrackForTheirOwnClips() = runTest {
        val saves = mutableListOf<LibrarySave>()
        val recorder = PoseRecorder()
        val model = nameClipsModel(
            listOf(item(2.0, personID = 0), item(6.0, personID = 3), item(9.0, personID = 0)),
            recordSaved = {
                saves.add(it)
                emptyList()
            },
            poseFrames = frames(20),
            people = listOf(PoseTrack(id = 0, frames = frames(5)), PoseTrack(id = 3, frames = frames(7))),
            storePose = { frames, duration -> recorder.store(frames, duration) },
        )

        model.save()

        assertEquals(setOf(5, 7), recorder.stored.map { it.size }.toSet())
        assertEquals(listOf("pose-5", "pose-7", "pose-5"), saves.lastOrNull()?.clips?.map { it.poseID })
    }

    /**
     * Only the people who own a clip are stored. Following everyone, `poseFrames` is whoever the model was surest of
     * frame by frame, which can be anyone the camera saw.
     */
    @Test
    fun testFollowingEveryoneAClipAddedByHandKeepsNoPose() = runTest {
        val saves = mutableListOf<LibrarySave>()
        val recorder = PoseRecorder()
        val model = nameClipsModel(
            listOf(item(2.0, personID = 0), item(6.0)),
            recordSaved = {
                saves.add(it)
                emptyList()
            },
            poseFrames = frames(20),
            people = listOf(PoseTrack(id = 0, frames = frames(5))),
            storePose = { frames, duration -> recorder.store(frames, duration) },
        )

        model.save()

        assertFalse(recorder.stored.map { it.size }.contains(20))
        assertEquals(listOf("pose-5", null), saves.lastOrNull()?.clips?.map { it.poseID })
    }

    /** A person's clip keeps nothing rather than someone else's pose if their track is missing. */
    @Test
    fun testAClipWhoseTrackIsMissingKeepsNoPose() = runTest {
        val saves = mutableListOf<LibrarySave>()
        val recorder = PoseRecorder()
        val model = nameClipsModel(
            listOf(item(2.0, personID = 9)),
            recordSaved = {
                saves.add(it)
                emptyList()
            },
            poseFrames = frames(20),
            people = listOf(PoseTrack(id = 0, frames = frames(5))),
            storePose = { frames, duration -> recorder.store(frames, duration) },
        )

        model.save()

        assertEquals(listOf<String?>(null), saves.lastOrNull()?.clips?.map { it.poseID })
    }

    @Test
    fun testAVideoWithNoAnalysisKeepsNoPose() = runTest {
        val saves = mutableListOf<LibrarySave>()
        val recorder = PoseRecorder()
        val model = nameClipsModel(
            listOf(item(2.0)),
            recordSaved = {
                saves.add(it)
                emptyList()
            },
            storePose = { frames, duration -> recorder.store(frames, duration) },
        )

        val saved = model.save()

        assertTrue(saved)
        assertEquals(listOf<String?>(null), saves.lastOrNull()?.clips?.map { it.poseID })
    }

    /** The retry saves the clip that failed, and that clip names the pose the first run stored. */
    @Test
    fun testARetryKeepsThePoseTheFirstRunStored() = runTest {
        val saves = mutableListOf<LibrarySave>()
        val photos = Photos()
        val recorder = PoseRecorder()
        val model = nameClipsModel(
            listOf(item(2.0), item(6.0)),
            saveToPhotos = rejectingClip6(photos),
            recordSaved = {
                saves.add(it)
                emptyList()
            },
            poseFrames = frames(12),
            storePose = { frames, duration -> recorder.store(frames, duration) },
        )

        model.save()
        photos.accept()
        model.saveFailureMessage = null
        model.save()

        assertEquals(1, recorder.stored.size)
        assertEquals(listOf("pose-12", "pose-12"), saves.lastOrNull()?.clips?.map { it.poseID })
    }

    /** Nothing in the gallery means nothing to keep a pose for. */
    @Test
    fun testASaveWithNothingInPhotosKeepsNoPose() = runTest {
        val recorder = PoseRecorder()
        val model = nameClipsModel(
            listOf(item(2.0)),
            saveToPhotos = { _, _ -> throw ClipSaveError.PhotosSaveFailed(reason = "denied") },
            recordSaved = { emptyList() },
            poseFrames = frames(12),
            storePose = { frames, duration -> recorder.store(frames, duration) },
        )

        model.save()

        assertTrue(recorder.stored.isEmpty())
    }

    /** A pose that can't be written costs the clips their pose, not their save, and the next save tries again. */
    @Test
    fun testAPoseThatCantBeWrittenStillSavesTheClipsAndIsRetried() = runTest {
        val saves = mutableListOf<LibrarySave>()
        val photos = Photos()
        val recorder = PoseRecorder()
        recorder.setFailing(true)
        val model = nameClipsModel(
            listOf(item(2.0), item(6.0)),
            saveToPhotos = rejectingClip6(photos),
            recordSaved = {
                saves.add(it)
                emptyList()
            },
            poseFrames = frames(12),
            storePose = { frames, duration -> recorder.store(frames, duration) },
        )

        model.save()
        assertEquals(listOf<String?>(null), saves.lastOrNull()?.clips?.map { it.poseID })

        recorder.setFailing(false)
        photos.accept()
        model.saveFailureMessage = null
        model.save()
        assertEquals(listOf("pose-12", "pose-12"), saves.lastOrNull()?.clips?.map { it.poseID })
    }

    /**
     * The whole path on real files: a save leaves the library naming a pose that reads back as the frames the analysis
     * scored, and deleting the clip leaves nothing behind.
     */
    @Test
    fun testASavedClipsPoseReadsBackAsItsFramesAndGoesWithIt() = runTest {
        val library = makeLibrary()
        val scored = PoseFixture.frames(hipXPositions = (0 until 40).map { it / 40f }, blankFrames = setOf(3))
        val store = poseStore
        val model = nameClipsModel(
            listOf(item(2.0)),
            recordSaved = { library.record(it, sourceRecordedAt = null) },
            poseFrames = scored,
            storePose = { frames, duration -> ContributionPose.frames(frames, duration)?.let { store.store(it) } },
        )

        model.save()

        val clip = checkNotNull(library.clips.firstOrNull())
        val poseID = checkNotNull(clip.poseID)
        assertEquals(ContributionPose.frames(scored, 30.0), store.pose(poseID))

        library.delete(clip.id)
        assertNull(store.pose(poseID))
    }

    @Test
    fun testTheSavesAnnouncementSpeaksWhatTheSaveEarned() = runTest {
        val spokenAfter = mutableListOf<String>()
        val model = nameClipsModel(
            listOf(item(2.0, names = listOf("gainer"))),
            recordSaved = {
                listOf(
                    EarnedAchievement(
                        trick = "gainer",
                        kind = AchievementKind.level,
                        step = 1,
                        earnedAt = Instant.now(),
                    ),
                )
            },
            announceAfterScreenChange = { spokenAfter.add(it) },
        )

        model.save()

        assertEquals(listOf("Saved 1 clip to your gallery. Earned Gainer, level 1"), spokenAfter)
    }

    // endregion
}

/**
 * A saved clip's video on its way to playing: a cloud download shows its progress, a failure is named and can be
 * retried, and a video gone from the gallery says so rather than loading forever.
 */
class LibraryClipPlaybackTests {
    private val clip = LibraryClip(
        id = UUID.randomUUID(),
        sourceAssetID = "source",
        startTime = 0.0,
        endTime = 1.0,
        exportAssetID = "export",
        names = emptyList(),
        isMe = true,
        isAutoDetected = true,
        recordedAt = Instant.now(),
        savedAt = Instant.now(),
    )
    private val video = File("/dev/null").toURI()

    @Before
    fun setUp() {
        Dispatchers.setMain(StandardTestDispatcher())
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    /**
     * A Media3 [Player] that keeps only what these tests read: its repeat mode, its volume, and whether it was
     * released. `AVQueuePlayer` and `isMuted` on iOS are a repeat mode of [Player.REPEAT_MODE_ONE] and a volume of 0.
     */
    private class FakePlayer {
        var repeatMode = Player.REPEAT_MODE_OFF
        var volume = 1f
        var isReleased = false

        val player: Player = Proxy.newProxyInstance(
            Player::class.java.classLoader,
            arrayOf(Player::class.java),
        ) { proxy, method, args ->
            when (method.name) {
                "setRepeatMode" -> repeatMode = args!![0] as Int
                "getRepeatMode" -> return@newProxyInstance repeatMode
                "setVolume" -> volume = args!![0] as Float
                "getVolume" -> return@newProxyInstance volume
                "release" -> isReleased = true
                "hashCode" -> return@newProxyInstance System.identityHashCode(this)
                "equals" -> return@newProxyInstance args!![0] === proxy
                "toString" -> return@newProxyInstance "FakePlayer"
            }
            defaultValue(method.returnType)
        } as Player

        private fun defaultValue(type: Class<*>): Any? = when (type) {
            java.lang.Boolean.TYPE -> false
            Integer.TYPE -> 0
            java.lang.Long.TYPE -> 0L
            java.lang.Float.TYPE -> 0f
            java.lang.Double.TYPE -> 0.0
            else -> null
        }
    }

    private val players = mutableListOf<FakePlayer>()

    private fun makePlayer(@Suppress("UNUSED_PARAMETER") video: URI): Player =
        FakePlayer().also { players.add(it) }.player

    private fun playback(load: LoadLibraryClipVideo): LibraryClipPlayback =
        LibraryClipPlayback(mayAutoplayLoops = { false }, loadVideo = load, makePlayer = ::makePlayer)

    /** Yields until [condition] holds, a bounded number of times so a regression fails instead of hanging. */
    private suspend fun settle(condition: () -> Boolean) {
        repeat(1_000) {
            if (condition()) return
            yield()
        }
    }

    @Test
    fun testADownloadShowsItsProgressThenPlays() = runTest {
        val release = CompletableDeferred<Unit>()
        var isWaiting = false
        val model = playback { _, progress ->
            progress(0.4)
            isWaiting = true
            release.await()
            video
        }
        val loading = launch { model.load(clip, autoplay = false) }
        settle { model.phase == LibraryClipPlayback.Phase.Downloading(0.4) && isWaiting }
        assertEquals(LibraryClipPlayback.Phase.Downloading(0.4), model.phase)
        assertNull(model.player)

        release.complete(Unit)
        loading.join()
        assertEquals(LibraryClipPlayback.Phase.Ready, model.phase)
        assertNotNull(model.player)
    }

    @Test
    fun testAFailedDownloadIsNamedAndATryAgainStartsOver() = runTest {
        var attempts = 0
        val model = playback { _, _ ->
            attempts += 1
            if (attempts == 1) throw VideoResolutionError.ICloudDownloadFailed(underlying = null)
            video
        }

        model.load(clip, autoplay = false)
        assertEquals(
            LibraryClipPlayback.Phase.Failed("Couldn't download this video. Check your connection and try again."),
            model.phase,
        )
        assertNull(model.player)

        model.load(clip, autoplay = false)
        assertEquals(LibraryClipPlayback.Phase.Ready, model.phase)
        assertNotNull(model.player)
    }

    /** A progress report that arrives after the load failed doesn't turn the failure back into a download. */
    @Test
    fun testALateProgressReportLeavesAFailureStanding() = runTest {
        val model = playback { _, progress ->
            progress(0.5)
            throw VideoResolutionError.ICloudDownloadFailed(underlying = null)
        }
        model.load(clip, autoplay = false)
        repeat(20) { yield() }
        assertTrue("phase is ${model.phase}", model.phase is LibraryClipPlayback.Phase.Failed)
    }

    @Test
    fun testAVideoGoneFromPhotosSaysSo() = runTest {
        val model = playback { _, _ -> throw LibraryClipMediaError() }
        model.load(clip, autoplay = false)
        assertEquals(LibraryClipPlayback.Phase.NotInPhotos, model.phase)
    }

    @Test
    fun testACancelledLoadIsNotAFailure() = runTest {
        val model = playback { _, _ -> throw CancellationException() }
        model.load(clip, autoplay = false)
        assertEquals(LibraryClipPlayback.Phase.Loading, model.phase)
    }

    /** A card's clip is a silent loop. */
    @Test
    fun testACardPlaysAMutedLoop() = runTest {
        val model = playback { _, _ -> video }
        model.load(clip, autoplay = false)
        assertNotNull(model.player)
        val player = players.single()
        assertEquals(Player.REPEAT_MODE_ONE, player.repeatMode)
        assertEquals(0f, player.volume, 0f)
    }

    /**
     * The Clip view's clip plays once through with its sound, as Home's player plays a video: its scrub bar starts it
     * over, and its mute button is the user's.
     */
    @Test
    fun testTheClipViewPlaysOnceWithSound() = runTest {
        val model = LibraryClipPlayback(
            loops = false,
            mayAutoplayLoops = { false },
            loadVideo = { _, _ -> video },
            makePlayer = ::makePlayer,
        )
        model.load(clip, autoplay = false)
        assertNotNull(model.player)
        val player = players.single()
        assertEquals(Player.REPEAT_MODE_OFF, player.repeatMode)
        assertEquals(1f, player.volume, 0f)
        assertEquals(LibraryClipPlayback.Phase.Ready, model.phase)
    }

    @Test
    fun testTheDownloadIsSpokenAsAPercentage() {
        assertEquals("42 percent", ProfileAccessibility.downloadValue(0.424))
        assertEquals("100 percent", ProfileAccessibility.downloadValue(1.2))
    }
}

class LibraryClipThumbnailTests {
    /** A decoded frame, standing in for the gallery's bitmap (iOS's `UIImage()`). */
    private class FakeImageBitmap : ImageBitmap {
        override val width: Int = 1
        override val height: Int = 1
        override val colorSpace: ColorSpace = ColorSpaces.Srgb
        override val hasAlpha: Boolean = false
        override val config: ImageBitmapConfig = ImageBitmapConfig.Argb8888

        override fun readPixels(
            buffer: IntArray,
            startX: Int,
            startY: Int,
            width: Int,
            height: Int,
            bufferOffset: Int,
            stride: Int,
        ) = Unit

        override fun prepareToDraw() = Unit
    }

    @Test
    fun testAFrameShowsAndPhotosIsNotAsked() {
        val frame = FakeImageBitmap()
        var askedPhotos = false
        val still = LibraryClipThumbnail.still(loaded = frame, isInPhotos = {
            askedPhotos = true
            true
        })
        assertEquals(LibraryClipThumbnail.Still.Frame(frame), still)
        assertFalse(askedPhotos)
    }

    /** A video still in the gallery whose frame didn't come is a failed fetch, not a blank tile. */
    @Test
    fun testNoFrameForAVideoInPhotosIsUnavailable() {
        assertEquals(
            LibraryClipThumbnail.Still.Unavailable,
            LibraryClipThumbnail.still(loaded = null, isInPhotos = { true }),
        )
    }

    @Test
    fun testNoFrameBecauseTheVideoLeftPhotosShowsItGone() {
        assertEquals(
            LibraryClipThumbnail.Still.NotInPhotos,
            LibraryClipThumbnail.still(loaded = null, isInPhotos = { false }),
        )
    }
}
