package com.hoiekim.turnip.processing

import com.hoiekim.turnip.designsystem.AccessibilityAnnouncing
import com.hoiekim.turnip.foundation.AppDirectories
import com.hoiekim.turnip.foundation.CGSize
import com.hoiekim.turnip.foundation.CMTime
import com.hoiekim.turnip.foundation.CMTimeRange
import com.hoiekim.turnip.foundation.TimeInterval
import com.hoiekim.turnip.media.AVURLAsset
import com.hoiekim.turnip.media.SelectedVideo
import com.hoiekim.turnip.pose.DetectedPerson
import com.hoiekim.turnip.pose.MultiPoseFrame
import com.hoiekim.turnip.pose.PixelBuffer
import com.hoiekim.turnip.pose.PixelFormat
import com.hoiekim.turnip.pose.PoseFixture
import com.hoiekim.turnip.pose.PoseFrameResult
import com.hoiekim.turnip.pose.SampledFrame
import com.hoiekim.turnip.pose.fixture
import com.hoiekim.turnip.pose.single
import com.hoiekim.turnip.settings.PersonMode
import com.hoiekim.turnip.trickdetection.CropRectCalculator
import com.hoiekim.turnip.trickdetection.NormalizedRect
import com.hoiekim.turnip.trickdetection.TrickWindow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.io.File
import java.util.UUID

class ProcessingProgressTests {
    @Test
    fun testFractionDividesProcessedByTotal() {
        assertEquals(0.25, ProcessingProgress(frame = 300, totalFrames = 1200).fraction)
    }

    @Test
    fun testFractionClampsOvershoot() {
        assertEquals(1.0, ProcessingProgress(frame = 1300, totalFrames = 1200).fraction)
    }

    @Test
    fun testFractionIsNilWhenTheTotalIsUnknown() {
        assertNull(ProcessingProgress(frame = 300, totalFrames = null).fraction)
        assertNull(ProcessingProgress(frame = 300, totalFrames = 0).fraction)
    }

    @Test
    fun testLabelCountsAgainstTheTotal() {
        assertEquals("Analyzing frame 400 of 1200", ProcessingProgress(frame = 400, totalFrames = 1200).label)
    }

    /**
     * Four-digit counts must render bare. Formatting the counts for the device locale would group them, and every
     * other case here is under 1000 and so cannot tell the two apart.
     */
    @Test
    fun testLabelDoesNotGroupThousands() {
        val label = ProcessingProgress(frame = 1200, totalFrames = 9600).label

        assertEquals("Analyzing frame 1200 of 9600", label)
        assertFalse("a locale separator reached a count: $label", label.contains(","))
        assertFalse("a locale separator reached a count: $label", label.contains("."))
    }

    @Test
    fun testLabelDropsTheTotalWhenItIsUnknown() {
        assertEquals("Analyzing frame 400…", ProcessingProgress(frame = 400, totalFrames = null).label)
    }

    /**
     * The denominator is an estimate from an average frame rate, so variable-frame-rate capture can overrun it;
     * "frame 412 of 400" must never render.
     */
    @Test
    fun testLabelDropsTheTotalOnceTheCountOverrunsIt() {
        assertEquals("Analyzing frame 412…", ProcessingProgress(frame = 412, totalFrames = 400).label)
        assertEquals("Analyzing frame 400 of 400", ProcessingProgress(frame = 400, totalFrames = 400).label)
    }
}

class SampledFrameCountTests {
    /**
     * The sampler keeps frame 0 and then every 3rd, so a 10-frame track yields frames 0/3/6/9 — four, not three.
     * Integer division would under-count the denominator and the counter would run past it.
     */
    @Test
    fun testCountRoundsUpTheWayTheSamplerDoes() {
        assertEquals(3, ProcessingPipeline.sampledFrameCount(trackFrameCount = 9, stride = 3))
        assertEquals(4, ProcessingPipeline.sampledFrameCount(trackFrameCount = 10, stride = 3))
        assertEquals(4, ProcessingPipeline.sampledFrameCount(trackFrameCount = 11, stride = 3))
        assertEquals(4, ProcessingPipeline.sampledFrameCount(trackFrameCount = 12, stride = 3))
    }

    @Test
    fun testCountIsAtLeastOne() {
        assertEquals(1, ProcessingPipeline.sampledFrameCount(trackFrameCount = 0, stride = 3))
        assertEquals(1, ProcessingPipeline.sampledFrameCount(trackFrameCount = 1, stride = 3))
    }

    @Test
    fun testCountUsesTheGivenStride() {
        // At 60 fps the stride is 6: a 61-frame track yields frames 0/6/…/60 — 11, not 21.
        assertEquals(11, ProcessingPipeline.sampledFrameCount(trackFrameCount = 61, stride = 6))
    }
}

class ProgressReportClockTests {
    @Test
    fun testFirstReportIsAlwaysAllowed() = runTest {
        assertEquals(listOf(true), decisions(listOf(100.0)))
    }

    @Test
    fun testReportsWithinTheIntervalAreDropped() = runTest {
        assertEquals(listOf(true, false, false), decisions(listOf(100.0, 100.05, 100.09)))
    }

    /**
     * A dropped report must not restart the interval, or a steady stream of frames arriving faster than the interval
     * would suppress every report after the first.
     *
     * The allowed times clear the interval by a comfortable margin rather than landing on it: `100.1 - 100` is
     * `0.0999…` in binary floating point, so a fixture sitting exactly on the boundary tests the representation
     * rather than the rule. Measuring from the last *call* instead would drop index 2 as well, which is what makes
     * this sequence discriminate.
     */
    @Test
    fun testTheIntervalIsMeasuredFromTheLastReportNotTheLastCall() = runTest {
        assertEquals(
            listOf(true, false, true, false, true),
            decisions(listOf(100.0, 100.05, 100.12, 100.15, 100.25)),
        )
    }

    /** Each decision is collected and asserted as a sequence: the interesting property is which calls in a run are
     * allowed. */
    private suspend fun decisions(times: List<TimeInterval>): List<Boolean> {
        val clock = ProgressReportClock(minimumInterval = 0.1)
        return times.map { clock.shouldReport(it) }
    }
}

class ProcessingPipelineClipTests {
    private val size = CGSize(1080.0, 1920.0)

    /** 20 frames at 0.1 s intervals with confident hips, so the crop calculator resolves. */
    private val frames: List<PoseFrameResult>
        get() = PoseFixture.frames(
            hipXPositions = PoseFixture.slide(
                quietFrames = 2, start = 0.2f, perFrame = 0.05f, movingFrames = 16, tailFrames = 2,
            ),
        )

