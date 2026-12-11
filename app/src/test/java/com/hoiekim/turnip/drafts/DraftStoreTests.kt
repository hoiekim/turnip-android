package com.hoiekim.turnip.drafts

import com.hoiekim.turnip.cliplist.ClipListItem
import com.hoiekim.turnip.contribution.ClipName
import com.hoiekim.turnip.contribution.LabelOrigin
import com.hoiekim.turnip.foundation.TurnipJson
import com.hoiekim.turnip.foundation.uuidString
import com.hoiekim.turnip.home.DraftTimeLeft
import com.hoiekim.turnip.pose.PoseFrameResult
import com.hoiekim.turnip.pose.PoseKeypoint
import com.hoiekim.turnip.pose.PoseTrack
import com.hoiekim.turnip.trickdetection.NormalizedRect
import com.hoiekim.turnip.trickdetection.TrickWindow
import com.hoiekim.turnip.trickmodel.TrickModelDescriptor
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
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.io.File
import java.time.Instant
import java.util.UUID

/** The clock a store under test reads, moved by hand. */
private class TestClock {
    var now: Instant = Instant.ofEpochSecond(1_800_000_000)
}

@OptIn(ExperimentalCoroutinesApi::class)
class DraftStoreTests {
    private lateinit var directory: File
    private val clock = TestClock()

    @Before
    fun setUp() {
        Dispatchers.setMain(StandardTestDispatcher())
        directory = File(System.getProperty("java.io.tmpdir"), "turnip-drafts-test-${UUID.randomUUID().uuidString}")
    }

    @After
    fun tearDown() {
        directory.deleteRecursively()
        Dispatchers.resetMain()
    }

    /** A store over the test's directory; a take's duration reads as unreadable, as a non-movie's does. */
    private fun makeStore(): DraftStore =
        DraftStore(directory = directory, now = { clock.now }, readDuration = { null })

    /** A stand-in take: not a movie, so its duration reads as zero and the draft is recorded "now". */
    private fun makeTake(): File {
        val file = File(System.getProperty("java.io.tmpdir"), "take-${UUID.randomUUID().uuidString}.mov")
        file.writeText("take")
        return file
    }

    private fun folderExists(draft: Draft): Boolean = directory.resolve(draft.id.uuidString).exists()

    // Making a draft

    @Test
    fun aDraftTakesTheTakeOutOfWhereTheCameraWroteIt() = runTest {
        val store = makeStore()
        val take = makeTake()

        val draft = store.create(take)

        assertFalse(take.exists())
        val videoURL = store.videoURL(draft.id)
        assertNotNull(videoURL)
        assertArrayEquals("take".toByteArray(), videoURL!!.readBytes())
        assertEquals(listOf(draft), store.drafts)
        assertEquals(clock.now, draft.recordedAt)
        assertFalse("Discard is the Original tile's default", draft.keepsOriginal)
        assertNull(draft.clips)
    }

    /** With no storage to keep it in, the take stays where it was, for the camera to put in the gallery. */
    @Test
    fun withNoStorageTheTakeStaysWhereItWas() = runTest {
        val store = DraftStore(directory = null, now = { clock.now }, readDuration = { null })
        val take = makeTake()

        try {
            store.create(take)
            fail("Expected no draft")
        } catch (error: DraftStoreError) {
            assertEquals(DraftStoreError.NoStorage, error)
        }
        assertTrue(take.exists())
        take.delete()
    }

    // A day

    @Test
    fun aDraftIsKeptForADayAfterItWasRecorded() = runTest {
        val store = makeStore()
        val draft = store.create(makeTake())

        clock.now = draft.recordedAt.addingTimeInterval(Draft.lifetime - 1)
        store.purgeExpired()
        assertEquals(listOf(draft), store.drafts)
        assertTrue(folderExists(draft))

        clock.now = draft.recordedAt.addingTimeInterval(Draft.lifetime)
        store.purgeExpired()
        assertEquals(emptyList<Draft>(), store.drafts)
        assertFalse(folderExists(draft))
    }

