package com.hoiekim.turnip.processing

import com.hoiekim.turnip.foundation.AppDirectories
import com.hoiekim.turnip.foundation.CGSize
import com.hoiekim.turnip.livepose.PoseFrameStore
import com.hoiekim.turnip.media.SelectedVideo
import com.hoiekim.turnip.pose.DetectedPerson
import com.hoiekim.turnip.pose.MultiPoseFrame
import com.hoiekim.turnip.pose.PoseFixture
import com.hoiekim.turnip.pose.PoseFrameResult
import com.hoiekim.turnip.pose.PoseKeypoint
import com.hoiekim.turnip.pose.fixture
import com.hoiekim.turnip.pose.single
import com.hoiekim.turnip.trickdetection.PersonTracker
import com.hoiekim.turnip.trickdetection.StreamingMotionSignal
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.util.UUID

/**
 * The streaming detection path — `run()` over a disk-backed store, [MergedPoseFrames], the tracker over a lazy
 * sequence — must produce the same clips as the batch path over the same frames: only the frame flow differs, the
 * signal, windows, and crop code are shared. Each test compares the two routes directly, so a streamer that drops,
 * delays, or reorders a frame shows up as a different clip list.
 */
class StreamingDetectionTests {
    private val renderSize = CGSize(48.0, 64.0)
    private lateinit var root: File

    /** Pose frame stores are scratch files in the app's temporary directory: a fresh one per test. */
    @Before
    fun setUp() {
        root = File(System.getProperty("java.io.tmpdir"), "turnip-streaming-detection-${UUID.randomUUID()}")
        AppDirectories.useRootForTests(root)
    }

    @After
    fun tearDown() {
        AppDirectories.useRootForTests(null)
        root.deleteRecursively()
    }

    /**
     * A long take — two slides with a quiet stretch between them, one frame blanked mid-slide — through `run()` versus
     * the batch `detectClips` over the same frames. The blanked frame exercises the single-frame-dropout bridge on
     * both routes: a streamer that bridges wrongly splits the slide's burst and yields different clips.
     */
    @Test
    fun testLongStreamingRunMatchesBatchDetection() = runTest {
        // The file: 302 frames at 10 fps, 64x48 (FakeAssetLoader describes what the iOS test writes).
        val assetLoader = FakeAssetLoader(frameCount = 302, fps = 10)

        val first =
            PoseFixture.slide(quietFrames = 100, start = 0.2f, perFrame = 0.1f, movingFrames = 6, tailFrames = 90)
        val second =
            PoseFixture.slide(quietFrames = 0, start = 0.8f, perFrame = -0.1f, movingFrames = 6, tailFrames = 100)
        val fixtures = (first + second)
            .mapIndexed { index, y -> PoseFixture.body(index = index, hip = 0.5f to y) }
            .toMutableList()
        // Blanked mid-slide: every joint below the confidence threshold, so the two samples around it are unknown and
        // only the bridge keeps the burst whole.
        fixtures[102] = PoseFixture.body(index = 102, hip = 0.5f to 0.5f, dropped = PoseKeypoint.names.toSet())
        assertEquals(302, fixtures.size)

        val sampler = ScriptedSampler(renderSize = renderSize, results = fixtures)
        val pipeline = testPipeline(sampler, scriptedInference(fixtures), assetLoader)
        val video = SelectedVideo(assetIdentifier = "test", asset = FakeAssetLoader.videoAsset(), duration = 30.2)

        val viaRun = pipeline.run(video) {}
        val duration = assetLoader.loadDuration(video.asset).seconds
        val viaDetect = pipeline.detectClips(fixtures, renderedPixelSize = renderSize, duration = duration)

        assertFalse("the fixture should yield at least one clip to compare", viaRun.clips.isEmpty())
        assertEquals(viaRun.clips, viaDetect)
        assertEquals(
            "every scored frame travels with the clips, in order",
            fixtures.map { it.timestamp }, viaRun.detection.poseFrames.map { it.timestamp },
        )
    }

    /**
     * The merged stream against the batch merge over the same live and backfilled frames: same frames kept, same
     * frames dropped — including a backfilled frame landing within half an interval of a live sample, which both
     * routes drop.
     */
    @Test
    fun testMergedPoseFramesMatchesBatchMerge() {
        val fixtures = verticalSlideFixtures()
        val missing = (16..20).toSet() + (30..34).toSet()
        val live = fixtures.indices.filter { it !in missing }.map { MultiPoseFrame.single(fixtures[it]) }
        val backfilled = missing.sorted().map { MultiPoseFrame.single(fixtures[it]) }.toMutableList()
        // 0.04 s from the live sample at 1.5 s — inside half the 0.1 s interval.
        backfilled += MultiPoseFrame.single(
            PoseFrameResult(frameIndex = 154, timestamp = 1.54, keypoints = fixtures[15].keypoints),
        )
        backfilled.sortBy { it.timestamp }

        val liveStore = PoseFrameStore(frames = live)
        val backfilledStore = PoseFrameStore(frames = backfilled)
        val streamed = MergedPoseFrames(live = liveStore, backfilled = backfilledStore, interval = 0.1, duration = 3.5)
            .toList()
        val batched = PoseBackfill.merged(live = live, backfilled = backfilled, interval = 0.1)

        assertEquals(batched.map { it.frameIndex }, streamed.map { it.frameIndex })
        assertEquals(batched.map { it.timestamp }, streamed.map { it.timestamp })

        // Frames at or past the end of the file are dropped on either side.
        val short = MergedPoseFrames(live = liveStore, backfilled = backfilledStore, interval = 0.1, duration = 2.0)
            .toList()
        assertEquals(batched.map { it.timestamp }.filter { it < 2.0 }, short.map { it.timestamp })
    }

    /**
     * The tracker over the store's lazy sequence — the shape `run()` hands it — tracks the same people as over the
     * list: the walk must not depend on the frames being held.
     */
    @Test
    fun testTrackerWalksTheStoresLazySequence() {
        val size = CGSize(1000.0, 1000.0)
        val frames = (0 until 10).map { index ->
            MultiPoseFrame(
                frameIndex = index * 3, timestamp = index * PoseFixture.frameInterval,
                people = listOf(
                    DetectedPerson.fixture(PoseFixture.body(index = index, hip = 0.2f to 0.5f).keypoints),
                    DetectedPerson.fixture(PoseFixture.body(index = index, hip = 0.7f to 0.5f).keypoints),
                ),
            )
        }
        val store = PoseFrameStore(frames = frames)

        val fromStore = PersonTracker().tracks(store.frames(), renderedPixelSize = size)
        val fromArray = PersonTracker().tracks(frames.asSequence(), renderedPixelSize = size)

        assertEquals(fromArray.size, fromStore.size)
        assertEquals(
            fromArray.map { track -> track.frames.map { it.timestamp } },
            fromStore.map { track -> track.frames.map { it.timestamp } },
        )
    }

    /** No frames, and a single frame, give no samples: there is no pair to measure. */
    @Test
    fun testStreamerHandlesEmptyAndSingleFrameTakes() {
        val size = CGSize(1000.0, 1000.0)
        val empty = StreamingMotionSignal(renderedPixelSize = size)
        assertTrue(empty.finish().isEmpty())
        val single = StreamingMotionSignal(renderedPixelSize = size)
        single.consume(PoseFixture.body(index = 0, hip = 0.5f to 0.5f))
        assertTrue(single.finish().isEmpty())
    }
}