    @Test
    fun testBuildClipsAssignsFramesByTimestampAndComputesCropRects() {
        val pipeline = ProcessingPipeline()
        val windows = listOf(
            TrickWindow(startTime = 0.15, endTime = 0.85),
            TrickWindow(startTime = 1.15, endTime = 1.65),
        )
        val frames = frames

        val clips = pipeline.buildClips(windows = windows, frames = frames, renderedPixelSize = size)

        assertEquals(2, clips.size)
        assertEquals(windows, clips.map { it.window })
        // The clip's crop rect is exactly the calculator's answer for the frames inside the window (indices 2...8
        // and 12...16 at 0.1 s spacing) — this pins the wiring, not the calculator's math, which its own tests own.
        val calculator = CropRectCalculator()
        val first = calculator.cropRect(frames.subList(2, 9), renderedPixelSize = size)
        val second = calculator.cropRect(frames.subList(12, 17), renderedPixelSize = size)
        assertNotNull(first)
        assertNotNull(second)
        assertEquals(first, clips[0].cropRect)
        assertEquals(second, clips[1].cropRect)
    }

    @Test
    fun testBuildClipsFallsBackToFullFrameWhenNoKeypointsAreUsable() {
        // Every keypoint sits below the confidence threshold, so the calculator returns null.
        val frames = (0 until 10).map { PoseFixture.frame(index = it, hip = null) }

        val clips = ProcessingPipeline().buildClips(
            windows = listOf(TrickWindow(startTime = 0.0, endTime = 1.0)),
            frames = frames,
            renderedPixelSize = size,
        )

        // The trick was still detected from the motion signal — it stays visible for triage with a full-frame crop
        // instead of being dropped.
        assertEquals(1, clips.size)
        assertEquals(NormalizedRect(minX = 0f, maxX = 1f, minY = 0f, maxY = 1f), clips[0].cropRect)
    }

    @Test
    fun testBuildClipsWithNoWindowsReturnsNoClips() {
        val clips = ProcessingPipeline().buildClips(windows = emptyList(), frames = frames, renderedPixelSize = size)
        assertTrue(clips.isEmpty())
    }

    @Test
    fun testBuildClipsClampsWindowsToTheAssetDuration() {
        // The detector's trailing buffer runs the last window past the file: triage must see the clamped window, not
        // the raw one, or the card labels a longer clip than the export produces.
        val clips = ProcessingPipeline().buildClips(
            windows = listOf(TrickWindow(startTime = 4.0, endTime = 9.0)),
            frames = frames, renderedPixelSize = size, duration = 6.0,
        )
        assertEquals(1, clips.size)
        assertEquals(TrickWindow(startTime = 4.0, endTime = 6.0), clips[0].window)
    }

    @Test
    fun testBuildClipsDropsWindowsWithNothingInsideTheAsset() {
        val clips = ProcessingPipeline().buildClips(
            windows = listOf(TrickWindow(startTime = 7.0, endTime = 9.0)),
            frames = frames, renderedPixelSize = size, duration = 6.0,
        )
        assertTrue(clips.isEmpty())
    }

    @Test
    fun testBuildClipsWithoutADurationLeavesWindowsUnclamped() {
        // The camera's live path has no file yet, so no duration exists to clamp to — that call site keeps the raw
        // windows.
        val window = TrickWindow(startTime = 4.0, endTime = 9.0)
        val clips = ProcessingPipeline().buildClips(windows = listOf(window), frames = frames, renderedPixelSize = size)
        assertEquals(listOf(window), clips.map { it.window })
    }
}

/**
 * A scripted [FrameSampling] for the pipeline tests: hands over canned pose results with a fixed `renderSize` instead
 * of decoding frames, ignoring the asset. The crop-space test needs frames whose display-orientation size differs
 * from the video track's encoded size, which a fixture file alone cannot produce (it is written unrotated on
 * purpose, so its track carries the landscape size). Shared with [StreamingDetectionTests], which drives `run()` the
 * same way.
 */
internal class ScriptedSampler(val renderSize: CGSize, val results: List<PoseFrameResult>) : FrameSampling {
    /** Every `times` list a targeted call asked for, in call order. */
    val requests = RequestedTimes()

    override suspend fun sampleFrames(asset: AVURLAsset, handler: suspend (SampledFrame) -> Unit) {
        emit(results.indices.toList(), handler)
    }

    /** The first scripted frame at or after each wanted time, each frame at most once — the contract
     * `VideoFrameSampler` keeps against a real file. */
    override suspend fun sampleFrames(
        asset: AVURLAsset,
        times: List<TimeInterval>,
        handler: suspend (SampledFrame) -> Unit,
    ) {
        requests.record(times)
        val picked = mutableListOf<Int>()
        for (time in times) {
            val index = results.indexOfFirst { it.timestamp >= time - 1e-9 }
            if (index < 0 || index in picked) continue
            picked += index
        }
        emit(picked, handler)
    }

    /** Hands over `results[index]` for each index, with the index as `frameIndex` so a scripted inference can look
     * its keypoints up. */
    private suspend fun emit(indices: List<Int>, handler: suspend (SampledFrame) -> Unit) {
        for (index in indices) {
            handler(
                SampledFrame(
                    frameIndex = index,
                    timestamp = results[index].timestamp,
                    pixelBuffer = PixelBuffer.create(
                        renderSize.width.toInt(), renderSize.height.toInt(), PixelFormat.bgra32,
                    ),
                    renderSize = renderSize,
                ),
            )
        }
    }
}

/** What a [ScriptedSampler]'s targeted calls asked for. Locked: the calls come off the test's thread. */
internal class RequestedTimes {
    private val calls = mutableListOf<List<TimeInterval>>()

    @Synchronized
    fun record(times: List<TimeInterval>) {
        calls += times
    }

    val all: List<List<TimeInterval>>
        @Synchronized get() = calls.toList()
}

/**
 * What a run reads off a `TestVideoWriter` file besides its frames: a [frameCount]-frame video track at [fps], as
 * long as the frames run (the writer ends the file one frame past the last frame's time). The iOS tests write the
 * file; a JVM test can't encode or read one, and the scripted sampler never decodes it, so these describe it instead.
 * [fingerprint] is what the file reads as to the pose archive.
 */
internal class FakeAssetLoader(
    frameCount: Int,
    fps: Int,
    private val fingerprint: VideoPoseArchive.Fingerprint? = null,
) : VideoAssetLoading {
    private val duration = CMTime(frameCount.toLong(), fps)
    private val track = VideoAssetTrack(
        nominalFrameRate = fps.toFloat(),
        timeRange = CMTimeRange(CMTime.zero, duration),
    )

    override suspend fun loadVideoTrack(asset: AVURLAsset): VideoAssetTrack = track

    override suspend fun loadDuration(asset: AVURLAsset): CMTime = duration

    override suspend fun fingerprint(asset: AVURLAsset): VideoPoseArchive.Fingerprint? = fingerprint

    companion object {
        /** A `TestVideoWriter` file's asset: a fresh temporary path, never written. */
        fun videoAsset(): AVURLAsset =
            AVURLAsset(File(System.getProperty("java.io.tmpdir"), "TestVideoWriter-${UUID.randomUUID()}.mov"))
    }
}