    /** A draft on screen as its day ends isn't pulled out from under the screen: it goes as the screen closes. */
    @Test
    fun aDraftOpenOnScreenOutlivesItsDayUntilItsScreenCloses() = runTest {
        val store = makeStore()
        val draft = store.create(makeTake())
        store.open(draft.id)

        clock.now = draft.recordedAt.addingTimeInterval(Draft.lifetime + 60)
        store.purgeExpired()
        assertTrue(folderExists(draft))
        assertNotNull(store.draft(draft.id))

        store.close(draft.id)
        assertFalse(folderExists(draft))
        assertNull(store.draft(draft.id))
    }

    @Test
    fun aStillFreshDraftOutlivesItsScreen() = runTest {
        val store = makeStore()
        val draft = store.create(makeTake())
        store.open(draft.id)

        store.close(draft.id)

        assertTrue(folderExists(draft))
        assertEquals(listOf(draft), store.drafts)
    }

    // Finishing

    @Test
    fun aFinishedDraftGoesAtOnceWhenNoScreenIsOnIt() = runTest {
        val store = makeStore()
        val draft = store.create(makeTake())

        store.finish(draft.id)

        assertEquals(emptyList<Draft>(), store.drafts)
        assertFalse(folderExists(draft))
    }

    @Test
    fun aFinishedDraftLeavesTheRowAtOnceAndItsFilesAsItsScreenCloses() = runTest {
        val store = makeStore()
        val draft = store.create(makeTake())
        store.open(draft.id)

        store.finish(draft.id)
        assertEquals(emptyList<Draft>(), store.drafts)
        assertTrue("The screen still plays the take", folderExists(draft))

        store.close(draft.id)
        assertFalse(folderExists(draft))
    }

    // A kill

    /**
     * What a kill leaves on disk is what the next launch finds: the clips as they were left, the Original tile's
     * choice and what Save Clips already put in the gallery.
     */
    @Test
    fun theNextLaunchFindsTheDraftAsItWasLeft() = runTest {
        val store = makeStore()
        val draft = store.create(makeTake())
        val clip = ClipListItem(
            window = TrickWindow(startTime = 1.0, endTime = 3.0),
            cropRect = NormalizedRect(minX = 0.1f, maxX = 0.9f, minY = 0f, maxY = 1f),
            isSaved = true,
            names = listOf(ClipName(name = "cork", origin = LabelOrigin.typed)),
            isAutoDetected = true,
        )
        store.update(draft.id) {
            it.copy(
                clips = listOf(clip),
                keepsOriginal = true,
                originalAssetID = "photos-original",
                sourceAssetID = "photos-original",
                exportAssetIDs = mapOf(clip.id to "photos-clip"),
            )
        }

        val relaunched = makeStore()

        val reread = relaunched.draft(draft.id)
        assertNotNull(reread)
        assertEquals(store.draft(draft.id), reread)
        assertEquals(listOf(clip), reread!!.clips)
        assertEquals("photos-clip", reread.exportAssetIDs[clip.id])
        assertEquals(listOf(draft.id), relaunched.drafts.map { it.id })
    }

    /**
     * A finished draft the app was killed on before its screen closed, one past its day, and a folder with no take
     * left in it all go as the app next starts.
     */
    @Test
    fun theNextLaunchDeletesWhatWasDoneWith() = runTest {
        val store = makeStore()
        val expired = store.create(makeTake())
        clock.now = clock.now.addingTimeInterval(60.0)
        val finished = store.create(makeTake())
        store.open(finished.id)
        store.finish(finished.id)
        val takeless = store.create(makeTake())
        assertTrue(store.videoURL(takeless.id)!!.delete())
        val kept = store.create(makeTake())
        clock.now = expired.recordedAt.addingTimeInterval(Draft.lifetime)

        val relaunched = makeStore()

        assertFalse(folderExists(expired))
        assertFalse(folderExists(finished))
        assertFalse(folderExists(takeless))
        assertTrue(folderExists(kept))
        assertEquals(listOf(kept.id), relaunched.drafts.map { it.id })
    }

    @Test
    fun theRowListsTheMostRecentlyRecordedFirst() = runTest {
        val store = makeStore()
        val older = store.create(makeTake())
        clock.now = clock.now.addingTimeInterval(120.0)
        val newer = store.create(makeTake())

        assertEquals(listOf(newer.id, older.id), store.drafts.map { it.id })
    }

