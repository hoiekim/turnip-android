package com.hoiekim.turnip.clipeditor

import com.hoiekim.turnip.designsystem.AccessibilityAnnouncing
import com.hoiekim.turnip.foundation.CGAffineTransform
import com.hoiekim.turnip.foundation.CGFloat
import com.hoiekim.turnip.foundation.CGPoint
import com.hoiekim.turnip.foundation.CGRect
import com.hoiekim.turnip.foundation.CGSize
import com.hoiekim.turnip.foundation.TimeInterval
import com.hoiekim.turnip.pose.PoseFixture
import com.hoiekim.turnip.pose.PoseFrameResult
import com.hoiekim.turnip.trickdetection.CropRectCalculator
import com.hoiekim.turnip.trickdetection.NormalizedRect
import com.hoiekim.turnip.trickdetection.TrickWindow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.StandardTestDispatcher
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
import org.junit.Before
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs

/**
 * The clip editor's view model over a fake player and media (`EditorTestDoubles.kt`), on a test main dispatcher whose
 * virtual clock the waits run on.
 *
 * Three cases need a real movie decoded and played, so they are in androidTest's `ClipEditorDeviceTests`:
 * `testPreviewKeepsLoopingWhenTheWindowEndsAtTheAssetsEnd`, `testTeardownCancelsADetectionInFlight` and
 * `testAutoRotateLevelsTheWindowsHorizon`.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ClipEditorTests {
    @Before
    fun setUp() {
        Dispatchers.setMain(StandardTestDispatcher())
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    /**
     * 200x100 landscape source; the athlete's x positions below are exactly representable in Float so the crop
     * assertions don't fight float dust.
     */
    private val naturalSize = CGSize(200.0, 100.0)
    private val duration: TimeInterval = 60.0

    /**
     * 40 frames at the fixture's 0.1s interval: the athlete stands at x≈0.3 for the first 2s, then at x≈0.7 for the
     * next 2s. Trimming across the 2s boundary must move the crop rect with it.
     */
    private fun twoPositionFrames(): List<PoseFrameResult> {
        val early = (0 until 20).map { 0.28f + 0.04f * it.toFloat() / 19 }
        val late = (0 until 20).map { 0.68f + 0.04f * it.toFloat() / 19 }
        return PoseFixture.frames(hipXPositions = early + late)
    }

    private fun makeSource(
        window: TrickWindow = TrickWindow(startTime = 2.0, endTime = 5.0),
        frames: List<PoseFrameResult>,
    ): ClipEditorSource = ClipEditorSource(
        window = window,
        cropRect = NormalizedRect(minX = 0f, maxX = 1f, minY = 0f, maxY = 1f),
        // These tests inject media info directly and never load the asset.
        asset = "/dev/null",
        poseFrames = frames,
    )

    private fun makeViewModel(
        window: TrickWindow = TrickWindow(startTime = 2.0, endTime = 5.0),
        frames: List<PoseFrameResult>? = null,
    ): ClipEditorViewModel {
        val viewModel = makeEditorViewModel(
            source = makeSource(window = window, frames = frames ?: twoPositionFrames()),
        )
        viewModel.setMediaInfo(duration, naturalSize, CGAffineTransform.identity)
        return viewModel
    }

    // Auto-play gate

    /**
     * Remove animations and video auto-play are what the checklist requires the preview to respect. Gated, the
     * preview parks on the window's first frame and Play starts it.
     */
    @Test
    fun testPreviewDoesNotAutoPlayWhenTheSystemSaysNotTo() {
        val viewModel = makeEditorViewModel(
            source = makeSource(frames = twoPositionFrames()),
            mayAutoplayLoops = { false },
        )
        viewModel.setMediaInfo(duration, naturalSize, CGAffineTransform.identity)

        viewModel.startPreview()

        assertFalse(viewModel.isPlaying)
        viewModel.togglePlayback()
        assertTrue("Play must still start a gated preview on request", viewModel.isPlaying)
    }

    @Test
    fun testPreviewAutoPlaysWhenTheSystemAllowsIt() {
        val viewModel = makeEditorViewModel(
            source = makeSource(frames = twoPositionFrames()),
            mayAutoplayLoops = { true },
        )
        viewModel.setMediaInfo(duration, naturalSize, CGAffineTransform.identity)

        viewModel.startPreview()

        assertTrue(viewModel.isPlaying)
    }

    // Trimming leaves the framing alone

    /**
     * The framing is what the user last set, and a handle drag is a trim, not a re-crop: widening the window over the
     * athlete's whole travel must not grow the crop (which showed as the video shrinking under the fixed marker). Only
     * Auto follow refits, and a follow crop still all Auto follow's re-tracks.
     */
    @Test
    fun testTrimmingNeverChangesTheCropRectOrAKeyframeTheUserSet() {
        val viewModel = makeViewModel(
            window = TrickWindow(startTime = 2.0, endTime = 2.5),
            frames = twoPositionFrames(),
        )
        viewModel.applyCropScale(2.0)
        val cropRect = viewModel.cropRect
        val followCrop = viewModel.followCrop

        viewModel.trimStart(0.0)
        viewModel.trimEnd(3.9)
        viewModel.finishTrim()

        assertEquals(TrickWindow(startTime = 0.0, endTime = 3.9), viewModel.window)
        assertEquals(cropRect, viewModel.cropRect)
        assertEquals(followCrop, viewModel.followCrop)
    }

    @Test
    fun testLoadingMediaInfoLeavesTheCropRectAlone() {
        // The clip opens on the framing it arrived with, even when the window's own frames would fit differently
        // (here, the source's full-frame rect).
        val viewModel = makeViewModel(window = TrickWindow(startTime = 0.0, endTime = 3.9))

        assertEquals(NormalizedRect(minX = 0f, maxX = 1f, minY = 0f, maxY = 1f), viewModel.cropRect)
    }

    // Keyframe fit

    /**
     * The fit Auto follow gives an athlete who stays put (`ClipEditorViewModel.autoCropAdjustment`): `frames` inside
     * `window`, framed in `overlay`'s marker at `rotationRadians`.
     */
    private fun keyframeFit(
        frames: List<PoseFrameResult>,
        window: TrickWindow,
        overlay: ClipEditorViewModel.PreviewOverlay,
        rotationRadians: Double = 0.0,
    ): CropAdjustment? {
        val inWindow = frames.filter { it.timestamp >= window.startTime && it.timestamp <= window.endTime }
        return ClipEditorViewModel.autoCropAdjustment(
            normalizedKeypoints = CropRectCalculator.locatedPoints(inWindow),
            cropRect = overlay.cropRect,
            videoSize = overlay.videoSize,
            rotationRadians = rotationRadians,
            calculator = CropRectCalculator(),
        )
    }

    /**
     * The fit frames the window it is given: over the athlete's whole travel it frames all of it, and the later half
     * alone over a narrower window.
     */
    @Test
    fun testTheKeyframeFitFramesTheWindowsKeypoints() {
        // A portrait frame: the athlete's whole travel fits a 9:16 crop inside it, so the fit can hold every keypoint
        // without reaching past the frame.
        val frames = twoPositionFrames()
        val viewModel = makeEditorViewModel(
            source = makeSource(window = TrickWindow(startTime = 0.0, endTime = 3.9), frames = frames),
        )
        viewModel.setMediaInfo(
            duration = duration,
            naturalSize = CGSize(100.0, 200.0),
            preferredTransform = CGAffineTransform.identity,
        )
        val overlay = unwrap(viewModel.previewOverlay)
        val wideWindow = TrickWindow(startTime = 0.0, endTime = 3.9)
        val narrowWindow = TrickWindow(startTime = 2.0, endTime = 3.9)

        val wide = unwrap(keyframeFit(frames, wideWindow, overlay))
        val narrow = unwrap(keyframeFit(frames, narrowWindow, overlay))

        // Both fits keep every keypoint in play inside the marker...
        val marker = ClipEditorViewModel.markerBox(overlay.cropRect, aspectRatio = 9.0 / 16.0)
        for ((window, adjustment) in listOf(wideWindow to wide, narrowWindow to narrow)) {
            val inWindow = frames.filter { it.timestamp >= window.startTime && it.timestamp <= window.endTime }
            for (point in CropRectCalculator.locatedPoints(inWindow)) {
                val pixel = CGPoint(point.x * overlay.videoSize.width, point.y * overlay.videoSize.height)
                val position = markerPosition(pixel, cropRect = overlay.cropRect, adjustment = adjustment)
                assertTrue(abs(position.x) <= marker.width / 2 + 0.01)
                assertTrue(abs(position.y) <= marker.height / 2 + 0.01)
            }
        }
        // ...and the narrower window zooms in: the athlete's late position alone needs less of the frame than the
        // whole travel does.
        assertTrue(narrow.scale > wide.scale)
        assertEquals(0.0, narrow.rotationRadians, 0.0)
    }

    @Test
    fun testTheKeyframeFitAtZeroRotationReproducesThePipelinesFraming() {
        // A clip that opens on the pipeline's rect for its window: the fit is that same rect, so the adjustment is
        // identity — to within the float dust the pipeline's Float rect carries into the marker's ratio.
        val frames = twoPositionFrames()
        val window = TrickWindow(startTime = 2.0, endTime = 3.9)
        val pipelineRect = CropRectCalculator().cropRect(
            frames = frames.filter { it.timestamp >= window.startTime && it.timestamp <= window.endTime },
            renderedPixelSize = naturalSize,
        )
        val viewModel = makeEditorViewModel(
            source = ClipEditorSource(
                window = window,
                cropRect = pipelineRect ?: NormalizedRect(minX = 0f, maxX = 1f, minY = 0f, maxY = 1f),
                asset = "/dev/null",
                poseFrames = frames,
            ),
        )
        viewModel.setMediaInfo(duration, naturalSize, CGAffineTransform.identity)
        assertNotNull(pipelineRect)

        val fit = unwrap(keyframeFit(frames, window, unwrap(viewModel.previewOverlay)))

        assertEquals(1.0, fit.scale, 0.00001)
        assertEquals(0.0, fit.rotationRadians, 0.0)
        assertEquals(0.0, fit.offset.width, 0.001)
        assertEquals(0.0, fit.offset.height, 0.001)
    }

    @Test
    fun testTheKeyframeFitIsInDisplayedSpaceOnRotatedClips() {
        // 90°-rotated track: the encoded 200x100 is really a 100x200 portrait video. The keypoints are measured in
        // displayed space, so the fit's ratio snap must use the displayed size — the encoded naturalSize transposes
        // the dimensions and lands a wrongly-proportioned rect, which the marker (also displayed-space) wouldn't fit.
        val rotate90 = CGAffineTransform(a = 0.0, b = 1.0, c = -1.0, d = 0.0, tx = 100.0, ty = 0.0)
        val frames = twoPositionFrames()
        // Ends past the last frame's 39 × 0.1 s timestamp, which floating point puts a hair beyond 3.9, so the window
        // holds every frame `expected` below is built from.
        val window = TrickWindow(startTime = 0.0, endTime = 4.0)
        val viewModel = makeEditorViewModel(source = makeSource(window = window, frames = frames))
        viewModel.setMediaInfo(duration = duration, naturalSize = naturalSize, preferredTransform = rotate90)
        val overlay = unwrap(viewModel.previewOverlay)
        assertEquals(CGSize(100.0, 200.0), overlay.videoSize)

        val fit = unwrap(keyframeFit(frames, window, overlay))

        // The fit is the pipeline's rect for these frames in displayed space, expressed on the full-frame anchor: the
        // marker's width over the rect's is the scale.
        val expected = unwrap(CropRectCalculator().cropRect(frames = frames, renderedPixelSize = overlay.videoSize))
        val marker = ClipEditorViewModel.markerBox(overlay.cropRect, aspectRatio = 9.0 / 16.0)
        val expectedScale = marker.width / expected.denormalized(overlay.videoSize).width
        assertEquals(expectedScale, fit.scale, 0.0001)
    }

    @Test
    fun testMarkerBoxIsTheSmallestTargetRatioRectAroundTheCropRect() {
        // A 9:16 rect is its own marker box; a 1:2 full frame gets a wider one, centered.
        val own = CGRect(10.0, 20.0, 90.0, 160.0)
        assertEquals(own, ClipEditorViewModel.markerBox(own, aspectRatio = 9.0 / 16.0))

        val tall = ClipEditorViewModel.markerBox(CGRect(0.0, 0.0, 100.0, 200.0), aspectRatio = 9.0 / 16.0)
        assertEquals(112.5, tall.width, 0.0001)
        assertEquals(200.0, tall.height, 0.0001)
        assertEquals(50.0, tall.midX, 0.0001)

        val wide = ClipEditorViewModel.markerBox(CGRect(0.0, 0.0, 200.0, 100.0), aspectRatio = 9.0 / 16.0)
        assertEquals(200.0, wide.width, 0.0001)
        assertEquals(200.0 * 16 / 9, wide.height, 0.0001)
        assertEquals(50.0, wide.midY, 0.0001)
    }

    // Trim clamping

    @Test
    fun testTrimStartStopsAtEndMinusMinimumDuration() {
        val viewModel = makeViewModel(window = TrickWindow(startTime = 2.0, endTime = 5.0))

        viewModel.trimStart(4.9)

        assertEquals(4.5, viewModel.window.startTime, 0.0001)
        assertEquals(5.0, viewModel.window.endTime, 0.0001)
    }

    @Test
    fun testTrimStartClampsToZero() {
        val viewModel = makeViewModel()

        viewModel.trimStart(-5.0)

        assertEquals(0.0, viewModel.window.startTime, 0.0001)
    }

    @Test
    fun testTrimEndStopsAtStartPlusMinimumDuration() {
        val viewModel = makeViewModel(window = TrickWindow(startTime = 2.0, endTime = 5.0))

        viewModel.trimEnd(2.1)

        assertEquals(2.5, viewModel.window.endTime, 0.0001)
        assertEquals(2.0, viewModel.window.startTime, 0.0001)
    }

    @Test
    fun testTrimEndClampsToDuration() {
        val viewModel = makeViewModel()

        viewModel.trimEnd(600.0)

        assertEquals(duration, viewModel.window.endTime, 0.0001)
    }

    @Test
    fun testTrimmingBeforeMediaInfoLoadsIsANoOp() {
        // Without the duration there is nothing to clamp against; the handles wait.
        val viewModel = makeEditorViewModel(source = makeSource(frames = twoPositionFrames()))

        viewModel.trimStart(3.0)
        viewModel.trimEnd(4.0)

        assertEquals(2.0, viewModel.window.startTime, 0.0001)
        assertEquals(5.0, viewModel.window.endTime, 0.0001)
    }

    @Test
    fun testDetectedWindowOvershootingTheDurationIsReclampedOnLoad() {
        // The detector's trailing buffer can push endTime past the asset; the editor re-clamps on load so the preview
        // loop can't stall past the last frame.
        val viewModel = makeEditorViewModel(
            source = makeSource(window = TrickWindow(startTime = 58.0, endTime = 65.0), frames = twoPositionFrames()),
        )
        viewModel.setMediaInfo(duration, naturalSize, CGAffineTransform.identity)

        assertEquals(60.0, viewModel.window.endTime, 0.0001)
        assertEquals(58.0, viewModel.window.startTime, 0.0001)
    }

    @Test
    fun testClampedWindowKeepsMinimumDuration() {
        val clamped = ClipEditorViewModel.clamped(TrickWindow(startTime = 58.0, endTime = 65.0), duration = 60.0)

        assertEquals(58.0, clamped.startTime, 0.0001)
        assertEquals(60.0, clamped.endTime, 0.0001)
    }

    // Preview loop

    @Test
    fun testLoopBackFiresAtWindowEndDuringPlayback() {
        val window = TrickWindow(startTime = 2.0, endTime = 6.0)

        // The epsilon keeps the last frame from flashing past the end handle before the loop-back seek lands.
        assertTrue(ClipEditorViewModel.shouldLoopBack(6.0, window = window, isTrimming = false))
        assertTrue(ClipEditorViewModel.shouldLoopBack(5.96, window = window, isTrimming = false))
        assertFalse(ClipEditorViewModel.shouldLoopBack(5.0, window = window, isTrimming = false))
    }

    @Test
    fun testLoopBackSuppressedWhileTrimming() {
        // Dragging the end handle seeks exactly to the new end: the periodic time observer fires on that jump, and
        // without the guard it would read as the loop point and bounce the preview back to the window start mid-drag.
        val window = TrickWindow(startTime = 2.0, endTime = 6.0)

        assertFalse(ClipEditorViewModel.shouldLoopBack(6.0, window = window, isTrimming = true))
        assertFalse(ClipEditorViewModel.shouldLoopBack(5.96, window = window, isTrimming = true))
    }

    @Test
    fun testTrimEndSetsTheTrimmingLatch() {
        val viewModel = makeViewModel()
        assertFalse(viewModel.isTrimming)

        // 5.5 is inside [start + 0.5, duration] and differs from the current end (5).
        viewModel.trimEnd(5.5)
        assertTrue(viewModel.isTrimming)
    }

    @Test
    fun testTrimStartSetsTheTrimmingLatch() {
        val viewModel = makeViewModel()
        assertFalse(viewModel.isTrimming)

        viewModel.trimStart(3.0)
        assertTrue(viewModel.isTrimming)
    }

    @Test
    fun testFinishTrimClearsTheTrimmingLatch() {
        val viewModel = makeViewModel()

        viewModel.trimEnd(5.5)
        assertTrue(viewModel.isTrimming)

        viewModel.finishTrim()
        assertFalse(viewModel.isTrimming)
    }

    @Test
    fun testTeardownClearsTheTrimmingLatch() {
        // A cancelled drag never fires the gesture's end, so `finishTrim` never runs; the latch must not survive the
        // view going away.
        val viewModel = makeViewModel()

        viewModel.trimEnd(5.5)
        assertTrue(viewModel.isTrimming)

        viewModel.teardown()
        assertFalse(viewModel.isTrimming)
    }

    // Crop area actions

    /**
     * Keypoints at the corners of a box in the middle of a portrait frame, small enough that its fit at a modest turn
     * still lies inside the frame.
     */
    private fun centeredBoxFrames(): List<PoseFrameResult> = listOf(
        PoseFixture.frame(index = 20, hip = Pair(0.65f, 0.7f), upperBody = Pair(0.35f, 0.3f)),
        PoseFixture.frame(index = 21, hip = Pair(0.35f, 0.7f), upperBody = Pair(0.65f, 0.3f)),
    )

    /**
     * The crop area's value names the zoom and turn at the playhead in the units the actions step by, so a press of
     * Rotate clockwise reads back as a 5° turn.
     */
    @Test
    fun testCropDescriptionSpellsOutZoomAndTurn() {
        assertEquals("Zoom 100%, not turned", CropAdjustmentDescription.text(scale = 1.0, rotationRadians = 0.0))
        assertEquals(
            "Zoom 125%, turned 3° counterclockwise",
            CropAdjustmentDescription.text(scale = 1.25, rotationRadians = -3 * PI / 180),
        )
        assertEquals(
            "Zoom 50%, turned 90° clockwise",
            CropAdjustmentDescription.text(scale = 0.5, rotationRadians = PI / 2),
        )
    }

    /**
     * A zoom action is the gesture's own multiply, so the two paths land on the same framing and the clamp that
     * protects the gesture protects the action too.
     */
    @Test
    fun testZoomActionStepsThroughTheSameClampedScale() {
        val viewModel = makeFollowViewModel(followCrop = handFollowCrop())

        viewModel.applyCropScale(CropAdjustmentStep.zoomFactor)

        assertEquals(
            2 * CropAdjustmentStep.zoomFactor,
            viewModel.followCrop?.keyframes?.get(0)?.scale ?: 0.0,
            1e-9,
        )

        repeat(40) {
            viewModel.applyCropScale(CropAdjustmentStep.zoomFactor)
        }

        assertEquals(
            "repeated zoom-in must stop at the clamp",
            8.0,
            viewModel.followCrop?.keyframes?.get(0)?.scale,
        )
    }

    /**
     * The video point a position relative to the marker's center shows, under `adjustment`: the inverse of
     * `markerPosition`.
     */
    private fun videoPoint(position: CGPoint, cropRect: CGRect, adjustment: CropAdjustment): CGPoint {
        val unscaled = CGPoint(
            (position.x - adjustment.offset.width) / adjustment.scale,
            (position.y - adjustment.offset.height) / adjustment.scale,
        )
        val unturned = unscaled.applying(CGAffineTransform.rotation(-adjustment.rotationRadians))
        return CGPoint(unturned.x + cropRect.midX, unturned.y + cropRect.midY)
    }

    /** Asserts the marker shows video in every part of it: its four corners map to points inside the frame. */
    private fun assertMarkerInsideTheVideo(overlay: ClipEditorViewModel.PreviewOverlay, adjustment: CropAdjustment) {
        val marker = ClipEditorViewModel.markerBox(overlay.cropRect, aspectRatio = 9.0 / 16.0)
        for ((signX, signY) in listOf(-1.0 to -1.0, 1.0 to -1.0, -1.0 to 1.0, 1.0 to 1.0)) {
            val corner = CGPoint(signX * marker.width / 2, signY * marker.height / 2)
            val shown = videoPoint(corner, cropRect = overlay.cropRect, adjustment = adjustment)
            assertTrue("corner $corner shows past the left edge", shown.x >= -0.01)
            assertTrue("corner $corner shows past the top edge", shown.y >= -0.01)
            assertTrue("corner $corner shows past the right edge", shown.x <= overlay.videoSize.width + 0.01)
            assertTrue("corner $corner shows past the bottom edge", shown.y <= overlay.videoSize.height + 0.01)
        }
    }

    /**
     * Where a displayed-pixel keypoint lands relative to the marker's center under `adjustment` — the editor's and the
     * export's shared mapping: scale and rotation about the crop center, then the offset in screen space.
     */
    private fun markerPosition(point: CGPoint, cropRect: CGRect, adjustment: CropAdjustment): CGPoint {
        val turned = CGPoint(point.x - cropRect.midX, point.y - cropRect.midY)
            .applying(CGAffineTransform.rotation(adjustment.rotationRadians))
        return CGPoint(
            turned.x * adjustment.scale + adjustment.offset.width,
            turned.y * adjustment.scale + adjustment.offset.height,
        )
    }

    @Test
    fun testTheKeyframeFitKeepsEveryKeypointInsideTheMarkerAtItsRotation() {
        val frames = centeredBoxFrames()
        val viewModel = makeEditorViewModel(
            source = makeSource(window = TrickWindow(startTime = 2.0, endTime = 2.3), frames = frames),
        )
        viewModel.setMediaInfo(
            duration = duration,
            naturalSize = CGSize(100.0, 200.0),
            preferredTransform = CGAffineTransform.identity,
        )
        val rotation = PI / 18
        val overlay = unwrap(viewModel.previewOverlay)
        val keypoints = CropRectCalculator.locatedPoints(frames).map {
            CGPoint(it.x * overlay.videoSize.width, it.y * overlay.videoSize.height)
        }
        val marker = ClipEditorViewModel.markerBox(overlay.cropRect, aspectRatio = 9.0 / 16.0)
        val halfWidth = marker.width / 2
        val halfHeight = marker.height / 2

        val adjustment = unwrap(
            keyframeFit(frames, TrickWindow(startTime = 2.0, endTime = 2.3), overlay, rotationRadians = rotation),
        )

        assertEquals(rotation, adjustment.rotationRadians, 0.0001)
        for (point in keypoints) {
            val position = markerPosition(point, cropRect = overlay.cropRect, adjustment = adjustment)
            assertTrue("$point left the marker", abs(position.x) <= halfWidth + 0.01)
            assertTrue("$point left the marker", abs(position.y) <= halfHeight + 0.01)
        }
        assertMarkerInsideTheVideo(overlay, adjustment = adjustment)
    }

    /**
     * The whole crop shows video: on a landscape clip whose athlete spans most of the width, a 9:16 crop around all of
     * it would reach past the top and bottom of the frame, so the fit zooms to the frame's height instead of
     * letterboxing.
     */
    @Test
    fun testTheKeyframeFitKeepsTheMarkerInsideTheVideo() {
        val window = TrickWindow(startTime = 0.0, endTime = 4.0)
        val viewModel = makeViewModel(window = window, frames = twoPositionFrames())
        val overlay = unwrap(viewModel.previewOverlay)
        assertEquals(CGSize(200.0, 100.0), overlay.videoSize)

        val fit = unwrap(keyframeFit(twoPositionFrames(), window, overlay))

        assertMarkerInsideTheVideo(overlay, adjustment = fit)
        // Zoomed in: the crop's footprint is the frame's full height, a 56.25-wide box shown in the marker — which,
        // around this landscape full-frame anchor, is the anchor's 200 width tall enough for 9:16.
        assertEquals(200 / 56.25, fit.scale, 0.0001)
    }

    @Test
    fun testTheKeyframeFitKeepsTheMarkerInsideTheVideoWhenRotated() {
        val window = TrickWindow(startTime = 0.0, endTime = 4.0)
        val viewModel = makeViewModel(window = window, frames = twoPositionFrames())
        val overlay = unwrap(viewModel.previewOverlay)

        val fit = unwrap(keyframeFit(twoPositionFrames(), window, overlay, rotationRadians = PI / 9))

        assertMarkerInsideTheVideo(overlay, adjustment = fit)
    }

    // Containment

    @Test
    fun testContainedBoxInsideTheFrameIsUnchanged() {
        val box = CGRect(-20.0, -40.0, 45.0, 80.0)
        val contained = ClipEditorViewModel.containedInFrame(
            box,
            frameSize = CGSize(1080.0, 1920.0),
            cropCenter = CGPoint(540.0, 960.0),
            rotationRadians = 0.0,
        )

        assertEquals(box, contained)
    }

    @Test
    fun testContainedBoxPastAnEdgeSlidesBackByItsOverhang() {
        // Crop center at (100, 100) in a 200x100 frame: a box reaching x 130 in the turned space shows the frame's
        // right edge at x 100. It slides left by 30 and keeps its size.
        val box = CGRect(80.0, -20.0, 50.0, 40.0)
        val contained = ClipEditorViewModel.containedInFrame(
            box,
            frameSize = CGSize(200.0, 100.0),
            cropCenter = CGPoint(100.0, 50.0),
            rotationRadians = 0.0,
        )

        assertEquals(100.0, contained.maxX, 0.0001)
        assertEquals(box.size, contained.size)
        assertEquals(box.midY, contained.midY, 0.0001)
    }

    @Test
    fun testContainedBoxTallerThanTheFrameShrinksToItAtItsOwnRatio() {
        val box = CGRect(-30.0, -80.0, 60.0, 160.0)
        val contained = ClipEditorViewModel.containedInFrame(
            box,
            frameSize = CGSize(200.0, 100.0),
            cropCenter = CGPoint(100.0, 50.0),
            rotationRadians = 0.0,
        )

        assertEquals(100.0, contained.height, 0.0001)
        assertEquals(37.5, contained.width, 0.0001)
        assertEquals(0.0, contained.midY, 0.0001)
    }

    @Test
    fun testContainedBoxFitsTheTurnedFrame() {
        // A 200x100 frame turned a quarter turn about its center is 100 wide and 200 tall in the turned space: a
        // 60x160 box fits it whole, where it couldn't unturned.
        val box = CGRect(-30.0, -80.0, 60.0, 160.0)
        val contained = ClipEditorViewModel.containedInFrame(
            box,
            frameSize = CGSize(200.0, 100.0),
            cropCenter = CGPoint(100.0, 50.0),
            rotationRadians = PI / 2,
        )

        assertEquals(60.0, contained.size.width, 0.0001)
        assertEquals(160.0, contained.size.height, 0.0001)
    }

    @Test
    fun testContainedBoxCornersLieInsideAnObliquelyTurnedFrame() {
        val frame = CGSize(200.0, 100.0)
        val center = CGPoint(60.0, 30.0)
        val rotation = 0.5
        val box = CGRect(50.0, 10.0, 90.0, 160.0)
        val contained = ClipEditorViewModel.containedInFrame(
            box,
            frameSize = frame,
            cropCenter = center,
            rotationRadians = rotation,
        )

        assertEquals(box.width / box.height, contained.width / contained.height, 0.0001)
        val unturn = CGAffineTransform.rotation(-rotation)
        for (
            corner in listOf(
                CGPoint(contained.minX, contained.minY),
                CGPoint(contained.maxX, contained.minY),
                CGPoint(contained.minX, contained.maxY),
                CGPoint(contained.maxX, contained.maxY),
            )
        ) {
            val shown = corner.applying(unturn)
            assertTrue(shown.x + center.x >= -0.01)
            assertTrue(shown.y + center.y >= -0.01)
            assertTrue(shown.x + center.x <= frame.width + 0.01)
            assertTrue(shown.y + center.y <= frame.height + 0.01)
        }
    }

    @Test
    fun testTheKeyframeFitWithNoKeypointsInTheWindowIsNil() {
        val viewModel = makeViewModel(window = TrickWindow(startTime = 10.0, endTime = 13.0))

        assertNull(
            keyframeFit(
                twoPositionFrames(),
                TrickWindow(startTime = 10.0, endTime = 13.0),
                unwrap(viewModel.previewOverlay),
            ),
        )
    }

    @Test
    fun testCalculatorKeepsAPointPastTheFrameEdgeWhenNotSlidIntoFrame() {
        // The keyframe fit's reason for skipping the calculator's slide: in a turned space the frame isn't `[0, 1]`,
        // so the editor contains the rect itself, and the calculator must hand it the unslid rect around every point.
        val calculator = CropRectCalculator()
        val points = listOf(CGPoint(0.5, 0.5), CGPoint(1.05, 0.6))
        val size = CGSize(200.0, 100.0)

        val slid = unwrap(calculator.cropRect(points = points, renderedPixelSize = size))
        val unslid = unwrap(calculator.cropRect(points = points, renderedPixelSize = size, slidIntoFrame = false))

        // Slid, the rect is brought inside the frame (shrunk, here, since 9:16 on this box is taller than the frame);
        // unslid, it still reaches the point past the edge.
        assertTrue(slid.maxX <= 1)
        assertTrue(unslid.maxX >= 1.05f)
        assertTrue(unslid.width > slid.width)
    }

    // Auto rotate

    /** The follow crop's zoom and turn at the playhead. */
    private fun framingAtPlayhead(viewModel: ClipEditorViewModel): FollowFraming? =
        viewModel.followCrop?.path?.framing(viewModel.currentTime)

    @Test
    fun testAutoRotateBeforeMediaInfoLoadsIsANoOp() {
        val viewModel = makeEditorViewModel(source = makeSource(frames = emptyList()))

        viewModel.autoRotate()

        assertFalse(viewModel.isDetectingHorizon)
    }

    // Auto rotate toggles to Reset rotate

    /**
     * A view model whose Auto rotate answers at once with `rotation` (null: nothing to level by), with media info
     * loaded so the button is live.
     */
    private fun makeLevelingViewModel(rotation: Double?, announce: AccessibilityAnnouncing = {}): ClipEditorViewModel {
        val viewModel = makeEditorViewModel(
            source = makeSource(window = TrickWindow(startTime = 0.0, endTime = 3.9), frames = twoPositionFrames()),
            levelingRotation = { _, _ -> rotation },
            announce = announce,
        )
        viewModel.setMediaInfo(
            duration = duration,
            naturalSize = CGSize(100.0, 200.0),
            preferredTransform = CGAffineTransform.identity,
        )
        return viewModel
    }

    private suspend fun autoRotateAndWait(viewModel: ClipEditorViewModel) {
        viewModel.autoRotate()
        var waited = 0
        while (viewModel.isDetectingHorizon && waited < 5000) {
            delay(10)
            waited += 10
        }
        assertFalse(viewModel.isDetectingHorizon)
    }

    /**
     * Reset rotate returns the video to its original, unrotated orientation, not to the rotation the fingers had set
     * before the Auto tap.
     */
    @Test
    fun testResetRotateReturnsToTheOriginalOrientation() = runTest {
        val viewModel = makeLevelingViewModel(rotation = 0.25)
        viewModel.applyCropRotation(1.0)
        viewModel.applyCropScale(2.0)
        val zoom = unwrap(framingAtPlayhead(viewModel)?.scale)

        autoRotateAndWait(viewModel)

        assertEquals(0.25, framingAtPlayhead(viewModel)?.rotationRadians ?: 0.0, 1e-9)
        assertTrue(viewModel.isAutoRotateApplied)

        viewModel.resetRotate()

        assertFalse(viewModel.isAutoRotateApplied)
        assertEquals(0.0, framingAtPlayhead(viewModel)?.rotationRadians ?: 1.0, 1e-9)
        // The reset only touches the rotation, as the fit did.
        assertEquals(zoom, framingAtPlayhead(viewModel)?.scale ?: 0.0, 1e-9)
    }

    /**
     * Auto rotate and Reset rotate move the picture the way Auto follow does: each hands the preview to a new
     * generation of the pan and eases onto it, keeping the one it eases from.
     */
    @Test
    fun testAutoRotateAndResetRotateEaseThePreview() = runTest {
        val viewModel = makeLevelingViewModel(rotation = 0.25)
        val opened = unwrap(viewModel.followPan)
        assertEquals(PreviewPanWeights(mapOf(0 to 1.0)), viewModel.previewPan.weights)

        autoRotateAndWait(viewModel)

        val leveled = unwrap(viewModel.followPan)
        assertNotEquals(opened, leveled)
        assertEquals(PreviewPanWeights(mapOf(1 to 1.0)), viewModel.previewPan.weights)
        assertEquals(mapOf(0 to opened, 1 to leveled), viewModel.previewPan.pans)

        viewModel.resetRotate()

        assertEquals(PreviewPanWeights(mapOf(2 to 1.0)), viewModel.previewPan.weights)
        assertEquals(leveled, viewModel.previewPan.pans[1])
    }

    /**
     * Reset follow and Reset rotate are independent: returning one to the original leaves the other's result and its
     * button alone.
     */
    @Test
    fun testResetFollowAndResetRotateAreIndependent() = runTest {
        val viewModel = makeLevelingViewModel(rotation = 0.25)
        autoRotateAndWait(viewModel)
        assertTrue(viewModel.isAutoFollowApplied)
        assertTrue(viewModel.isAutoRotateApplied)

        viewModel.resetFollow()

        assertFalse(viewModel.isAutoFollowApplied)
        assertTrue(viewModel.isAutoRotateApplied)
        assertEquals(0.25, viewModel.followCrop?.resting?.rotationRadians ?: 0.0, 1e-9)

        viewModel.autoFollow()
        viewModel.resetRotate()

        assertFalse(viewModel.isAutoRotateApplied)
        assertTrue(viewModel.isAutoFollowApplied)
        assertEquals(0.0, framingAtPlayhead(viewModel)?.rotationRadians ?: 1.0, 1e-9)
    }

    /**
     * A pinch, turn or drag takes over from both fits at once, so both toggles turn off; a gesture that changed nothing
     * is not an edit.
     */
    @Test
    fun testAManualGestureReturnsBothButtonsToAuto() = runTest {
        val viewModel = makeLevelingViewModel(rotation = 0.25)
        autoRotateAndWait(viewModel)
        assertTrue(viewModel.isAutoFollowApplied)

        viewModel.applyCropScale(1.0)
        viewModel.applyCropRotation(0.0)
        viewModel.moveFollow(CGSize.zero)
        assertTrue("a no-op pinch is not an edit", viewModel.isAutoFollowApplied)
        assertTrue(viewModel.isAutoRotateApplied)

        viewModel.moveFollow(CGSize(1.0, 0.0))
        assertFalse(viewModel.isAutoFollowApplied)
        assertFalse(viewModel.isAutoRotateApplied)

        viewModel.autoFollow()
        viewModel.applyCropScale(1.5)
        assertFalse(viewModel.isAutoFollowApplied)

        viewModel.autoFollow()
        viewModel.applyCropRotation(0.1)
        assertFalse(viewModel.isAutoFollowApplied)
    }

    /**
     * Nothing to level by (an imported clip with no horizon) changes nothing, so the button stays on Auto rotate and
     * the notice says why.
     */
    @Test
    fun testAutoRotateFindingNothingLeavesTheButtonOnAuto() = runTest {
        val viewModel = makeLevelingViewModel(rotation = null)

        autoRotateAndWait(viewModel)

        assertFalse(viewModel.isAutoRotateApplied)
        assertEquals(0.0, unwrap(framingAtPlayhead(viewModel)?.rotationRadians), 0.0)
        assertTrue(viewModel.isShowingNoHorizonNotice)
    }

    /**
     * A trim is not a re-crop, so it is not a manual edit of the framing either: the fits stay on screen and their
     * buttons keep offering the reset.
     */
    @Test
    fun testTrimmingLeavesTheResetButtonsInPlace() = runTest {
        val viewModel = makeLevelingViewModel(rotation = 0.25)
        autoRotateAndWait(viewModel)

        viewModel.trimStart(1.0)
        viewModel.finishTrim()

        assertTrue(viewModel.isAutoFollowApplied)
        assertTrue(viewModel.isAutoRotateApplied)
    }

    // Framing toggles' tips

    /** Waits out an Auto rotate detection a toggle started. */
    private suspend fun waitForDetection(viewModel: ClipEditorViewModel) {
        var waited = 0
        while (viewModel.isDetectingHorizon && waited < 5000) {
            delay(10)
            waited += 10
        }
        assertFalse(viewModel.isDetectingHorizon)
    }

    /**
     * Each tap on Auto follow says, under the buttons and to TalkBack, which way it turned it. Over an athlete who
     * crosses the frame, so Auto follow has something to follow.
     */
    @Test
    fun testTheFollowToggleSaysWhatItTurnedOnAndOff() {
        val spoken = SpokenAnnouncements()
        val viewModel = makeFollowViewModel(announce = { spoken.messages.add(it) })
        assertTrue(viewModel.isAutoFollowApplied)
        assertNull(viewModel.framingTip)

        viewModel.toggleAutoFollow()

        assertFalse(viewModel.isAutoFollowApplied)
        assertEquals(FramingTip.AutoFollow(isOn = false), viewModel.framingTip)

        viewModel.toggleAutoFollow()

        assertTrue(viewModel.isAutoFollowApplied)
        assertFalse(viewModel.isShowingNothingToFollowNotice)
        assertEquals(FramingTip.AutoFollow(isOn = true), viewModel.framingTip)
        assertEquals(
            listOf(FramingTip.AutoFollow(isOn = false).message, FramingTip.AutoFollow(isOn = true).message),
            spoken.messages,
        )
    }

    /** Auto rotate is on only once its detection lands, so that is when it says so; turning it off says so at once. */
    @Test
    fun testTheRotateToggleSaysSoOnceItsTurnIsOnScreen() = runTest {
        val spoken = SpokenAnnouncements()
        val viewModel = makeLevelingViewModel(rotation = 0.25, announce = { spoken.messages.add(it) })

        viewModel.toggleAutoRotate()

        assertTrue(viewModel.isDetectingHorizon)
        assertNull("Auto rotate isn't on until its detection lands", viewModel.framingTip)
        waitForDetection(viewModel)
        assertTrue(viewModel.isAutoRotateApplied)
        assertEquals(FramingTip.AutoRotate(isOn = true), viewModel.framingTip)

        viewModel.toggleAutoRotate()

        assertFalse(viewModel.isAutoRotateApplied)
        assertEquals(FramingTip.AutoRotate(isOn = false), viewModel.framingTip)
        assertEquals(
            listOf(FramingTip.AutoRotate(isOn = true).message, FramingTip.AutoRotate(isOn = false).message),
            spoken.messages,
        )
    }

    /**
     * Where a notice says what happened, no tip says it too; and the next tap on a framing button takes the notice
     * down, answering for itself.
     */
    @Test
    fun testANoticeAnswersInPlaceOfATipUntilTheNextTap() = runTest {
        val spoken = SpokenAnnouncements()
        val viewModel = makeLevelingViewModel(rotation = null, announce = { spoken.messages.add(it) })

        viewModel.toggleAutoRotate()
        waitForDetection(viewModel)

        assertTrue(viewModel.isShowingNoHorizonNotice)
        assertNull(viewModel.framingTip)
        assertEquals(emptyList<String>(), spoken.messages)

        viewModel.toggleAutoFollow()

        assertFalse(viewModel.isShowingNoHorizonNotice)
        assertEquals(FramingTip.AutoFollow(isOn = false), viewModel.framingTip)
    }

    /** "Nothing to follow" answers a tap on Auto follow over an athlete who stays put, in place of its tip. */
    @Test
    fun testNothingToFollowAnswersInPlaceOfTheTip() {
        val spoken = SpokenAnnouncements()
        val standing = PoseFixture.frames(hipXPositions = List(40) { 0.5f })
        val viewModel = makeFollowViewModel(frames = standing, announce = { spoken.messages.add(it) })
        viewModel.toggleAutoFollow()
        assertEquals(FramingTip.AutoFollow(isOn = false), viewModel.framingTip)

        viewModel.toggleAutoFollow()

        assertTrue(viewModel.isShowingNothingToFollowNotice)
        assertNull(viewModel.framingTip)
        assertEquals(listOf(FramingTip.AutoFollow(isOn = false).message), spoken.messages)
    }

    /** A clip without pose analysis has Reset follow alone, which says the framing was reset. */
    @Test
    fun testResetFollowAloneSaysTheFollowWasReset() {
        val viewModel = makeFollowViewModel(frames = emptyList())
        viewModel.applyCropScale(1.5)
        assertTrue(viewModel.isFollowAdjusted)

        viewModel.toggleAutoFollow()

        assertFalse(viewModel.isFollowAdjusted)
        assertEquals(FramingTip.FollowReset, viewModel.framingTip)
    }

    /** A tip is up for a moment, then goes on its own. */
    @Test
    fun testATipGoesOnItsOwn() = runTest {
        val viewModel = makeLevelingViewModel(rotation = 0.25)

        viewModel.toggleAutoFollow()
        assertNotNull(viewModel.framingTip)

        var waited = 0.0
        while (viewModel.framingTip != null && waited < ClipEditorViewModel.framingTipDuration + 5) {
            delay(50)
            waited += 0.05
        }
        assertNull(viewModel.framingTip)
    }

    // Playback and mute

    @Test
    fun testTogglePlaybackFlips() {
        val viewModel = makeViewModel()

        assertFalse(viewModel.isPlaying)
        viewModel.togglePlayback()
        assertTrue(viewModel.isPlaying)
        viewModel.togglePlayback()
        assertFalse(viewModel.isPlaying)
    }

    @Test
    fun testToggleMuteFlips() {
        val viewModel = makeViewModel()

        assertFalse(viewModel.isMuted)
        viewModel.toggleMute()
        assertTrue(viewModel.isMuted)
    }

    // Follow crop

    /** A clip over the athlete's whole move, from x≈0.3 to x≈0.7. */
    private fun makeFollowViewModel(
        followCrop: FollowCrop? = null,
        frames: List<PoseFrameResult>? = null,
        announce: AccessibilityAnnouncing = {},
    ): ClipEditorViewModel {
        val viewModel = makeEditorViewModel(
            source = ClipEditorSource(
                window = TrickWindow(startTime = 0.0, endTime = 4.0),
                cropRect = NormalizedRect(minX = 0f, maxX = 1f, minY = 0f, maxY = 1f),
                followCrop = followCrop,
                asset = "/dev/null",
                poseFrames = frames ?: twoPositionFrames(),
            ),
            announce = announce,
        )
        viewModel.setMediaInfo(duration, naturalSize, CGAffineTransform.identity)
        return viewModel
    }

    /** A pinch zooms the follow crop at the playhead and turns Auto follow off. */
    @Test
    fun testAPinchZoomsTheFollowCropAtThePlayhead() {
        val viewModel = makeFollowViewModel()
        val before = unwrap(viewModel.followCrop)

        viewModel.applyCropScale(0.5)

        val after = unwrap(viewModel.followCrop)
        val time = viewModel.currentTime
        assertEquals(before.path.framing(time).scale * 0.5, after.path.framing(time).scale, 1e-6)
        assertEquals(before.path.framing(time).center.x, after.path.framing(time).center.x, 1e-6)
        assertFalse(viewModel.isAutoFollowApplied)
    }

    @Test
    fun testResetFollowReturnsToTheWholeFrameWithNoKeyframes() {
        val viewModel = makeFollowViewModel()

        viewModel.resetFollow()

        val crop = unwrap(viewModel.followCrop)
        assertTrue(crop.keyframes.isEmpty())
        assertEquals(CGPoint(100.0, 50.0), crop.resting.center)
        assertFalse(viewModel.isAutoFollowApplied)
        viewModel.autoFollow()
        assertTrue(viewModel.isAutoFollowApplied)
    }

    /**
     * An ease gives the new pan a generation of its own and hands it the weight, keeping the pan it eases from: Auto
     * follow's, the clip opened on, on Reset follow.
     */
    @Test
    fun testAnEaseHandsThePreviewToANewPanAndKeepsTheOldOne() {
        val viewModel = makeFollowViewModel()
        val auto = unwrap(viewModel.followPan)
        assertEquals(PreviewPanWeights(mapOf(0 to 1.0)), viewModel.previewPan.weights)
        assertEquals(mapOf(0 to auto), viewModel.previewPan.pans)

        viewModel.resetFollow()
        val reset = unwrap(viewModel.followPan)
        assertNotEquals(auto, reset)
        assertEquals(PreviewPanWeights(mapOf(1 to 1.0)), viewModel.previewPan.weights)
        assertEquals(mapOf(0 to auto, 1 to reset), viewModel.previewPan.pans)
    }

    /**
     * A change that doesn't ease of its own replaces the pan on screen in place, and an ease onto the pan already on
     * screen starts nothing.
     */
    @Test
    fun testAChangeThatDoesntEaseReplacesThePanOnScreen() {
        val viewModel = makeFollowViewModel()
        val weights = viewModel.previewPan.weights

        viewModel.moveFollow(CGSize(10.0, 0.0))
        val moved = unwrap(viewModel.followPan)
        assertEquals(weights, viewModel.previewPan.weights)
        assertEquals(mapOf(0 to moved), viewModel.previewPan.pans)

        viewModel.autoFollow()
        val auto = unwrap(viewModel.followPan)
        assertEquals(PreviewPanWeights(mapOf(1 to 1.0)), viewModel.previewPan.weights)
        viewModel.autoFollow()
        assertEquals(PreviewPanWeights(mapOf(1 to 1.0)), viewModel.previewPan.weights)
        assertEquals(mapOf(0 to moved, 1 to auto), viewModel.previewPan.pans)
    }

    /**
     * Without pose analysis the clip opens on the whole frame, and Reset follow is enabled only once a pinch has moved
     * it.
     */
    @Test
    fun testAClipWithoutPoseFramesFollowsByHandOnly() {
        val viewModel = makeFollowViewModel(frames = emptyList())

        assertFalse(viewModel.supportsAutoFollow)
        assertEquals(emptyList<FollowKeyframe>(), viewModel.followCrop?.keyframes)
        assertFalse(viewModel.isFollowAdjusted)
        viewModel.applyCropRotation(0.1)
        assertFalse("a turn alone is Reset rotate's", viewModel.isFollowAdjusted)
        viewModel.applyCropScale(1.5)
        assertTrue(viewModel.isFollowAdjusted)
        viewModel.resetFollow()
        assertFalse(viewModel.isFollowAdjusted)
        viewModel.moveFollow(CGSize(10.0, 0.0))
        assertTrue("a drag's keyframe enables Reset follow too", viewModel.isFollowAdjusted)
    }

    /**
     * A still athlete leaves nothing to follow: one framing and the notice. Its keyframe sits mid-window, 2 s into the
     * 4 s window, so one more at each of the window's ends, with the same framing, keeps a keyframe within a second of
     * each.
     */
    @Test
    fun testFollowingAStandingAthleteSaysThereIsNothingToFollow() {
        val standing = PoseFixture.frames(hipXPositions = List(40) { 0.5f })
        val viewModel = makeFollowViewModel(frames = standing)

        viewModel.autoFollow()

        val keyframes = unwrap(viewModel.followCrop?.keyframes)
        assertEquals(listOf(0.0, 2.0, 4.0), keyframes.map { it.time })
        assertTrue(keyframes.all { it.framing == keyframes[1].framing })
        assertTrue(viewModel.isShowingNothingToFollowNotice)
    }

    /**
     * A clip that opens without a follow crop shows Auto follow's from its first layout — the athlete's move, left to
     * right — and goes back without one if nothing changed it.
     */
    @Test
    fun testAClipOpeningWithoutACropShowsAutoFollows() {
        val viewModel = makeFollowViewModel()

        val crop = unwrap(viewModel.followCrop)
        assertTrue(viewModel.isAutoFollowApplied)
        assertTrue(crop.keyframes.size >= 2)
        assertTrue(crop.keyframes[0].center.x < crop.keyframes[crop.keyframes.size - 1].center.x)
        assertNotNull(viewModel.followPan)
        assertNull(viewModel.result.followCrop)

        viewModel.applyCropScale(1.2)

        assertNotNull(viewModel.result.followCrop)

        // A trim changes the window the Clip List would fit an unset crop to, zoom and all, so even an untouched crop
        // goes back set.
        val trimmed = makeFollowViewModel(frames = PoseFixture.frames(hipXPositions = List(40) { 0.5f }))
        trimmed.trimEnd(3.0)
        trimmed.finishTrim()
        assertNotNull(trimmed.result.followCrop)
    }

    /**
     * A follow crop still all Auto follow's re-tracks a trimmed window, positions and zoom, at the same turn: exactly
     * Auto follow's fit for the new window. One with a keyframe the user set or changed stays put.
     */
    @Test
    fun testATrimRetracksOnlyAnUntouchedAutoFollow() {
        val frames = twoPositionFrames()
        val full = CGRect(CGPoint.zero, naturalSize)
        val turned = unwrap(
            AutoFollow().fit(
                frames = frames.filter { it.timestamp <= 4 },
                cropRect = full,
                videoSize = naturalSize,
                rotationRadians = 0.1,
            ),
        ).crop
        val viewModel = makeFollowViewModel(followCrop = turned, frames = frames)

        viewModel.trimEnd(2.2)
        viewModel.finishTrim()

        val retracked = unwrap(viewModel.followCrop)
        val fresh = unwrap(
            AutoFollow().fit(
                frames = frames.filter { it.timestamp <= 2.2 },
                cropRect = full,
                videoSize = naturalSize,
                rotationRadians = 0.1,
                window = viewModel.window,
            ),
        ).crop
        assertEquals(fresh.keyframes, retracked.keyframes)
        assertNotEquals(turned.keyframes, retracked.keyframes)
        assertTrue(retracked.isUntouchedAutoFollow)
        val retrackedFrom = retracked

        viewModel.applyCropScale(1.3)
        val zoomed = unwrap(viewModel.followCrop)
        viewModel.trimEnd(3.0)
        viewModel.finishTrim()
        assertEquals("a zoomed keyframe is the user's", zoomed, viewModel.followCrop)

        val handSet = retrackedFrom.copy(
            keyframes = retrackedFrom.keyframes + FollowKeyframe(time = 3.0, center = CGPoint(120.0, 50.0)),
        )
        val viewModel2 = makeFollowViewModel(followCrop = handSet)
        viewModel2.trimEnd(3.5)
        viewModel2.finishTrim()
        assertEquals(handSet, viewModel2.followCrop)
    }

    // Keyframes by hand

    /**
     * A crop at zoom 2 with one keyframe Auto follow wrote at the window's start, where these tests' playhead sits (the
     * player has no item, so it reads as the window's start).
     */
    private fun handFollowCrop(rotationRadians: Double = 0.0): FollowCrop = FollowCrop.uniform(
        scale = 2.0,
        rotationRadians = rotationRadians,
        keyframes = listOf(
            FollowKeyframe(time = 0.0, center = CGPoint(60.0, 50.0), autoCenter = CGPoint(60.0, 50.0)),
            FollowKeyframe(time = 3.0, center = CGPoint(140.0, 50.0), autoCenter = CGPoint(140.0, 50.0)),
        ),
        restingCenter = CGPoint(100.0, 50.0),
        isAutoFollow = true,
    )

    /** `crop` with every keyframe a second later, away from the playhead. */
    private fun delayedASecond(crop: FollowCrop): FollowCrop =
        crop.copy(keyframes = crop.keyframes.map { it.copy(time = it.time + 1) })

    /**
     * Within reach of a keyframe a drag moves that keyframe: the video moved right on screen, so the crop's center
     * moved left in the source, by the move undone through the zoom.
     */
    @Test
    fun testADragNearAKeyframeMovesIt() {
        val viewModel = makeFollowViewModel(followCrop = handFollowCrop())

        viewModel.moveFollow(CGSize(20.0, -10.0))

        val crop = unwrap(viewModel.followCrop)
        assertEquals(2, crop.keyframes.size)
        assertEquals(50.0, crop.keyframes[0].center.x, 1e-9)
        assertEquals(55.0, crop.keyframes[0].center.y, 1e-9)
        assertFalse("a moved keyframe draws filled", crop.keyframes[0].isAutoFollows)
        assertFalse("a keyframe change turns Auto follow off", viewModel.isAutoFollowApplied)
    }

    /** Turned, a drag across the screen is a drag along the turned frame's axes in the source. */
    @Test
    fun testADragOnATurnedCropMovesAlongTheTurn() {
        val viewModel = makeFollowViewModel(followCrop = handFollowCrop(rotationRadians = PI / 2))

        viewModel.moveFollow(CGSize(20.0, 0.0))

        val center = unwrap(viewModel.followCrop?.keyframes?.firstOrNull()?.center)
        assertEquals(60.0, center.x, 1e-9)
        assertEquals(60.0, center.y, 1e-9)
    }

    /**
     * Away from every keyframe a drag adds one, starting from where the curve already is, so the picture at the
     * playhead is exactly where the finger left it.
     */
    @Test
    fun testADragAwayFromKeyframesAddsOneFromTheCurve() {
        val crop = delayedASecond(handFollowCrop())
        val viewModel = makeFollowViewModel(followCrop = crop)
        val before = crop.path.center(0.0)

        viewModel.moveFollow(CGSize(-8.0, 0.0))

        val after = unwrap(viewModel.followCrop)
        assertEquals(3, after.keyframes.size)
        val added = unwrap(after.keyframes.firstOrNull { it.time == 0.0 })
        assertNull(added.autoCenter)
        assertEquals(before.x + 4, added.center.x, 1e-9)
        assertEquals(before.x + 4, after.path.center(0.0).x, 1e-9)
    }

    /**
     * Removing a keyframe Auto follow wrote and the user moved puts it back; removing one the user added, or one never
     * moved, deletes it.
     */
    @Test
    fun testRemovingAKeyframeRevertsAMovedOneAndDeletesTheRest() {
        val viewModel = makeFollowViewModel(followCrop = handFollowCrop())
        viewModel.moveFollow(CGSize(20.0, 0.0))
        val moved = unwrap(viewModel.keyframeAtPlayhead)

        viewModel.removeKeyframe(moved)

        val reverted = unwrap(viewModel.followCrop?.keyframes?.firstOrNull())
        assertEquals(CGPoint(60.0, 50.0), reverted.center)
        assertTrue(reverted.isAutoFollows)

        viewModel.toggleKeyframeAtPlayhead()

        assertEquals(listOf(3.0), viewModel.followCrop?.keyframes?.map { it.time })
        viewModel.toggleKeyframeAtPlayhead()
        val added = unwrap(viewModel.followCrop?.keyframes?.firstOrNull { it.time == 0.0 })
        assertNull("the button adds a hand-set keyframe where the curve is", added.autoCenter)
        assertEquals(CGPoint(140.0, 50.0), added.center)
    }

    /**
     * A pinch and a turn set the playhead's keyframe, as a drag does: within reach of one they change it alone, and it
     * fills.
     */
    @Test
    fun testAPinchAndATurnSetThePlayheadsKeyframe() {
        val viewModel = makeFollowViewModel(followCrop = handFollowCrop())

        viewModel.applyCropScale(1.5)
        viewModel.applyCropRotation(0.2)

        val crop = unwrap(viewModel.followCrop)
        assertEquals(2, crop.keyframes.size)
        assertEquals(3.0, crop.keyframes[0].scale, 1e-9)
        assertEquals(0.2, crop.keyframes[0].rotationRadians, 1e-9)
        assertEquals(CGPoint(60.0, 50.0), crop.keyframes[0].center)
        assertFalse(crop.keyframes[0].isAutoFollows)
        assertEquals("the keyframe away from the playhead", handFollowCrop().keyframes[1], crop.keyframes[1])
        assertFalse(viewModel.isAutoFollowApplied)
    }

    /** A pinch keeps the editor's own zoom range: the pixel floor is only Auto follow's. */
    @Test
    fun testAPinchInFollowKeepsTheEditorsZoomRange() {
        val viewModel = makeFollowViewModel(followCrop = handFollowCrop())

        viewModel.applyCropScale(1000.0)

        assertEquals(ClipEditorViewModel.scaleRange.endInclusive, viewModel.followCrop?.keyframes?.get(0)?.scale)
    }

    /**
     * One two-finger gesture writes its drag, pinch and turn into one keyframe as the fingers lift, and the picture it
     * leaves is the one the live gesture drew: the preview's framing at the playhead, with the live pinch and turn and
     * the drag on screen on top, lands every source point where the committed keyframe draws it.
     */
    @Test
    fun testOneGestureWritesTheKeyframeTheLivePreviewDrew() {
        val viewModel = makeFollowViewModel(followCrop = handFollowCrop())
        val previewScale: CGFloat = 0.5
        val translation = CGSize(20.0, -6.0)
        val cropCenter = CGPoint(100.0, 50.0)
        val live = viewModel.previewPan.framing(viewModel.currentTime, gestureScale = 2.0, gestureRotation = PI / 2)
        viewModel.applyFollowGesture(
            translation = translation,
            previewScale = previewScale,
            scale = 2.0,
            rotation = PI / 2,
        )

        val crop = unwrap(viewModel.followCrop)
        assertEquals(2, crop.keyframes.size)
        assertEquals(4.0, crop.keyframes[0].scale, 1e-9)
        assertEquals(PI / 2, crop.keyframes[0].rotationRadians, 1e-9)
        val committed = viewModel.previewPan.framing(viewModel.currentTime)

        /**
         * Where a framing draws `point`, in on-screen points from the marker's center, with a further on-screen
         * `offset`.
         */
        fun drawn(point: CGPoint, framing: PreviewFraming, offset: CGSize = CGSize.zero): CGPoint {
            val moved = CGPoint(
                (point.x - cropCenter.x + framing.shift.x) * framing.scale * previewScale,
                (point.y - cropCenter.y + framing.shift.y) * framing.scale * previewScale,
            ).applying(CGAffineTransform.rotation(framing.rotationRadians))
            return CGPoint(moved.x + offset.width, moved.y + offset.height)
        }
        for (point in listOf(CGPoint(60.0, 50.0), CGPoint(0.0, 0.0), CGPoint(180.0, 90.0))) {
            val before = drawn(point, live, offset = translation)
            val after = drawn(point, committed)
            assertEquals("$point", before.x, after.x, 1e-6)
            assertEquals("$point", before.y, after.y, 1e-6)
        }
    }

    /** Away from every keyframe a pinch adds one from where the curves already are, zoomed. */
    @Test
    fun testAPinchAwayFromKeyframesAddsOneFromTheCurves() {
        val crop = delayedASecond(handFollowCrop())
        val viewModel = makeFollowViewModel(followCrop = crop)

        viewModel.applyCropScale(1.5)

        val after = unwrap(viewModel.followCrop)
        assertEquals(3, after.keyframes.size)
        val added = unwrap(after.keyframes.firstOrNull { it.time == 0.0 })
        assertEquals(crop.path.center(0.0), added.center)
        assertEquals(3.0, added.scale, 1e-9)
        assertNull(added.autoFraming)
    }

    /** Removing a keyframe Auto follow wrote, after a drag, a pinch and a turn changed it, puts back all three. */
    @Test
    fun testRemovingAChangedKeyframeRestoresItsPositionZoomAndTurn() {
        val viewModel = makeFollowViewModel(followCrop = handFollowCrop())
        viewModel.applyFollowGesture(translation = CGSize(10.0, 4.0), previewScale = 1.0, scale = 1.3, rotation = -0.1)
        val changed = unwrap(viewModel.keyframeAtPlayhead)
        assertFalse(changed.isAutoFollows)

        viewModel.removeKeyframe(changed)

        assertEquals(handFollowCrop().keyframes, viewModel.followCrop?.keyframes)
    }

    /**
     * "Apply zoom and turn to all keyframes" gives every keyframe one keyframe's zoom and turn and keeps every
     * position. The keyframes it changes are the user's, and the picture eases there.
     */
    @Test
    fun testApplyingAKeyframesZoomAndTurnToAllKeepsThePositions() {
        val hand = handFollowCrop()
        val sorted = (
            hand.keyframes +
                FollowKeyframe(time = 2.0, center = CGPoint(90.0, 40.0), scale = 1.2, rotationRadians = 0.0)
            ).sortedBy { it.time }
        val crop = hand.copy(
            keyframes = listOf(sorted[0].copy(scale = 3.0, rotationRadians = 0.25)) + sorted.drop(1),
        )
        val viewModel = makeFollowViewModel(followCrop = crop)
        val weights = viewModel.previewPan.weights

        viewModel.applyZoomAndTurnToAllKeyframes(crop.keyframes[0])

        val applied = unwrap(viewModel.followCrop)
        assertEquals(crop.keyframes.map { it.center }, applied.keyframes.map { it.center })
        assertEquals(listOf(3.0, 3.0, 3.0), applied.keyframes.map { it.scale })
        assertEquals(listOf(0.25, 0.25, 0.25), applied.keyframes.map { it.rotationRadians })
        assertTrue(applied.keyframes.all { !it.isAutoFollows })
        assertFalse(viewModel.isAutoFollowApplied)
        assertNotEquals("it eases onto a new generation", weights, viewModel.previewPan.weights)

        viewModel.applyCropScale(2.0)
        viewModel.applyZoomAndTurnAtPlayheadToAllKeyframes()
        assertEquals(listOf(6.0, 6.0, 6.0), viewModel.followCrop?.keyframes?.map { it.scale })
    }

    /** Without keyframes there is nothing to apply. */
    @Test
    fun testApplyingToAllWithoutKeyframesDoesNothing() {
        val viewModel = makeFollowViewModel(frames = emptyList())
        val crop = viewModel.followCrop

        viewModel.applyZoomAndTurnAtPlayheadToAllKeyframes()

        assertEquals(crop, viewModel.followCrop)
    }

    /** The crop area's value reads the zoom and turn at the playhead. */
    @Test
    fun testTheCropDescriptionReadsTheTurnAtThePlayhead() {
        val viewModel = makeFollowViewModel()
        assertTrue(viewModel.cropAdjustmentDescription.contains("not turned"))

        viewModel.applyCropRotation(PI / 18)

        assertTrue(viewModel.cropAdjustmentDescription.contains("turned 10° clockwise"))
    }

    // Commit

    @Test
    fun testResultReflectsTheEdits() {
        val viewModel = makeViewModel()

        viewModel.applyCropScale(2.0)
        viewModel.trimStart(3.0)

        val result = viewModel.result
        assertEquals(3.0, result.window.startTime, 0.0001)
        assertEquals(viewModel.cropRect, result.cropRect)
        assertNotNull(result.followCrop)
        assertEquals(viewModel.followCrop, result.followCrop)
    }

    // Overlay geometry

    @Test
    fun testPreviewOverlayNeedsMediaInfo() {
        val viewModel = makeEditorViewModel(source = makeSource(frames = twoPositionFrames()))

        assertNull(viewModel.previewOverlay)
    }

    @Test
    fun testVisibleRangeSpansTheWholeAsset() {
        // The timeline shows the whole video (not a zoomed range around the window), so a clip's position on it reads
        // as "roughly this part of the video."
        val viewModel = makeViewModel(window = TrickWindow(startTime = 20.0, endTime = 23.0))

        val range = viewModel.visibleRange
        assertEquals(0.0, range?.start ?: -1.0, 0.0001)
        assertEquals(duration, range?.endInclusive ?: -1.0, 0.0001)
    }

    @Test
    fun testVisibleRangeIsNilBeforeDurationLoads() {
        val viewModel = makeEditorViewModel(source = makeSource(frames = twoPositionFrames()))

        assertNull(viewModel.visibleRange)
    }

    @Test
    fun testDurationLabelShowsOneDecimalSecond() {
        val viewModel = makeViewModel(window = TrickWindow(startTime = 1.0, endTime = 3.35))

        assertEquals("2.4s", viewModel.durationLabel)
    }

    // Stage geometry

    @Test
    fun testMarkerRectIsTheLargestTargetRatioRectCenteredInTheInsetStage() {
        val stage = CGRect(0.0, 113.0, 393.0, 500.0)

        val marker = ClipEditorStage.markerRect(stage, aspectRatio = 9.0 / 16.0)

        // 393 - 2*24 = 345 wide would need 613 of height; 500 - 2*12 = 476 fits instead.
        assertEquals(476.0, marker.height, 0.001)
        assertEquals(476.0 * 9 / 16, marker.width, 0.001)
        assertEquals(stage.midX, marker.midX, 0.001)
        assertEquals(stage.midY, marker.midY, 0.001)
    }

    @Test
    fun testMarkerRectIsWidthBoundOnAShortStage() {
        val stage = CGRect(0.0, 0.0, 393.0, 1000.0)

        val marker = ClipEditorStage.markerRect(stage, aspectRatio = 9.0 / 16.0)

        assertEquals(345.0, marker.width, 0.001)
        assertEquals(345.0 * 16 / 9, marker.height, 0.001)
    }

    @Test
    fun testMarkerRectDoesNotDependOnTheClip() {
        val stage = CGRect(0.0, 113.0, 393.0, 500.0)

        assertEquals(
            ClipEditorStage.markerRect(stage, aspectRatio = 9.0 / 16.0),
            ClipEditorStage.markerRect(stage, aspectRatio = 9.0 / 16.0),
        )
    }

    @Test
    fun testVideoPlacementLandsTheCropRectOnTheMarker() {
        // A 1080x1920 frame with a 540x960 crop at its right edge: the crop must fill the marker, so the video is twice
        // the marker's size and hangs off its left.
        val marker = CGRect(36.0, 125.0, 320.0, 320.0 * 16 / 9)

        val placement = unwrap(
            ClipEditorStage.videoPlacement(
                videoSize = CGSize(1080.0, 1920.0),
                cropRect = CGRect(540.0, 480.0, 540.0, 960.0),
                marker = marker,
            ),
        )

        val scale = 320.0 / 540.0
        assertEquals(scale, placement.pointsPerDisplayedPixel, 0.0001)
        assertEquals(1080 * scale, placement.frame.width, 0.001)
        assertEquals(1920 * scale, placement.frame.height, 0.001)
        // The crop's center (810, 960) lands on the marker's center.
        assertEquals(marker.midX, placement.frame.minX + 810 * scale, 0.001)
        assertEquals(marker.midY, placement.frame.minY + 960 * scale, 0.001)
    }

    @Test
    fun testVideoPlacementOfALandscapeFrameRunsPastTheScreen() {
        // A 1920x1080 landscape frame with a 9:16 crop rect overhanging it top and bottom (a hand-added clip's
        // full-frame rect carries the marker past the frame the same way): the crop still fills the marker, so the
        // frame is laid out far wider than any screen, with the overhang above and below it empty.
        val marker = CGRect(36.0, 125.0, 320.0, 320.0 * 16 / 9)
        val cropHeight: CGFloat = 750.0 * 16 / 9
        val overhang = (cropHeight - 1080) / 2
        val crop = CGRect(600.0, -overhang, 750.0, cropHeight)

        val placement = unwrap(
            ClipEditorStage.videoPlacement(videoSize = CGSize(1920.0, 1080.0), cropRect = crop, marker = marker),
        )

        val scale = 320.0 / 750.0
        assertEquals(scale, placement.pointsPerDisplayedPixel, 0.0001)
        assertEquals(1920 * scale, placement.frame.width, 0.001)
        assertTrue(placement.frame.width > 393)
        // The frame sits inside the marker vertically, centered: the bars above and below are the overhang at this
        // scale.
        assertEquals(marker.minY + overhang * scale, placement.frame.minY, 0.01)
        assertEquals(marker.maxY - overhang * scale, placement.frame.maxY, 0.01)
    }

    /**
     * The controls reach into the bottom inset, leaving the gesture bar its clearance, and keep a margin under them on
     * a screen without a bottom inset.
     */
    @Test
    fun testTheControlsReachIntoTheBottomInset() {
        assertEquals(22.0, ClipEditorView.controlsBottomPadding(safeAreaBottom = 34.0), 0.0)
        assertEquals(8.0, ClipEditorView.controlsBottomPadding(safeAreaBottom = 0.0), 0.0)
    }

    @Test
    fun testVideoPlacementReturnsNilForDegenerateInputs() {
        val marker = CGRect(0.0, 0.0, 320.0, 568.0)
        assertNull(
            ClipEditorStage.videoPlacement(
                videoSize = CGSize.zero,
                cropRect = CGRect(0.0, 0.0, 1.0, 1.0),
                marker = marker,
            ),
        )
        assertNull(
            ClipEditorStage.videoPlacement(videoSize = CGSize(100.0, 100.0), cropRect = CGRect.zero, marker = marker),
        )
        assertNull(
            ClipEditorStage.videoPlacement(
                videoSize = CGSize(100.0, 100.0),
                cropRect = CGRect(0.0, 0.0, 1.0, 1.0),
                marker = CGRect.zero,
            ),
        )
    }

    // Load failure

    /**
     * `/dev/null` isn't a video, so the media info doesn't load (here [FakeEditorMedia] answers for it as
     * `DeviceEditorMedia` does; androidTest's `ClipEditorDeviceTests` reads the real file):
     * [ClipEditorViewModel.prepare] must surface `failedToLoad` instead of returning silently and leaving the screen on
     * the loading placeholder forever.
     */
    @Test
    fun testPrepareSurfacesLoadFailure() = runTest {
        val viewModel = makeEditorViewModel(source = makeSource(frames = emptyList()))
        assertFalse(viewModel.failedToLoad)

        viewModel.prepare()

        assertTrue(viewModel.failedToLoad)
        assertNull(viewModel.duration)
    }
}

/** Collects what the view model handed to TalkBack, in order. */
private class SpokenAnnouncements {
    val messages: MutableList<String> = mutableListOf()
}