/** `XCTUnwrap`: the value, or a failure naming what was missing. */
internal fun <T : Any> T?.unwrapped(message: String = "the value was null"): T = this ?: throw AssertionError(message)

/** The scripted inference every run test uses: each frame answers with the fixture body at its index. */
internal fun scriptedInference(fixtures: List<PoseFrameResult>): ProcessingPipeline.InferenceFactory = {
    { frame -> listOf(DetectedPerson.fixture(fixtures[frame.frameIndex].keypoints)) }
}

/**
 * A pipeline for the run tests. No trick model is staged in the iOS test bundle, so the app's shared loader answers
 * nil there and the run takes the heuristic; here the run is told so directly instead of reaching the app's loader.
 */
internal fun testPipeline(
    sampler: FrameSampling,
    makeInference: ProcessingPipeline.InferenceFactory,
    assetLoader: VideoAssetLoading,
    sampleRate: Int = 10,
    poseArchive: VideoPoseArchive? = null,
): ProcessingPipeline = ProcessingPipeline(
    sampler = sampler,
    sampleRate = sampleRate,
    makeInference = makeInference,
    loadTrickModel = { null },
    poseArchive = poseArchive,
    assetLoader = assetLoader,
)

/** The single-peak fixture the run tests share: 15 quiet frames, a 6-frame vertical slide, 14 quiet. */
internal fun verticalSlideFixtures(): List<PoseFrameResult> =
    PoseFixture.slide(quietFrames = 15, start = 0.2f, perFrame = 0.1f, movingFrames = 6, tailFrames = 14)
        .mapIndexed { index, y -> PoseFixture.body(index = index, hip = 0.5f to y) }

/** `run()` must compute crop rects against the sampled frames' display-orientation `renderSize`, not the track's
 * encoded `naturalSize`. */
class ProcessingPipelineRunTests {
    private val directories = mutableListOf<File>()

    /** The run's pose frame stores are scratch files in the app's temporary directory: a fresh one per test. */
    @Before
    fun setUp() {
        val root = File(System.getProperty("java.io.tmpdir"), "turnip-processing-run-${UUID.randomUUID()}")
        directories += root
        AppDirectories.useRootForTests(root)
    }

    @After
    fun tearDown() {
        AppDirectories.useRootForTests(null)
        directories.forEach { it.deleteRecursively() }
    }

    /**
     * The track is landscape-encoded (64x48) while the scripted sampler reports the portrait renderSize (48x64) the
     * frames were actually decoded at — the portrait-recording shape where measuring against `naturalSize` would
     * transpose the aspect-ratio snap.
     */
    @Test
    fun testRunComputesCropRectsAgainstTheFramesRenderSize() = runTest {
        // The file: 35 frames at 30 fps, 64x48.
        val assetLoader = FakeAssetLoader(frameCount = 35, fps = 30)

        // Vertical slide: 15 quiet frames, 6 moving, 14 quiet — the detector's single-peak fixture rotated 90°, so
        // the window's athlete box is narrow in x and the aspect snap has room to discriminate the two sizes instead
        // of clamping to the full frame in both.
        val fixtures = verticalSlideFixtures()
        val sampler = ScriptedSampler(renderSize = CGSize(48.0, 64.0), results = fixtures)

        val pipeline = testPipeline(sampler, scriptedInference(fixtures), assetLoader)
        val video = SelectedVideo(assetIdentifier = "test", asset = FakeAssetLoader.videoAsset(), duration = 3.5)
        val result = pipeline.run(video) {}

        assertEquals("expected the single-peak fixture to yield one window", 1, result.clips.size)
        // Every scored frame travels with the clips, for the editor's own crop fits.
        assertEquals(fixtures.size, result.detection.poseFrames.size)
        val window = result.clips[0].window
        val inWindow = fixtures.filter { it.timestamp >= window.startTime && it.timestamp <= window.endTime }
        val calculator = CropRectCalculator()
        val expected = calculator.cropRect(inWindow, renderedPixelSize = CGSize(48.0, 64.0))
        // The wrong answer: the same frames snapped against the track's encoded size. Asserting the two differ
        // proves the fixture discriminates — without it the test would pass against an encoded-size implementation
        // too.
        val buggy = calculator.cropRect(inWindow, renderedPixelSize = CGSize(64.0, 48.0))
        assertNotNull(expected)
        assertNotEquals("fixture does not discriminate the size mixup", buggy, expected)
        assertEquals(expected, result.clips[0].cropRect)
    }

    /**
     * The camera's live path hands already-scored frames to `detectClips` instead of running the sampler. Both
     * routes must produce the same clips for the same frames, or a take analyzed live would get a different triage
     * list from the same take analyzed from the file.
     */
    @Test
    fun testDetectClipsMatchesWhatRunProducesForTheSameFrames() = runTest {
        val assetLoader = FakeAssetLoader(frameCount = 35, fps = 30)

        val fixtures = verticalSlideFixtures()
        val renderSize = CGSize(48.0, 64.0)
        val sampler = ScriptedSampler(renderSize = renderSize, results = fixtures)
        val pipeline = testPipeline(sampler, scriptedInference(fixtures), assetLoader)
        val video = SelectedVideo(assetIdentifier = "test", asset = FakeAssetLoader.videoAsset(), duration = 3.5)

        val viaRun = pipeline.run(video) {}
        // run() clamps to the asset duration, so the direct route must be given the same duration: the invariant is
        // run == detectClips(duration:), not run == bare detectClips.
        val duration = assetLoader.loadDuration(video.asset).seconds
        val viaDetect = pipeline.detectClips(fixtures, renderedPixelSize = renderSize, duration = duration)

        assertFalse("the fixture should yield at least one clip to compare", viaRun.clips.isEmpty())
        assertEquals(viaRun.clips, viaDetect)
    }