    // What a draft keeps

    /** Keypoints are kept as three numbers each under the model's own names, and read back to the same pose. */
    @Test
    fun anAnalysisReadsBackToTheSamePose() {
        val keypoints = PoseKeypoint.names.mapIndexed { index, name ->
            PoseKeypoint(name = name, y = index.toFloat() / 20, x = 0.5f, confidence = 0.75f)
        }
        val frame = PoseFrameResult(frameIndex = 12, timestamp = 0.4, keypoints = keypoints)
        val analysis = DraftAnalysis(
            poseFrames = listOf(frame),
            people = listOf(PoseTrack(id = 3, frames = listOf(frame))),
            windowEmbeddings = emptyList(),
        )

        val data = TurnipJson.encodeToString(DraftAnalysis.serializer(), analysis)
        val reread = TurnipJson.decodeFromString(DraftAnalysis.serializer(), data)

        assertEquals("Default names aren't written", false, data.contains("\"n\""))
        val rereadFrame = reread.poseFrames.firstOrNull()
        assertNotNull(rereadFrame)
        assertEquals(12, rereadFrame!!.frameIndex)
        assertEquals(0.4, rereadFrame.timestamp, 0.0)
        assertEquals(PoseKeypoint.names, rereadFrame.keypoints.map { it.name })
        assertEquals(keypoints.map { it.y }, rereadFrame.keypoints.map { it.y })
        assertEquals(keypoints.map { it.x }, rereadFrame.keypoints.map { it.x })
        assertEquals(keypoints.map { it.confidence }, rereadFrame.keypoints.map { it.confidence })
        assertEquals(listOf(3), reread.people.map { it.id })
        assertEquals(12, reread.people.firstOrNull()?.frames?.firstOrNull()?.frameIndex)
    }

    @Test
    fun aPoseWithOtherNamesKeepsThem() {
        val frame = PoseFrameResult(
            frameIndex = 0,
            timestamp = 0.0,
            keypoints = listOf(PoseKeypoint(name = "hip", y = 0.2f, x = 0.3f, confidence = 0.9f)),
        )

        val reread = TurnipJson.decodeFromString(
            PoseFrameResult.serializer(),
            TurnipJson.encodeToString(PoseFrameResult.serializer(), frame),
        )

        assertEquals(listOf("hip"), reread.keypoints.map { it.name })
        assertEquals(0.3f, reread.keypoints.firstOrNull()?.x)
    }

    @Test
    fun aModelDescriptorKeepsItsComboSeparator() {
        val descriptor =
            TrickModelDescriptor(classes = listOf("background", "cork"), windowFrames = 32, windowStride = 4)
                .copy(comboSeparator = '&')

        val reread = TurnipJson.decodeFromString(
            TrickModelDescriptor.serializer(),
            TurnipJson.encodeToString(TrickModelDescriptor.serializer(), descriptor),
        )

        assertEquals('&', reread.comboSeparator)
        assertEquals(listOf("background", "cork"), reread.classes)
        assertEquals(32, reread.windowFrames)
        assertEquals(4, reread.windowStride)
    }

    // The Drafts row

    @Test
    fun aTileSaysHowLongItsDraftHasLeft() {
        assertEquals("24h left", DraftTimeLeft.string(Draft.lifetime))
        assertEquals("23h left", DraftTimeLeft.string(Draft.lifetime - 60))
        assertEquals("1h left", DraftTimeLeft.string(3_600.0))
        assertEquals("Rounded up to the minute", "1h left", DraftTimeLeft.string(3_599.0))
        assertEquals("59m left", DraftTimeLeft.string(3_540.0))
        assertEquals("1m left", DraftTimeLeft.string(30.0))
        assertEquals(
            "Draft, 42 seconds, deleted in 5 hours",
            DraftTimeLeft.accessibilityLabel(spokenDuration = "42 seconds", interval = 5 * 3_600.0),
        )
        assertEquals(
            "Draft, 1 minute, deleted in 1 minute",
            DraftTimeLeft.accessibilityLabel(spokenDuration = "1 minute", interval = 60.0),
        )
    }
}
