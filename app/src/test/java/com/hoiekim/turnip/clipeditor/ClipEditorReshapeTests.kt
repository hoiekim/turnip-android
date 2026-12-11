package com.hoiekim.turnip.clipeditor

import com.hoiekim.turnip.foundation.CGAffineTransform
import com.hoiekim.turnip.foundation.CGFloat
import com.hoiekim.turnip.foundation.CGPoint
import com.hoiekim.turnip.foundation.CGRect
import com.hoiekim.turnip.foundation.CGSize
import com.hoiekim.turnip.pose.PoseFixture
import com.hoiekim.turnip.pose.PoseFrameResult
import com.hoiekim.turnip.trickdetection.NormalizedRect
import com.hoiekim.turnip.trickdetection.TrickWindow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * The crop marker's corner handles: a drag reshapes the marker (`ClipEditorStage.resizedMarker`) and letting go gives
 * the clip that shape (`ClipEditorViewModel.resizeCrop`), with the picture the drawn rectangle held filling the marker
 * once it settles at its new shape.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ClipEditorReshapeTests {
    @Before
    fun setUp() {
        Dispatchers.setMain(StandardTestDispatcher())
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    /** 200x100 landscape source, as `ClipEditorTests`' follow fixtures. */
    private val naturalSize = CGSize(200.0, 100.0)
    private val stage = CGRect(0.0, 113.0, 393.0, 500.0)

    /** The athlete at x≈0.3 for 2 s, then at x≈0.7 for 2 s. */
    private fun twoPositionFrames(): List<PoseFrameResult> {
        val early = (0 until 20).map { 0.28f + 0.04f * it.toFloat() / 19 }
        val late = (0 until 20).map { 0.68f + 0.04f * it.toFloat() / 19 }
        return PoseFixture.frames(hipXPositions = early + late)
    }

    private fun makeViewModel(
        followCrop: FollowCrop? = null,
        frames: List<PoseFrameResult>? = null,
    ): ClipEditorViewModel {
        val viewModel = makeEditorViewModel(
            source = ClipEditorSource(
                window = TrickWindow(startTime = 0.0, endTime = 4.0),
                cropRect = NormalizedRect(minX = 0f, maxX = 1f, minY = 0f, maxY = 1f),
                followCrop = followCrop,
                asset = "/dev/null",
                poseFrames = frames ?: twoPositionFrames(),
            ),
        )
        viewModel.setMediaInfo(60.0, naturalSize, CGAffineTransform.identity)
        return viewModel
    }

    /** A turned crop at a zoom other than 1, with a keyframe at the playhead and one away from it. */
    private fun turnedCrop(): FollowCrop = FollowCrop(
        keyframes = listOf(
            FollowKeyframe(time = 0.0, center = CGPoint(80.0, 45.0), scale = 1.6, rotationRadians = 0.2),
            FollowKeyframe(time = 3.0, center = CGPoint(130.0, 55.0), scale = 2.4, rotationRadians = 0.2),
        ),
        resting = FollowFraming(center = CGPoint(100.0, 50.0), scale = 1.6, rotationRadians = 0.2),
        isAutoFollow = false,
    )

    /**
     * The source point, in displayed pixels, the editor draws at `point` on screen: the framing's center at the
     * marker's center, zoomed by its scale times the placement's points per pixel and turned by its turn (`FollowPan`,
     * `ClipEditorStage.videoPlacement`).
     */
    private fun sourcePoint(point: CGPoint, marker: CGRect, cropRect: CGRect, framing: FollowFraming): CGPoint {
        val placement = unwrap(
            ClipEditorStage.videoPlacement(videoSize = naturalSize, cropRect = cropRect, marker = marker),
        )
        val offset = CGPoint(
            (point.x - marker.midX) / placement.pointsPerDisplayedPixel,
            (point.y - marker.midY) / placement.pointsPerDisplayedPixel,
        ).applying(CGAffineTransform.rotation(-framing.rotationRadians))
        return CGPoint(framing.center.x + offset.x / framing.scale, framing.center.y + offset.y / framing.scale)
    }

    private fun corners(rect: CGRect): List<CGPoint> = ClipEditorStage.Corner.entries.map { it.point(rect) }

    // Reshape

    /**
     * What the drawn rectangle's corners showed before the release is what the settled marker's corners show after, at
     * every keyframe and at rest — wherever the marker settles.
     */
    @Test
    fun testAReshapeKeepsThePictureUnderTheDrawnRectangle() {
        val viewModel = makeViewModel(followCrop = turnedCrop())
        val before = unwrap(viewModel.followCrop)
        val cropRect = unwrap(viewModel.previewOverlay?.cropRect)
        val marker = ClipEditorStage.markerRect(stage, aspectRatio = viewModel.targetAspectRatio)
        val placement = unwrap(
            ClipEditorStage.videoPlacement(videoSize = naturalSize, cropRect = cropRect, marker = marker),
        )
        val drawn = ClipEditorStage.resizedMarker(
            marker,
            corner = ClipEditorStage.Corner.bottomTrailing,
            translation = CGSize(60.0, -170.0),
            stage = stage,
        )

        viewModel.resizeCrop(marker = marker, drawn = drawn, previewScale = placement.pointsPerDisplayedPixel)

        val after = unwrap(viewModel.followCrop)
        assertEquals(drawn.width / drawn.height, after.aspectRatio, 1e-9)
        assertNotEquals(before.aspectRatio, after.aspectRatio)
        val settled = ClipEditorStage.markerRect(stage, aspectRatio = viewModel.targetAspectRatio)
        assertEquals(drawn.width / drawn.height, settled.width / settled.height, 1e-6)
        val framings = before.keyframes.map { it.framing }.zip(after.keyframes.map { it.framing }) +
            listOf(before.resting to after.resting)
        for ((old, new) in framings) {
            for ((drawnCorner, settledCorner) in corners(drawn).zip(corners(settled))) {
                val shown = sourcePoint(drawnCorner, marker = marker, cropRect = cropRect, framing = old)
                val lands = sourcePoint(settledCorner, marker = settled, cropRect = cropRect, framing = new)
                assertEquals(shown.x, lands.x, 1e-6)
                assertEquals(shown.y, lands.y, 1e-6)
            }
            assertEquals(old.rotationRadians, new.rotationRadians, 0.0)
        }
    }

    /**
     * A reshape is the user's change: Auto follow is offered again for the new shape, and every keyframe becomes the
     * user's own, keeping none of Auto follow's values fitted to the old shape, so removing one deletes it rather than
     * restoring a framing for another box.
     */
    @Test
    fun testAReshapeIsTheUsersChange() {
        val viewModel = makeViewModel()
        assertTrue(viewModel.isAutoFollowApplied)
        val auto = unwrap(viewModel.followCrop)
        val marker = ClipEditorStage.markerRect(stage, aspectRatio = viewModel.targetAspectRatio)
        val placement = unwrap(
            ClipEditorStage.videoPlacement(
                videoSize = naturalSize,
                cropRect = unwrap(viewModel.previewOverlay?.cropRect),
                marker = marker,
            ),
        )

        viewModel.resizeCrop(
            marker = marker,
            drawn = marker.insetBy(20.0, 40.0).offsetBy(10.0, 0.0),
            previewScale = placement.pointsPerDisplayedPixel,
        )

        val reshaped = unwrap(viewModel.followCrop)
        assertFalse(viewModel.isAutoFollowApplied)
        assertFalse(reshaped.isUntouchedAutoFollow)
        assertTrue(reshaped.keyframes.all { !it.isAutoFollows })
        assertTrue(reshaped.keyframes.all { it.autoFraming == null })
        assertEquals(auto.keyframes.map { it.time }, reshaped.keyframes.map { it.time })
        val first = reshaped.keyframes[0]
        viewModel.removeKeyframe(first)
        val remaining = unwrap(viewModel.followCrop?.keyframes)
        assertEquals(auto.keyframes.drop(1).map { it.time }, remaining.map { it.time })
        assertEquals(reshaped.keyframes.drop(1), remaining)
    }

    /**
     * A handle's touch target stays inside the stage: a marker at the stage's insets has its top and bottom targets
     * slid inward, square and over their corners still, leaving the band above to the drag that closes the editor; one
     * well inside keeps its target centered.
     */
    @Test
    fun testAHandleTargetStaysInsideTheStage() {
        val side: CGFloat = 44.0
        val marker = ClipEditorStage.markerRect(stage, aspectRatio = 9.0 / 16)
        assertEquals(stage.minY + ClipEditorStage.verticalInset, marker.minY, 1e-9)
        for (corner in ClipEditorStage.Corner.entries) {
            val point = corner.point(marker)
            val target = ClipEditorStage.handleTarget(point, side = side, stage = stage)
            assertEquals("$corner", CGSize(side, side), target.size)
            assertTrue("$corner", stage.contains(target))
            assertTrue("$corner", target.contains(point))
            assertEquals("$corner", point.x, target.midX, 1e-9)
        }
        val topLeading = ClipEditorStage.handleTarget(
            ClipEditorStage.Corner.topLeading.point(marker),
            side = side,
            stage = stage,
        )
        assertEquals(stage.minY, topLeading.minY, 1e-9)
        val bottomTrailing = ClipEditorStage.handleTarget(
            ClipEditorStage.Corner.bottomTrailing.point(marker),
            side = side,
            stage = stage,
        )
        assertEquals(stage.maxY, bottomTrailing.maxY, 1e-9)

        val inside = CGPoint(stage.midX, stage.midY)
        val centered = ClipEditorStage.handleTarget(inside, side = side, stage = stage)
        assertEquals(inside.x, centered.midX, 1e-9)
        assertEquals(inside.y, centered.midY, 1e-9)
    }

    /**
     * The shape is the clip's: Auto follow, Reset follow and a trim's re-track all keep it, and the commit carries it
     * even for a clip that opened on Auto follow's crop.
     */
    @Test
    fun testTheShapeOutlivesAutoFollowResetAndTrim() {
        val viewModel = makeViewModel()
        assertNull(viewModel.result.followCrop)
        val marker = ClipEditorStage.markerRect(stage, aspectRatio = viewModel.targetAspectRatio)
        val square = CGRect(marker.minX, marker.midY - marker.width / 2, marker.width, marker.width)

        viewModel.resizeCrop(marker = marker, drawn = square, previewScale = 1.0)

        assertEquals(1.0, viewModel.targetAspectRatio, 1e-9)
        assertEquals(1.0, viewModel.result.followCrop?.aspectRatio ?: 0.0, 1e-9)
        viewModel.autoFollow()
        assertTrue(viewModel.isAutoFollowApplied)
        assertEquals(1.0, viewModel.followCrop?.aspectRatio ?: 0.0, 1e-9)
        viewModel.trimEnd(3.0)
        viewModel.finishTrim()
        assertEquals(1.0, viewModel.followCrop?.aspectRatio ?: 0.0, 1e-9)
        assertTrue("re-tracked, not left behind", viewModel.followCrop?.isUntouchedAutoFollow == true)
        viewModel.resetFollow()
        assertEquals(1.0, viewModel.followCrop?.aspectRatio ?: 0.0, 1e-9)
        assertEquals(emptyList<FollowKeyframe>(), viewModel.followCrop?.keyframes)
    }

    /** Letting go where the handle was picked up changes nothing. */
    @Test
    fun testAReshapeBackToTheSameMarkerChangesNothing() {
        val viewModel = makeViewModel(followCrop = turnedCrop())
        val before = viewModel.followCrop
        val marker = ClipEditorStage.markerRect(stage, aspectRatio = viewModel.targetAspectRatio)

        viewModel.resizeCrop(marker = marker, drawn = marker, previewScale = 0.5)

        assertEquals(before, viewModel.followCrop)
    }

    /**
     * Past the shapes allowed, the drawn rectangle gives up its longer side about its center: a TalkBack Make crop
     * wider at the widest shape changes nothing.
     */
    @Test
    fun testAReshapePastTheWidestShapeStopsThere() {
        val viewModel = makeViewModel(followCrop = turnedCrop())
        val marker = ClipEditorStage.markerRect(stage, aspectRatio = viewModel.targetAspectRatio)
        val wide = CGRect(marker.midX - 300, marker.midY - 50, 600.0, 100.0)

        viewModel.resizeCrop(marker = marker, drawn = wide, previewScale = 0.5)
        val widest = unwrap(viewModel.followCrop)
        assertEquals(ClipEditorStage.aspectRatioRange.endInclusive, widest.aspectRatio, 1e-9)

        val settled = ClipEditorStage.markerRect(stage, aspectRatio = widest.aspectRatio)
        val wider = CGRect(
            settled.midX - settled.width * 0.625,
            settled.minY,
            settled.width * 1.25,
            settled.height,
        )
        viewModel.resizeCrop(marker = settled, drawn = wider, previewScale = 0.5)
        assertEquals(widest, viewModel.followCrop)
    }

    // Corner drag

    @Test
    fun testACornerDragHoldsTheCornerAcrossFromIt() {
        val marker = ClipEditorStage.markerRect(stage, aspectRatio = 9.0 / 16.0)

        val drawn = ClipEditorStage.resizedMarker(
            marker,
            corner = ClipEditorStage.Corner.topLeading,
            translation = CGSize(30.0, 80.0),
            stage = stage,
        )

        assertEquals(marker.maxX, drawn.maxX, 1e-9)
        assertEquals(marker.maxY, drawn.maxY, 1e-9)
        assertEquals(marker.minX + 30, drawn.minX, 1e-9)
        assertEquals(marker.minY + 80, drawn.minY, 1e-9)
    }

    /**
     * The marker stays inside the stage's insets, never under `minimumMarkerSide`, and within `aspectRatioRange`,
     * however far the finger goes.
     */
    @Test
    fun testACornerDragStaysInsideTheStageAndTheShapesAllowed() {
        val available = stage.insetBy(ClipEditorStage.horizontalInset, ClipEditorStage.verticalInset)
        val marker = ClipEditorStage.markerRect(stage, aspectRatio = 9.0 / 16.0)
        val translations = listOf(
            CGSize(500.0, 500.0),
            CGSize(-900.0, 10.0),
            CGSize(10.0, -900.0),
            CGSize(-900.0, -900.0),
            CGSize(400.0, -400.0),
            CGSize(-60.0, 0.0),
        )
        for (corner in ClipEditorStage.Corner.entries) {
            for (translation in translations) {
                val drawn = ClipEditorStage.resizedMarker(
                    marker,
                    corner = corner,
                    translation = translation,
                    stage = stage,
                )
                val label = "$corner by $translation"
                assertTrue(label, available.insetBy(-1e-9, -1e-9).contains(drawn))
                assertTrue(label, drawn.width >= ClipEditorStage.minimumMarkerSide - 1e-9)
                assertTrue(label, drawn.height >= ClipEditorStage.minimumMarkerSide - 1e-9)
                assertTrue(label, drawn.width / drawn.height in ClipEditorStage.aspectRatioRange)
                assertEquals("$label held corner", corner.opposite.point(marker), corner.opposite.point(drawn))
            }
        }
    }

    @Test
    fun testAShapeOutOfRangeGivesUpItsLongerSideAboutItsCenter() {
        val wide = CGRect(0.0, 0.0, 500.0, 100.0)

        val clamped = ClipEditorStage.clampedShape(wide)

        assertEquals(200.0, clamped.width, 1e-9)
        assertEquals(100.0, clamped.height, 1e-9)
        assertEquals(wide.midX, clamped.midX, 1e-9)
        val tall = CGRect(0.0, 0.0, 100.0, 500.0)
        assertEquals(200.0, ClipEditorStage.clampedShape(tall).height, 1e-9)
        assertEquals(tall.midY, ClipEditorStage.clampedShape(tall).midY, 1e-9)
        val square = CGRect(3.0, 4.0, 100.0, 100.0)
        assertEquals(square, ClipEditorStage.clampedShape(square))
    }
}