    /**
     * A take scored live in part: the live frames miss the trick itself and the tail, the way a shed run of samples
     * and a drain cut short would leave them. Only those stretches are sampled, at the live spacing, and the merged
     * take detects what a whole-file run does.
     */
    @Test
    fun testABackfillSamplesOnlyTheGapsAndMatchesAWholeFileRun() = runTest {
        val assetLoader = FakeAssetLoader(frameCount = 35, fps = 10)

        val fixtures = verticalSlideFixtures()
        val renderSize = CGSize(48.0, 64.0)
        val missing = (16..20).toSet() + (30..34).toSet()
        val partial = PartialPoseFrames(
            frames = fixtures.indices.filter { it !in missing }.map { MultiPoseFrame.single(fixtures[it]) },
            interval = 0.1, renderedPixelSize = renderSize,
        )
        val makeInference = scriptedInference(fixtures)
        val sampler = ScriptedSampler(renderSize = renderSize, results = fixtures)
        val pipeline = testPipeline(sampler, makeInference, assetLoader)
        val asset = FakeAssetLoader.videoAsset()
        val progress = ProgressLog()

        val viaBackfill = pipeline.run(
            SelectedVideo(assetIdentifier = "take", asset = asset, duration = 3.5, partialPose = partial),
        ) { progress.append(it) }
        val viaWholeFile = testPipeline(sampler, makeInference, assetLoader)
            .run(SelectedVideo(assetIdentifier = "take", asset = asset, duration = 3.5)) {}

        val requested = sampler.requests.all.firstOrNull().unwrapped()
        assertEquals(1, sampler.requests.all.size)
        val expected = listOf(1.6, 1.7, 1.8, 1.9, 2.0, 3.0, 3.1, 3.2, 3.3, 3.4)
        assertEquals("only the missing slots are sampled: $requested", expected.size, requested.size)
        for ((time, want) in requested.zip(expected)) {
            assertEquals(want, time, 1e-9)
        }
        assertEquals(
            "live and backfilled frames merge into the one grid",
            fixtures.map { it.timestamp }, viaBackfill.detection.poseFrames.map { it.timestamp },
        )
        assertFalse("the fixture should yield a clip to compare", viaWholeFile.clips.isEmpty())
        assertEquals(viaWholeFile.clips, viaBackfill.clips)
        val first = progress.reports.firstOrNull().unwrapped()
        assertEquals("the live frames count as already processed", partial.store.count + 1, first.frame)
        assertEquals(fixtures.size, first.totalFrames)
    }

    /** Live frames that already cover the take leave nothing to sample: the run detects from them alone and never
     * loads the model. */
    @Test
    fun testABackfillWithNothingMissingNeverLoadsTheModel() = runTest {
        val assetLoader = FakeAssetLoader(frameCount = 35, fps = 10)

        val fixtures = verticalSlideFixtures()
        val renderSize = CGSize(48.0, 64.0)
        val sampler = ScriptedSampler(renderSize = renderSize, results = fixtures)
        val pipeline = testPipeline(sampler, { throw TestError() }, assetLoader)

        val asset = FakeAssetLoader.videoAsset()
        val result = pipeline.run(
            SelectedVideo(
                assetIdentifier = "take", asset = asset, duration = 3.5,
                partialPose = PartialPoseFrames(
                    frames = fixtures.map { MultiPoseFrame.single(it) }, interval = 0.1,
                    renderedPixelSize = renderSize,
                ),
            ),
        ) {}

        assertTrue(sampler.requests.all.isEmpty())
        // The frames round-tripped through the store: compare values, not identity.
        assertEquals(fixtures.map { it.frameIndex }, result.detection.poseFrames.map { it.frameIndex })
        assertEquals(fixtures.map { it.timestamp }, result.detection.poseFrames.map { it.timestamp })
        assertEquals(
            fixtures.map { frame -> frame.keypoints.map { listOf(it.y, it.x, it.confidence) } },
            result.detection.poseFrames.map { frame -> frame.keypoints.map { listOf(it.y, it.x, it.confidence) } },
        )
        // The backfill run clamps to the asset duration, so the direct route must be given the same duration for the
        // equality to hold.
        val duration = assetLoader.loadDuration(asset).seconds
        assertEquals(pipeline.detectClips(fixtures, renderedPixelSize = renderSize, duration = duration), result.clips)
    }

    // The pose archive

    /**
     * The fixture every archive test runs over: a slide the detector finds one window in, a 3.5 s, 10 fps file, and
     * an inference that answers from the fixture.
     */
    private class ArchiveFixture(
        val fixtures: List<PoseFrameResult>,
        val sampler: ScriptedSampler,
        val video: SelectedVideo,
        val archive: VideoPoseArchive,
        val directory: File,
        val fingerprint: VideoPoseArchive.Fingerprint,
        val assetLoader: FakeAssetLoader,
    ) {
        /** What the archive holds for the fixture's video, read as a run reads it. */
        val kept: PartialPoseFrames? get() = archive.pose(video.assetIdentifier, fingerprint)

        val inference: ProcessingPipeline.InferenceFactory get() = scriptedInference(fixtures)
    }

    /**
     * The iOS fixture fingerprints the file it writes; here the file is described ([FakeAssetLoader]), so it reads
     * as one fixed fingerprint of its length.
     */
    private suspend fun archiveFixture(): ArchiveFixture {
        val assetLoader = FakeAssetLoader(
            frameCount = 35, fps = 10,
            fingerprint = VideoPoseArchive.Fingerprint(
                duration = 3.5, frameHashes = listOf(0x0F0FuL, 0xFF00uL, 0x00FFuL),
            ),
        )
        val fixtures = verticalSlideFixtures()
        val directory = File(System.getProperty("java.io.tmpdir"), "turnip-pose-archive-run-${UUID.randomUUID()}")
        directories += directory
        val asset = FakeAssetLoader.videoAsset()
        val fingerprint = assetLoader.fingerprint(asset).unwrapped("the fixture's file couldn't be fingerprinted")
        return ArchiveFixture(
            fixtures = fixtures,
            sampler = ScriptedSampler(renderSize = CGSize(48.0, 64.0), results = fixtures),
            video = SelectedVideo(assetIdentifier = "analyzed", asset = asset, duration = 3.5),
            archive = VideoPoseArchive(directory = directory),
            directory = directory,
            fingerprint = fingerprint,
            assetLoader = assetLoader,
        )
    }

    private fun ArchiveFixture.pipeline(
        makeInference: ProcessingPipeline.InferenceFactory,
        sampleRate: Int = 10,
    ): ProcessingPipeline = testPipeline(sampler, makeInference, assetLoader, sampleRate, archive)

    /**
     * A run keeps what it scored, and analyzing the same video again reads it back instead of running the pose
     * model: the second run's inference only throws, it samples nothing, and its clips are the first run's.
     */
    @Test
    fun testAnalyzingAgainReusesTheKeptPose() = runTest {
        val fixture = archiveFixture()
        val first = fixture.pipeline(fixture.inference).run(fixture.video) {}
        val second = fixture.pipeline({ throw TestError() }).run(fixture.video) {}

        assertFalse("the fixture should yield a clip to compare", first.clips.isEmpty())
        assertEquals(first.clips, second.clips)
        assertEquals(first.detection.poseFrames.map { it.timestamp }, second.detection.poseFrames.map { it.timestamp })
        assertTrue("the second run sampled: ${fixture.sampler.requests.all}", fixture.sampler.requests.all.isEmpty())
    }

    /**
     * A run cut short keeps the frames it did score, and the next run scores only the rest of the video, at the kept
     * frames' spacing, and keeps the whole take in their place.
     */
    @Test
    fun testARunCutShortKeepsWhatItScoredAndTheNextScoresTheRest() = runTest {
        val fixture = archiveFixture()
        val fixtures = fixture.fixtures
        val failing: ProcessingPipeline.InferenceFactory = {
            { frame ->
                if (frame.frameIndex >= 20) throw TestError()
                listOf(DetectedPerson.fixture(fixtures[frame.frameIndex].keypoints))
            }
        }
        val error = runCatching { fixture.pipeline(failing).run(fixture.video) {} }.exceptionOrNull()
        assertNotNull("the run should have failed at the 21st frame", error)
        assertTrue("$error", error is TestError)
        assertEquals(20, fixture.kept?.store?.count)

        val resumed = fixture.pipeline(fixture.inference).run(fixture.video) {}
        val requested = fixture.sampler.requests.all.firstOrNull().unwrapped()
        assertEquals("only the stretch the cut-short run missed is sampled: $requested", 15, requested.size)
        assertEquals(2.0, requested.firstOrNull() ?: 0.0, 1e-9)
        assertEquals(fixtures.map { it.timestamp }, resumed.detection.poseFrames.map { it.timestamp })
        assertEquals("the merged take wasn't kept", fixtures.size, fixture.kept?.store?.count)
    }

    /**
     * A video kept at a coarser spacing than the granularity it is analyzed at now has the stretches between its
     * kept frames scored, and the finer take is kept in its place.
     */
    @Test
    fun testAFinerGranularityFillsInBetweenTheKeptFrames() = runTest {
        val fixture = archiveFixture()
        val everyOther = (fixture.fixtures.indices step 2).map { MultiPoseFrame.single(fixture.fixtures[it]) }
        val coarse = PartialPoseFrames(frames = everyOther, interval = 0.2, renderedPixelSize = CGSize(48.0, 64.0))
        fixture.archive.keep(coarse, fixture.video.assetIdentifier, fingerprint = fixture.fingerprint)

        val result = fixture.pipeline(fixture.inference, sampleRate = 10).run(fixture.video) {}

        val requested = fixture.sampler.requests.all.firstOrNull().unwrapped()
        assertEquals("the odd frames are the ones missing at 10 a second: $requested", 17, requested.size)
        assertEquals(fixture.fixtures.map { it.timestamp }, result.detection.poseFrames.map { it.timestamp })
        assertEquals(0.1, fixture.kept?.interval)
        assertEquals(fixture.fixtures.size, fixture.kept?.store?.count)
    }

    /** A granularity finer than the file's own frames has nothing to add between them: a video kept frame by frame
     * is read back, not asked for the same frames again. */
    @Test
    fun testAGranularityFinerThanTheFileAsksForNothing() = runTest {
        val fixture = archiveFixture()
        val whole = PartialPoseFrames(
            frames = fixture.fixtures.map { MultiPoseFrame.single(it) }, interval = 0.1,
            renderedPixelSize = CGSize(48.0, 64.0),
        )
        fixture.archive.keep(whole, fixture.video.assetIdentifier, fingerprint = fixture.fingerprint)

        fixture.pipeline({ throw TestError() }, sampleRate = 30).run(fixture.video) {}

        assertTrue("the file's own frames were asked for again", fixture.sampler.requests.all.isEmpty())
    }

    /**
     * A take the camera covered in part carries its live frames on the video for the whole session; once the archive
     * holds the whole take, a run reads that instead and scores nothing.
     */
    @Test
    fun testTheKeptPoseWinsOverTheCamerasFramesOnTheVideo() = runTest {
        val fixture = archiveFixture()
        val renderSize = CGSize(48.0, 64.0)
        val whole = PartialPoseFrames(
            frames = fixture.fixtures.map { MultiPoseFrame.single(it) }, interval = 0.1, renderedPixelSize = renderSize,
        )
        fixture.archive.keep(whole, fixture.video.assetIdentifier, fingerprint = fixture.fingerprint)
        val video = fixture.video.copy(
            partialPose = PartialPoseFrames(
                frames = fixture.fixtures.take(10).map { MultiPoseFrame.single(it) }, interval = 0.1,
                renderedPixelSize = renderSize,
            ),
        )

        val result = fixture.pipeline({ throw TestError() }).run(video) {}

        assertTrue("the camera's gaps were scored again", fixture.sampler.requests.all.isEmpty())
        assertEquals(fixture.fixtures.size, result.detection.poseFrames.size)
    }

    /** A run that resumes from the archive and is cut short in turn keeps what it added, so the one after it starts
     * further on. */
    @Test
    fun testAResumedRunCutShortKeepsWhatItAdded() = runTest {
        val fixture = archiveFixture()
        val fixtures = fixture.fixtures
        val firstSecond = PartialPoseFrames(
            frames = fixtures.take(10).map { MultiPoseFrame.single(it) }, interval = 0.1,
            renderedPixelSize = CGSize(48.0, 64.0),
        )
        fixture.archive.keep(firstSecond, fixture.video.assetIdentifier, fingerprint = fixture.fingerprint)
        val failing: ProcessingPipeline.InferenceFactory = {
            { frame ->
                if (frame.frameIndex >= 25) throw TestError()
                listOf(DetectedPerson.fixture(fixtures[frame.frameIndex].keypoints))
            }
        }

        val error = runCatching { fixture.pipeline(failing).run(fixture.video) {} }.exceptionOrNull()
        assertNotNull("the run should have failed at the 26th frame", error)
        assertTrue("$error", error is TestError)
        assertEquals("what the resumed run added before it failed wasn't kept", 25, fixture.kept?.store?.count)
    }
}

/** Collects a run's progress reports, which arrive off the test's thread. */
private class ProgressLog {
    private val collected = mutableListOf<ProcessingProgress>()

    @Synchronized
    fun append(progress: ProcessingProgress) {
        collected += progress
    }

    val reports: List<ProcessingProgress>
        @Synchronized get() = collected.toList()
}

/**
 * The view model's main thread is an unconfined test dispatcher: like `Dispatchers.Main.immediate` called from the
 * main thread, which is what the view model runs on in the app, a `start` runs the run up to its first suspension
 * before returning. Waits are virtual-time delays on the shared test scheduler.
 */
class ProcessingViewModelTests {
    private val viewModels = mutableListOf<ProcessingViewModel>()

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @After
    fun tearDown() {
        viewModels.forEach { it.close() }
        Dispatchers.resetMain()
    }

    /** iOS's default announcer posts to VoiceOver, which does nothing in a test; these tests don't listen. */
    private fun makeViewModel(runner: ProcessingRunning, announce: AccessibilityAnnouncing = {}): ProcessingViewModel =
        ProcessingViewModel(runner = runner, announce = announce).also { viewModels += it }

    private val video: SelectedVideo
        get() = SelectedVideo(assetIdentifier = "test", asset = AVURLAsset(File("/nonexistent.mov")), duration = 10.0)

    private val clip: ProcessedClip
        get() = ProcessedClip(
            window = TrickWindow(startTime = 1.0, endTime = 2.0),
            cropRect = NormalizedRect(minX = 0f, maxX = 1f, minY = 0f, maxY = 1f),
        )

    @Test
    fun testFailingRunSurfacesTheErrorMessage() = runTest {
        val viewModel = makeViewModel(ScriptedRunner(Behavior.Fail(TestError())))

        viewModel.start(video)
        waitUntilNotRunning(viewModel)

        val failed = viewModel.stateAs<ProcessingViewModel.State.Failed>("expected the failed state")
        assertEquals("kaput", failed.message)
        assertFalse(viewModel.isShowingClips)
    }

    @Test
    fun testEmptyResultStillNavigatesToTheClips() = runTest {
        val viewModel = makeViewModel(ScriptedRunner(Behavior.Succeed(clips = emptyList())))

        viewModel.start(video)
        waitUntilNotRunning(viewModel)

        assertEquals("expected the succeeded state", ProcessingViewModel.State.Succeeded, viewModel.state)
        assertEquals(emptyList<ProcessedClip>(), viewModel.result?.clips)
        assertTrue(viewModel.isShowingClips)
    }

    @Test
    fun testSuccessfulRunNavigatesToTheClips() = runTest {
        val viewModel = makeViewModel(ScriptedRunner(Behavior.Succeed(clips = listOf(clip))))

        viewModel.start(video)
        waitUntilNotRunning(viewModel)

        assertEquals("expected the succeeded state", ProcessingViewModel.State.Succeeded, viewModel.state)
        assertEquals(listOf(clip), viewModel.result?.clips)
        assertTrue(viewModel.isShowingClips)
    }

    @Test
    fun testProgressReachesTheViewAndCancelStopsTheRun() = runTest {
        val flag = CancelFlag()
        val viewModel = makeViewModel(ScriptedRunner(Behavior.ReportThenHang(flag)))

        viewModel.start(video)
        waitUntilProcessing(viewModel)
        val progress = viewModel.stateAs<ProcessingViewModel.State.Processing>(
            "the progress report never reached the view model",
        ).value
        assertEquals(42, progress.frame)
        assertEquals(100, progress.totalFrames)
        assertEquals(0.42, progress.fraction)

        viewModel.cancel()
        waitUntil { flag.observed }
        assertTrue("cancelling the run did not stop the runner", flag.observed)
    }

    /**
     * Cancelling mid-run has to leave a screen a user can come back to. The view cancels on disappear and starts on
     * appear, so a state left at its last running value would render a live progress bar over a view model with no
     * run, and `start` would refuse to restart.
     */
    @Test
    fun testCancelMidRunReturnsToIdleAndAllowsARestart() = runTest {
        val first = CancelFlag()
        val runner = ScriptedRunner(Behavior.ReportThenHang(first))
        val viewModel = makeViewModel(runner)

        viewModel.start(video)
        waitUntilProcessing(viewModel)

        viewModel.cancel()
        assertEquals("expected idle after cancel", ProcessingViewModel.State.Idle, viewModel.state)
        assertNull(viewModel.result)
        assertFalse(viewModel.isShowingClips)
        waitUntil { first.observed }

        runner.behavior = Behavior.Succeed(clips = listOf(clip))
        viewModel.start(video)
        waitUntilNotRunning(viewModel)

        assertEquals(
            "the screen did not restart after a cancel", ProcessingViewModel.State.Succeeded, viewModel.state,
        )
    }

    /**
     * A cancelled run keeps decoding its in-flight frame and reports progress afterwards. That report must not drive
     * the state machine back to `Processing`, which would strand the screen exactly the way leaving the state
     * untouched on cancel does.
     */
    @Test
    fun testLateProgressFromACancelledRunCannotRepaintTheScreen() = runTest {
        val cancelled = ProgressRelay()
        val restarted = ProgressRelay()
        val runner = ScriptedRunner(Behavior.RelayProgress(cancelled))
        val viewModel = makeViewModel(runner)

        viewModel.start(video)
        waitUntil { cancelled.isReady }

        viewModel.cancel()
        cancelled.report(ProcessingProgress(frame = 412, totalFrames = 1200))
        assertEquals(
            "a cancelled run's late progress repainted the screen", ProcessingViewModel.State.Idle, viewModel.state,
        )

        // And the screen still restarts, with the new run's reports landing.
        runner.behavior = Behavior.RelayProgress(restarted)
        viewModel.start(video)
        waitUntil { restarted.isReady }
        restarted.report(ProcessingProgress(frame = 7, totalFrames = 100))

        val progress = viewModel.stateAs<ProcessingViewModel.State.Processing>(
            "the restarted run never reached the screen",
        ).value
        assertEquals(7, progress.frame)
        viewModel.cancel()
    }

    /** Cancel is also what the screen calls on disappear when the success destination is pushed, so it must not
     * wipe the result the pushed screen is rendering. */
    @Test
    fun testCancelAfterSuccessKeepsTheResult() = runTest {
        val viewModel = makeViewModel(ScriptedRunner(Behavior.Succeed(clips = listOf(clip))))

        viewModel.start(video)
        waitUntilNotRunning(viewModel)
        viewModel.cancel()

        assertEquals("cancel discarded a finished run", ProcessingViewModel.State.Succeeded, viewModel.state)
        assertEquals(listOf(clip), viewModel.result?.clips)
        assertTrue(viewModel.isShowingClips)
    }

    /** "Clip it" lands on the clip list with nothing detected and the skip marked, so the list can tell it from a
     * run that looked and found nothing. */
    @Test
    fun testSkipAnalysisNavigatesToTheClipsWithoutRunning() = runTest {
        val flag = CancelFlag()
        val viewModel = makeViewModel(ScriptedRunner(Behavior.ReportThenHang(flag)))

        viewModel.skipAnalysis(video)

        assertEquals("expected the succeeded state", ProcessingViewModel.State.Succeeded, viewModel.state)
        assertEquals(emptyList<ProcessedClip>(), viewModel.result?.clips)
        assertEquals(emptyList<PoseFrameResult>(), viewModel.result?.detection?.poseFrames)
        assertEquals(true, viewModel.result?.analysisSkipped)
        assertTrue(viewModel.isShowingClips)
        // Nothing was started, and a skipped screen is finished: a later `start` (the screen's launch effect fires on
        // every appear) must not run the pipeline over it.
        viewModel.start(video)
        delay(50)
        assertEquals("a skipped screen started the pipeline", ProcessingViewModel.State.Succeeded, viewModel.state)
    }

    /** Pushing the clip list disappears Processing, which cancels — the skip's result has to survive that the same
     * way a finished run's does. */
    @Test
    fun testCancelAfterSkipKeepsTheResult() {
        val viewModel = makeViewModel(ScriptedRunner(Behavior.Succeed(clips = emptyList())))

        viewModel.skipAnalysis(video)
        viewModel.cancel()

        assertEquals("cancel discarded a skip", ProcessingViewModel.State.Succeeded, viewModel.state)
        assertEquals(true, viewModel.result?.analysisSkipped)
        assertTrue(viewModel.isShowingClips)
    }

    /** "Clip it" is gone once a run is in flight, but the model guards it anyway. */
    @Test
    fun testSkipWhileRunningIsIgnored() = runTest {
        val flag = CancelFlag()
        val viewModel = makeViewModel(ScriptedRunner(Behavior.ReportThenHang(flag)))

        viewModel.start(video)
        waitUntilProcessing(viewModel)
        viewModel.skipAnalysis(video)

        viewModel.stateAs<ProcessingViewModel.State.Processing>("a skip abandoned the in-flight run")
        assertNull(viewModel.result)
        assertFalse(viewModel.isShowingClips)
        viewModel.cancel()
        waitUntil { flag.observed }
    }

    /**
     * The clip list's "Analyze clips" after "Clip it": the list pops in the same call that leaves `Succeeded` — the
     * screen pops to Home when the list goes while it still reads `Succeeded` — and the run starts. The skip's result
     * stays for the list sliding away.
     */
    @Test
    fun testAnalyzeFromClipsAfterASkipPopsTheListAndRuns() = runTest {
        val flag = CancelFlag()
        val viewModel = makeViewModel(ScriptedRunner(Behavior.ReportThenHang(flag)))
        viewModel.skipAnalysis(video)

        viewModel.analyzeFromClips(video)

        assertNotEquals(
            "the list popped while the state still read succeeded", ProcessingViewModel.State.Succeeded,
            viewModel.state,
        )
        assertFalse(viewModel.isShowingClips)
        assertEquals(true, viewModel.result?.analysisSkipped)
        waitUntilProcessing(viewModel)
        viewModel.stateAs<ProcessingViewModel.State.Processing>("the analysis never started")
        viewModel.cancel()
        waitUntil { flag.observed }
        assertTrue("the run was not cancelled", flag.observed)
    }

    /** The run "Analyze clips" started lands back on the list, this time with what it found. */
    @Test
    fun testAnalyzeFromClipsLandsOnTheDetectedClips() = runTest {
        val viewModel = makeViewModel(ScriptedRunner(Behavior.Succeed(clips = listOf(clip))))
        viewModel.skipAnalysis(video)

        viewModel.analyzeFromClips(video)
        waitUntilNotRunning(viewModel)

        assertEquals("expected the succeeded state", ProcessingViewModel.State.Succeeded, viewModel.state)
        assertEquals(listOf(clip), viewModel.result?.clips)
        assertEquals(false, viewModel.result?.analysisSkipped)
        assertTrue(viewModel.isShowingClips)
    }

    /** Only a pushed list can ask: an idle screen and a run in flight both ignore it. */
    @Test
    fun testAnalyzeFromClipsWithoutTheListIsIgnored() = runTest {
        val flag = CancelFlag()
        val viewModel = makeViewModel(ScriptedRunner(Behavior.ReportThenHang(flag)))

        viewModel.analyzeFromClips(video)
        delay(50)
        assertEquals("an idle screen started a run", ProcessingViewModel.State.Idle, viewModel.state)

        viewModel.start(video)
        waitUntilProcessing(viewModel)
        viewModel.analyzeFromClips(video)
        viewModel.stateAs<ProcessingViewModel.State.Processing>("the in-flight run was replaced")
        delay(50)
        assertFalse("the in-flight run was cancelled", flag.observed)
        viewModel.cancel()
        waitUntil { flag.observed }
    }

    @Test
    fun testRetryAfterFailureRunsAgain() = runTest {
        val runner = ScriptedRunner(Behavior.Fail(TestError()))
        val viewModel = makeViewModel(runner)

        viewModel.start(video)
        waitUntilNotRunning(viewModel)
        viewModel.stateAs<ProcessingViewModel.State.Failed>("expected the failed state")

        runner.behavior = Behavior.Succeed(clips = listOf(clip))
        viewModel.retry(video)
        waitUntilNotRunning(viewModel)

        assertEquals(
            "expected the succeeded state after retry", ProcessingViewModel.State.Succeeded, viewModel.state,
        )
        assertTrue(viewModel.isShowingClips)
    }

    @Test
    fun testStartWhileRunningIsIgnored() = runTest {
        val flag = CancelFlag()
        val viewModel = makeViewModel(ScriptedRunner(Behavior.ReportThenHang(flag)))

        viewModel.start(video)
        viewModel.start(video) // second start must not replace the in-flight run
        viewModel.cancel()

        waitUntil { flag.observed }
        assertTrue("the first run was replaced instead of kept", flag.observed)
    }

    /** The screen's launch effect fires on every appear, so navigating back to a finished run must not re-run the
     * pipeline over it. */
    @Test
    fun testStartAfterTerminalStateIsIgnored() = runTest {
        val runner = ScriptedRunner(Behavior.Fail(TestError()))
        val viewModel = makeViewModel(runner)

        viewModel.start(video)
        waitUntilNotRunning(viewModel)
        viewModel.stateAs<ProcessingViewModel.State.Failed>("expected the failed state")

        runner.behavior = Behavior.Succeed(clips = listOf(clip))
        viewModel.start(video)
        waitUntilNotRunning(viewModel)

        viewModel.stateAs<ProcessingViewModel.State.Failed>("re-appearing re-ran a finished run")
        assertNull(viewModel.result)
    }

    /**
     * The pipeline reports once per processed frame. The throttle itself is asserted in
     * [ProcessingAnnouncementsTests]; this is the wiring that proves the state machine consults it rather than
     * speaking every report it renders.
     */
    @Test
    fun testProgressSpeaksOnlyTheQuartersTheRunCrosses() = runTest {
        val relay = ProgressRelay()
        val spoken = SpokenAnnouncements()
        val viewModel = makeViewModel(
            ScriptedRunner(Behavior.RelayProgress(relay)), announce = { spoken.messages += it },
        )

        viewModel.start(video)
        waitUntil { relay.isReady }
        for (frame in listOf(1, 150, 299, 300, 450, 600, 900, 1200)) {
            relay.report(ProcessingProgress(frame = frame, totalFrames = 1200))
        }

        assertEquals(
            listOf(
                "Analyzing frame 1 of 1200",
                "Analyzing frame 300 of 1200",
                "Analyzing frame 600 of 1200",
                "Analyzing frame 900 of 1200",
            ),
            spoken.messages,
        )
        viewModel.cancel()
    }

    /** The failed state stays on the Processing screen — no push, so no screen-change event — which makes the
     * announcement the only thing a listener gets. */
    @Test
    fun testFailureSpeaksTheReasonTheScreenShows() = runTest {
        val spoken = SpokenAnnouncements()
        val viewModel = makeViewModel(ScriptedRunner(Behavior.Fail(TestError())), announce = { spoken.messages += it })

        viewModel.start(video)
        waitUntilNotRunning(viewModel)

        assertEquals(listOf("Analysis failed. kaput"), spoken.messages)
    }

    /**
     * Cancel returns the screen to `Idle`, so the next run speaks its own first report. Carrying the abandoned run's
     * position forward would silence the restarted run until it passed wherever the old one stopped.
     */
    @Test
    fun testARestartedRunSpeaksItsOwnProgressFromTheStart() = runTest {
        val cancelled = ProgressRelay()
        val restarted = ProgressRelay()
        val spoken = SpokenAnnouncements()
        val runner = ScriptedRunner(Behavior.RelayProgress(cancelled))
        val viewModel = makeViewModel(runner, announce = { spoken.messages += it })

        viewModel.start(video)
        waitUntil { cancelled.isReady }
        cancelled.report(ProcessingProgress(frame = 900, totalFrames = 1200))
        viewModel.cancel()

        runner.behavior = Behavior.RelayProgress(restarted)
        viewModel.start(video)
        waitUntil { restarted.isReady }
        restarted.report(ProcessingProgress(frame = 1, totalFrames = 1200))

        assertEquals(listOf("Analyzing frame 900 of 1200", "Analyzing frame 1 of 1200"), spoken.messages)
        viewModel.cancel()
    }

    /** Same contract through `retry`, which is the button the failed state actually offers. */
    @Test
    fun testRetrySpeaksTheNewRunsProgressFromTheStart() = runTest {
        val restarted = ProgressRelay()
        val spoken = SpokenAnnouncements()
        val runner = ScriptedRunner(
            Behavior.ReportThenFail(ProcessingProgress(frame = 900, totalFrames = 1200), TestError()),
        )
        val viewModel = makeViewModel(runner, announce = { spoken.messages += it })

        viewModel.start(video)
        waitUntilNotRunning(viewModel)

        runner.behavior = Behavior.RelayProgress(restarted)
        viewModel.retry(video)
        waitUntil { restarted.isReady }
        restarted.report(ProcessingProgress(frame = 1, totalFrames = 1200))

        assertEquals(
            listOf(
                "Analyzing frame 900 of 1200",
                "Analysis failed. kaput",
                "Analyzing frame 1 of 1200",
            ),
            spoken.messages,
        )
        viewModel.cancel()
    }

    private suspend fun waitUntilNotRunning(viewModel: ProcessingViewModel) {
        waitUntil { !viewModel.isRunning }
    }

    private suspend fun waitUntilProcessing(viewModel: ProcessingViewModel) {
        waitUntil { viewModel.state is ProcessingViewModel.State.Processing }
    }

    private suspend fun waitUntil(condition: suspend () -> Boolean) {
        repeat(200) {
            if (condition()) return
            delay(5)
        }
    }

    /** The state as [T], or a failure naming what was expected and what the state was instead. */
    private inline fun <reified T : ProcessingViewModel.State> ProcessingViewModel.stateAs(message: String): T {
        val state = state
        return state as? T ?: throw AssertionError("$message, got $state")
    }
}

/** Collects what the view model handed to the screen reader, in order. The order is the assertion: the throttle is
 * only observable as "these reports spoke and those did not". */
private class SpokenAnnouncements {
    val messages = mutableListOf<String>()
}

/** Swift's `TestError.boom`, whose description is "kaput". */
private class TestError : Exception("kaput")

private class CancelFlag {
    @Volatile
    var observed = false
        private set

    fun noteCancelled() {
        observed = true
    }
}

/** Hands the run's `onProgress` back to the test, so a report can be fired at a chosen moment — after a cancel, say
 * — instead of racing the runner. */
private class ProgressRelay {
    @Volatile
    private var onProgress: (suspend (ProcessingProgress) -> Unit)? = null

    val isReady: Boolean get() = onProgress != null

    fun capture(onProgress: suspend (ProcessingProgress) -> Unit) {
        this.onProgress = onProgress
    }

    suspend fun report(progress: ProcessingProgress) {
        onProgress?.invoke(progress)
    }
}

private sealed class Behavior {
    data class Succeed(val clips: List<ProcessedClip>) : Behavior()

    data class Fail(val value: Exception) : Behavior()

    /** Reports one progress update, then sleeps until cancelled and records it on the flag. */
    data class ReportThenHang(val value: CancelFlag) : Behavior()

    /** Hands `onProgress` to the relay and sleeps, so the test drives the reporting. */
    data class RelayProgress(val value: ProgressRelay) : Behavior()

    /** Reports one progress update and then fails, so a retry runs with a run's worth of announcement state already
     * behind it. */
    data class ReportThenFail(val progress: ProcessingProgress, val error: Exception) : Behavior()
}

/**
 * A scripted [ProcessingRunning]: the real pipeline needs a video file and the model, so the view-model tests drive
 * the state machine with canned behaviors instead.
 */
private class ScriptedRunner(behavior: Behavior) : ProcessingRunning {
    /** Tests swap this between runs, sometimes while the previous run is still draining its cancellation, so it is
     * read once per run under a lock rather than left to race. */
    @get:Synchronized @set:Synchronized
    var behavior: Behavior = behavior

    override suspend fun run(
        video: SelectedVideo,
        people: PersonMode,
        onProgress: suspend (ProcessingProgress) -> Unit,
    ): ProcessingResult = when (val behavior = behavior) {
        is Behavior.Succeed -> ProcessingResult(
            detection = DetectedClips(clips = behavior.clips, poseFrames = emptyList()),
            asset = video.asset,
        )
        is Behavior.Fail -> throw behavior.value
        is Behavior.ReportThenHang -> {
            onProgress(ProcessingProgress(frame = 42, totalFrames = 100))
            try {
                delay(30_000)
            } catch (e: CancellationException) {
                behavior.value.noteCancelled()
                throw e
            }
            ProcessingResult(
                detection = DetectedClips(clips = emptyList(), poseFrames = emptyList()), asset = video.asset,
            )
        }
        is Behavior.ReportThenFail -> {
            onProgress(behavior.progress)
            throw behavior.error
        }
        is Behavior.RelayProgress -> {
            behavior.value.capture(onProgress)
            delay(30_000)
            ProcessingResult(
                detection = DetectedClips(clips = emptyList(), poseFrames = emptyList()), asset = video.asset,
            )
        }
    }
}
