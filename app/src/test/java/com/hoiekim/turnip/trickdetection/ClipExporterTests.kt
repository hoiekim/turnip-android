package com.hoiekim.turnip.trickdetection

import com.hoiekim.turnip.clipeditor.ClipEditorStage
import com.hoiekim.turnip.clipeditor.CropAdjustment
import com.hoiekim.turnip.clipeditor.FollowCrop
import com.hoiekim.turnip.clipeditor.FollowFraming
import com.hoiekim.turnip.clipeditor.FollowKeyframe
import com.hoiekim.turnip.foundation.CGAffineTransform
import com.hoiekim.turnip.foundation.CGFloat
import com.hoiekim.turnip.foundation.CGPoint
import com.hoiekim.turnip.foundation.CGSize
import com.hoiekim.turnip.foundation.CMTime
import com.hoiekim.turnip.foundation.CMTimeRange
import com.hoiekim.turnip.foundation.TimeInterval
import com.hoiekim.turnip.foundation.uuidString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.util.UUID
import kotlin.math.hypot

/**
 * The exporter's pure parts: the trim, the crop transform, a follow crop's ramps, the composition they build, the
 * insert ranges, the stale-file cleanup and the error copy. Two cases that need a real export or a real movie's timing
 * (`testAnExportAtEitherExtremeShapeWritesThatShape`, `testAVariableFrameRateTakesStopsLandOnItsFrames`) are in
 * androidTest's `ClipExporterTests`. iOS's composition cases take a track from a written test movie only to hand it
 * to `makeVideoComposition`; the port's composition names no track, so they run here without a movie.
 */
class ClipExporterTests {
    private val landscape = CGSize(width = 1920.0, height = 1080.0)

    /**
     * A 90°-rotated track's preferredTransform: landscape-encoded portrait video. Encoded (0,0) is the displayed
     * top-right, so it discriminates transforms that mix up encoded and displayed space.
     */
    private val rotate90 = CGAffineTransform(a = 0.0, b = 1.0, c = -1.0, d = 0.0, tx = 1080.0, ty = 0.0)

    private fun assertPoint(point: CGPoint, expected: CGPoint, transform: CGAffineTransform) {
        val actual = point.applying(transform)
        assertEquals("x", expected.x, actual.x, 0.001)
        assertEquals("y", expected.y, actual.y, 0.001)
    }

    private fun <T> unwrap(value: T?): T {
        assertNotNull(value)
        return value!!
    }

    // trimmedRange

    @Test
    fun testTrimmedRangeClampsTheWindowToTheAssetDuration() {
        val range = ClipExporter.trimmedRange(TrickWindow(startTime = 8.0, endTime = 20.0), duration = 15.0)

        assertEquals(8.0..15.0, range)
    }

    @Test
    fun testTrimmedRangeClampsANegativeStartToZero() {
        val range = ClipExporter.trimmedRange(TrickWindow(startTime = -1.0, endTime = 5.0), duration = 60.0)

        assertEquals(0.0..5.0, range)
    }

    @Test
    fun testTrimmedRangeReturnsNilWhenNothingSurvivesTheClamp() {
        // Window entirely past the end of the video.
        assertNull(ClipExporter.trimmedRange(TrickWindow(startTime = 70.0, endTime = 75.0), duration = 60.0))
        // Empty window.
        assertNull(ClipExporter.trimmedRange(TrickWindow(startTime = 5.0, endTime = 5.0), duration = 60.0))
        // Inverted window.
        assertNull(ClipExporter.trimmedRange(TrickWindow(startTime = 10.0, endTime = 4.0), duration = 60.0))
    }

    // ClipExportTransform

    @Test
    fun testFullFrameCropWithIdentityTransformKeepsSizeAndOrientation() {
        val transform = unwrap(
            ClipExportTransform.make(
                cropRect = NormalizedRect(minX = 0f, maxX = 1f, minY = 0f, maxY = 1f),
                naturalSize = landscape,
                preferredTransform = CGAffineTransform.identity,
            ),
        )

        assertEquals(landscape, transform.renderSize)
        // Top-left of the source lands at the top-left of the render frame: the compositor's render space is
        // top-left-origin, so no Y-flip is applied.
        assertPoint(CGPoint(0.0, 0.0), CGPoint(0.0, 0.0), transform.layerTransform)
        assertPoint(CGPoint(1920.0, 1080.0), CGPoint(1920.0, 1080.0), transform.layerTransform)
        assertPoint(CGPoint(960.0, 540.0), CGPoint(960.0, 540.0), transform.layerTransform)
    }

    @Test
    fun testPartialCropTranslatesTheCropToTheRenderOrigin() {
        val transform = unwrap(
            ClipExportTransform.make(
                cropRect = NormalizedRect(minX = 0.25f, maxX = 0.75f, minY = 0.25f, maxY = 0.75f),
                naturalSize = landscape,
                preferredTransform = CGAffineTransform.identity,
            ),
        )

        // 960x540 pixels: the crop is not scaled, so the render is exactly the crop's size.
        assertEquals(CGSize(width = 960.0, height = 540.0), transform.renderSize)
        assertPoint(CGPoint(480.0, 270.0), CGPoint(0.0, 0.0), transform.layerTransform)
        assertPoint(CGPoint(1440.0, 810.0), CGPoint(960.0, 540.0), transform.layerTransform)
    }

    /**
     * A crop rect overhanging the frame (`CropRectCalculator.fittedInFrame` keeps the target ratio over fitting
     * inside): the render is the whole crop, overhang included, and the frame's content lands shifted down by the
     * overhang, so the rows above it are the black letterbox the editor's fixed marker shows there.
     */
    @Test
    fun testCropOverhangingTheFrameRendersTheWholeCropWithTheFrameOffsetInside() {
        val transform = unwrap(
            ClipExportTransform.make(
                cropRect = NormalizedRect(minX = 0.25f, maxX = 0.75f, minY = -0.25f, maxY = 1.25f),
                naturalSize = landscape,
                preferredTransform = CGAffineTransform.identity,
            ),
        )

        // 960 wide, 1.5 × 1080 = 1620 tall: 270 of overhang above and below the frame.
        assertEquals(CGSize(width = 960.0, height = 1620.0), transform.renderSize)
        assertPoint(CGPoint(480.0, 0.0), CGPoint(0.0, 270.0), transform.layerTransform)
        assertPoint(CGPoint(1440.0, 1080.0), CGPoint(960.0, 1350.0), transform.layerTransform)
    }

    @Test
    fun testRotatedTrackExportsUpright() {
        val transform = unwrap(
            ClipExportTransform.make(
                cropRect = NormalizedRect(minX = 0f, maxX = 1f, minY = 0f, maxY = 1f),
                naturalSize = landscape,
                preferredTransform = rotate90,
            ),
        )

        // The 1920x1080 landscape encoding is really a 1080x1920 portrait video.
        assertEquals(CGSize(width = 1080.0, height = 1920.0), transform.renderSize)
        // Encoded (0,0) is the displayed top-right — no flip on top of the rotation.
        assertPoint(CGPoint(0.0, 0.0), CGPoint(1080.0, 0.0), transform.layerTransform)
        assertPoint(CGPoint(1920.0, 1080.0), CGPoint(0.0, 1920.0), transform.layerTransform)
    }

    @Test
    fun testRotatedTrackSubtractsTheCropOriginInDisplayedSpace() {
        // The right half of the *displayed* (portrait) frame: cropRect is normalized in display orientation, so x in
        // [0.5, 1] is the displayed right half, not the encoded right half. A transform that subtracts the *encoded*
        // origin from displayed coordinates would land the crop's top-left at x = 1080 - 960 instead of 0, so this
        // case fails on exactly that bug.
        val transform = unwrap(
            ClipExportTransform.make(
                cropRect = NormalizedRect(minX = 0.5f, maxX = 1f, minY = 0f, maxY = 1f),
                naturalSize = landscape,
                preferredTransform = rotate90,
            ),
        )

        // Displayed size is 1080x1920; the crop is the right half: 540x1920.
        assertEquals(CGSize(width = 540.0, height = 1920.0), transform.renderSize)
        // The crop's displayed top-left (540, 0) is encoded (0, 540): it must land at the render origin, and the
        // displayed bottom-right (1080, 1920) — encoded (1920, 0) — at the render frame's far corner.
        assertPoint(CGPoint(0.0, 540.0), CGPoint(0.0, 0.0), transform.layerTransform)
        assertPoint(CGPoint(1920.0, 0.0), CGPoint(540.0, 1920.0), transform.layerTransform)
    }

    @Test
    fun testRotatedTrackCropUsesTheDisplayedSize() {
        // Athlete in the upper middle of the upright frame: display-normalized rect x in [0.25, 0.75], y in
        // [0.10, 0.60]. Denormalizing against the *encoded* size maps this to the displayed middle band instead of the
        // upper middle; the layer transform then points at the wrong region.
        val transform = unwrap(
            ClipExportTransform.make(
                cropRect = NormalizedRect(minX = 0.25f, maxX = 0.75f, minY = 0.10f, maxY = 0.60f),
                naturalSize = landscape,
                preferredTransform = rotate90,
            ),
        )

        // Displayed 1080x1920: crop is 540x960 pixels.
        assertEquals(CGSize(width = 540.0, height = 960.0), transform.renderSize)
        // The crop's displayed top-left (270, 192) is encoded (192, 810): it must land at the render origin. Under the
        // encoded-size bug this encoded point maps to (-162, -288) instead — the athlete would be cropped out.
        assertPoint(CGPoint(192.0, 810.0), CGPoint(0.0, 0.0), transform.layerTransform)
    }

    @Test
    fun testMakeReturnsNilForUnknownSourceSize() {
        assertNull(
            ClipExportTransform.make(
                cropRect = NormalizedRect(minX = 0f, maxX = 1f, minY = 0f, maxY = 1f),
                naturalSize = CGSize.zero,
                preferredTransform = CGAffineTransform.identity,
            ),
        )
    }

    @Test
    fun testMakeReturnsNilForADegenerateCropRect() {
        // A zero-width crop (e.g. every confident keypoint on one vertical line) has no frame to render into; the
        // exporter turns this into InvalidCropRect.
        assertNull(
            ClipExportTransform.make(
                cropRect = NormalizedRect(minX = 0.5f, maxX = 0.5f, minY = 0.2f, maxY = 0.8f),
                naturalSize = landscape,
                preferredTransform = CGAffineTransform.identity,
            ),
        )
    }

    @Test
    fun testRenderSizeIsRoundedUpToEvenDimensions() {
        // Float keypoint math denormalizes to fractional pixels: 838.85 wide, which round-to-nearest would take *down*
        // to 838 and round-up takes to 840. Widening is the only direction that pads rather than clips the pinned
        // crop, so the fixture is chosen to fail against a round-to-nearest implementation.
        val transform = unwrap(
            ClipExportTransform.make(
                cropRect = NormalizedRect(minX = 0f, maxX = 0.4369f, minY = 0f, maxY = 1f),
                naturalSize = landscape,
                preferredTransform = CGAffineTransform.identity,
            ),
        )

        assertEquals(CGSize(width = 840.0, height = 1080.0), transform.renderSize)
        // The crop's displayed top-left stays pinned to the render origin — the extra pixel pads the right edge rather
        // than shifting the picture.
        assertPoint(CGPoint(0.0, 0.0), CGPoint.zero, transform.layerTransform)
    }

    // A follow crop

    private val thirtieth = CMTime(1, 30)

    /** A 9:16 crop rect, the height of the 1920 × 1080 frame. */
    private val followCropRect = NormalizedRect(minX = 0.2f, maxX = 0.2f + 607.5f / 1920, minY = 0f, maxY = 1f)

    /** Keyframes at 2, 3 and 4 s, the center crossing the frame at mid-height. */
    private fun followCrop(scale: CGFloat = 1.0, rotationRadians: Double = 0.0): FollowCrop = uniform(
        scale = scale,
        rotationRadians = rotationRadians,
        keyframes = listOf(2.0 to 400.0, 3.0 to 960.0, 4.0 to 1500.0).map {
            FollowKeyframe(time = it.first, center = CGPoint(it.second, 540.0), autoCenter = CGPoint(it.second, 540.0))
        },
        restingCenter = CGPoint(960.0, 540.0),
        isAutoFollow = true,
    )

    /**
     * What a still crop on a 9:16 box centered where the follow crop's center is at [time] would render, zoomed and
     * turned about that center.
     */
    private fun boxTransform(
        crop: FollowCrop,
        time: TimeInterval,
        naturalSize: CGSize = CGSize(width = 1920.0, height = 1080.0),
    ): CGAffineTransform {
        val framing = crop.path.framing(time)
        val center = framing.center
        val box = CGSize(width = 607.5, height = 1080.0)
        val rect = NormalizedRect(
            minX = ((center.x - box.width / 2) / naturalSize.width).toFloat(),
            maxX = ((center.x + box.width / 2) / naturalSize.width).toFloat(),
            minY = ((center.y - box.height / 2) / naturalSize.height).toFloat(),
            maxY = ((center.y + box.height / 2) / naturalSize.height).toFloat(),
        )
        return unwrap(
            ClipExportTransform.make(
                cropRect = rect,
                naturalSize = naturalSize,
                preferredTransform = CGAffineTransform.identity,
                cropAdjustment = CropAdjustment(
                    scale = framing.scale,
                    rotationRadians = framing.rotationRadians,
                    offset = CGSize.zero,
                ),
            ),
        ).layerTransform
    }

    /**
     * The span's start is composition time zero. Where the center holds, one ramp covers the hold; from the last frame
     * before it moves to the first after it stops, one ramp per frame, each from what a still crop on the box at one
     * frame would draw to the next's.
     */
    @Test
    fun testAFollowCropRampsOncePerFrameWhileItMoves() {
        val crop = followCrop()
        val transform = unwrap(
            ClipExportTransform.make(
                followCrop = crop,
                cropRect = followCropRect,
                span = 1.0..5.0,
                frameDuration = thirtieth,
                naturalSize = landscape,
                preferredTransform = CGAffineTransform.identity,
            ),
        )

        assertEquals(CGSize(width = 608.0, height = 1080.0), transform.renderSize)
        // A hold, sixty frames of motion from 2 s to 4 s, a hold.
        assertEquals(62, transform.ramps.size)
        assertRange(transform.ramps[0].timeRange, start = 0.0, end = 1.0)
        assertEquals(transform.ramps[0].end, transform.ramps[0].start)
        assertRange(transform.ramps[61].timeRange, start = 3.0, end = 4.0)
        assertEquals(transform.ramps[61].end, transform.ramps[61].start)
        for ((index, ramp) in transform.ramps.withIndex()) {
            val start = ramp.timeRange.start.seconds + 1
            val end = ramp.timeRange.end.seconds + 1
            if (index in 1 until 61) {
                assertEquals(1.0 / 30, end - start, 0.002)
            }
            assertTransform(ramp.start, boxTransform(crop, start), "from $start")
            assertTransform(ramp.end, boxTransform(crop, end), "to $end")
        }
    }

    /**
     * The zoom and turn are about the moving center: wherever it is, the center lands in the middle of the output
     * frame.
     */
    @Test
    fun testAFollowCropZoomsAndTurnsAboutItsMovingCenter() {
        val crop = followCrop(scale = 2.0, rotationRadians = 0.3)
        val transform = unwrap(
            ClipExportTransform.make(
                followCrop = crop,
                cropRect = followCropRect,
                span = 1.0..5.0,
                frameDuration = thirtieth,
                naturalSize = landscape,
                preferredTransform = CGAffineTransform.identity,
            ),
        )

        for (ramp in transform.ramps) {
            val time = ramp.timeRange.start.seconds + 1
            val center = crop.path.center(time)
            assertPoint(center, CGPoint(607.5 / 2, 540.0), ramp.start)
        }
    }

    /** A trimmed clip's ramps start and end at its own ends, on the composition's frame grid. */
    @Test
    fun testAFollowCropCutsItsRampsAtTheSpansEnds() {
        val crop = followCrop()
        val transform = unwrap(
            ClipExportTransform.make(
                followCrop = crop,
                cropRect = followCropRect,
                span = 2.5..3.5,
                frameDuration = thirtieth,
                naturalSize = landscape,
                preferredTransform = CGAffineTransform.identity,
            ),
        )

        assertEquals(30, transform.ramps.size)
        assertRange(transform.ramps[0].timeRange, start = 0.0, end = 1.0 / 30)
        assertRange(transform.ramps[29].timeRange, start = 29.0 / 30, end = 1.0)
        assertTransform(transform.layerTransform, boxTransform(crop, 2.5), "at the start")
        assertTransform(transform.ramps[29].end, boxTransform(crop, 3.5), "at the end")
    }

    /**
     * A follow crop zoomed out past its box, as Auto follow's is around a trick done in place, renders larger than the
     * box by as much, so its widest framing keeps the source's pixels: twice the 607.5 × 1080 box at half zoom. Past a
     * 4K frame it stops there.
     */
    @Test
    fun testAFollowCropZoomedOutRendersAtTheSourcesDetail() {
        val half = followCrop(scale = 0.5)
        val transform = unwrap(
            ClipExportTransform.make(
                followCrop = half,
                cropRect = followCropRect,
                span = 1.0..5.0,
                frameDuration = thirtieth,
                naturalSize = landscape,
                preferredTransform = CGAffineTransform.identity,
            ),
        )

        assertEquals(CGSize(width = 1216.0, height = 2160.0), transform.renderSize)
        assertTransform(
            transform.layerTransform,
            boxTransform(half, 1.0).concatenating(CGAffineTransform.scale(2.0, 2.0)),
            "at the start",
        )

        val quarter = unwrap(
            ClipExportTransform.make(
                followCrop = followCrop(scale = 0.25),
                cropRect = followCropRect,
                span = 1.0..5.0,
                frameDuration = thirtieth,
                naturalSize = landscape,
                preferredTransform = CGAffineTransform.identity,
            ),
        )
        assertEquals(CGSize(width = 2160.0, height = 3840.0), quarter.renderSize)
    }

    /**
     * A follow crop reshaped in the editor renders at the clip's crop rect grown to its own shape, even on both sides,
     * with the moving center in the middle of the output.
     */
    @Test
    fun testAFollowCropRendersAtItsOwnShape() {
        val fullFrame = NormalizedRect(minX = 0f, maxX = 1f, minY = 0f, maxY = 1f)
        val expected = listOf(
            ClipEditorStage.aspectRatioRange.start to CGSize(width = 1920.0, height = 3840.0),
            1.0 to CGSize(width = 1920.0, height = 1920.0),
            ClipEditorStage.aspectRatioRange.endInclusive to CGSize(width = 2160.0, height = 1080.0),
        )
        for ((ratio, size) in expected) {
            val crop = followCrop(scale = 2.5).copy(aspectRatio = ratio)
            val transform = unwrap(
                ClipExportTransform.make(
                    followCrop = crop,
                    cropRect = fullFrame,
                    span = 1.0..5.0,
                    frameDuration = thirtieth,
                    naturalSize = landscape,
                    preferredTransform = CGAffineTransform.identity,
                ),
            )

            assertEquals("$ratio", size, transform.renderSize)
            assertEquals(0, transform.renderSize.width.toInt() % 2)
            assertEquals(0, transform.renderSize.height.toInt() % 2)
            for (ramp in transform.ramps) {
                val time = ramp.timeRange.start.seconds + 1
                assertPoint(crop.path.center(time), CGPoint(size.width / 2, size.height / 2), ramp.start)
            }
        }
    }

    /**
     * A framing zoomed out to the whole frame, as Reset follow sets on a clip added by hand, draws the source at its
     * own size: the box isn't shrunk to the source frame, which would draw the picture smaller than the source.
     */
    @Test
    fun testAZoomedOutFramingDrawsTheSourceAtItsOwnSize() {
        val fullFrame = NormalizedRect(minX = 0f, maxX = 1f, minY = 0f, maxY = 1f)
        val cases = listOf(
            9.0 / 16 to CGSize(width = 1920.0, height = 3414.0),
            1.0 to CGSize(width = 1920.0, height = 1920.0),
        )
        for ((ratio, size) in cases) {
            val crop = followCrop().copy(aspectRatio = ratio)
            val transform = unwrap(
                ClipExportTransform.make(
                    followCrop = crop,
                    cropRect = fullFrame,
                    span = 1.0..5.0,
                    frameDuration = thirtieth,
                    naturalSize = landscape,
                    preferredTransform = CGAffineTransform.identity,
                ),
            )

            assertEquals("$ratio", size, transform.renderSize)
            val drawn = transform.layerTransform
            assertEquals("$ratio", 1.0, hypot(drawn.a, drawn.b), 1e-9)
        }
    }

    /**
     * On a 4K portrait take, recorded on its side as a phone writes it, no shape renders past a 4K frame of its own
     * orientation, whether the clip's crop rect is the whole frame or a detected 9:16 rect, 1215 × 2160; one that fits
     * keeps its size.
     */
    @Test
    fun testAFollowCropNeverRendersPastA4KFrame() {
        val encoded = CGSize(width = 3840.0, height = 2160.0)
        val sideways = CGAffineTransform(a = 0.0, b = 1.0, c = -1.0, d = 0.0, tx = 2160.0, ty = 0.0)
        val fullFrame = NormalizedRect(minX = 0f, maxX = 1f, minY = 0f, maxY = 1f)
        val detected = NormalizedRect(minX = 0.21875f, maxX = 0.78125f, minY = 0.21875f, maxY = 0.78125f)

        data class Case(val rect: NormalizedRect, val ratio: CGFloat, val size: CGSize)
        val expected = listOf(
            Case(rect = fullFrame, ratio = 9.0 / 16, size = CGSize(width = 2160.0, height = 3840.0)),
            Case(
                rect = fullFrame,
                ratio = ClipEditorStage.aspectRatioRange.start,
                size = CGSize(width = 1920.0, height = 3840.0),
            ),
            Case(rect = fullFrame, ratio = 1.0, size = CGSize(width = 2160.0, height = 2160.0)),
            Case(
                rect = fullFrame,
                ratio = ClipEditorStage.aspectRatioRange.endInclusive,
                size = CGSize(width = 3840.0, height = 1920.0),
            ),
            Case(
                rect = detected,
                ratio = ClipEditorStage.aspectRatioRange.endInclusive,
                size = CGSize(width = 3840.0, height = 1920.0),
            ),
            Case(rect = detected, ratio = 1.0, size = CGSize(width = 2160.0, height = 2160.0)),
        )
        for (expectation in expected) {
            val crop = followCrop(scale = 2.5).copy(aspectRatio = expectation.ratio)
            val transform = unwrap(
                ClipExportTransform.make(
                    followCrop = crop,
                    cropRect = expectation.rect,
                    span = 1.0..5.0,
                    frameDuration = thirtieth,
                    naturalSize = encoded,
                    preferredTransform = sideways,
                ),
            )

            assertEquals("${expectation.ratio} of ${expectation.rect}", expectation.size, transform.renderSize)
        }
    }

    /**
     * A box scaled down to the 4K ceiling lands on it exactly: at 33:61 on a full-frame 4K landscape take the scaled
     * height comes out a hair over 3,840 in floating point, which rounding up to even would make 3,842.
     */
    @Test
    fun testAShapeScaledToTheCeilingStopsAtIt() {
        val crop = followCrop(scale = 2.5).copy(aspectRatio = 33.0 / 61)
        val transform = unwrap(
            ClipExportTransform.make(
                followCrop = crop,
                cropRect = NormalizedRect(minX = 0f, maxX = 1f, minY = 0f, maxY = 1f),
                span = 1.0..5.0,
                frameDuration = thirtieth,
                naturalSize = CGSize(width = 3840.0, height = 2160.0),
                preferredTransform = CGAffineTransform.identity,
            ),
        )

        assertEquals(CGSize(width = 2078.0, height = 3840.0), transform.renderSize)
    }

    @Test
    fun testAFollowCropIsNilForAnUnknownSourceSize() {
        assertNull(
            ClipExportTransform.make(
                followCrop = followCrop(),
                cropRect = followCropRect,
                span = 1.0..5.0,
                frameDuration = thirtieth,
                naturalSize = CGSize.zero,
                preferredTransform = CGAffineTransform.identity,
            ),
        )
    }

    @Test
    fun testAnExportWithoutAFollowCropKeepsTheStaticCrop() {
        val still = unwrap(
            ClipExportTransform.make(
                cropRect = NormalizedRect(minX = 0.2f, maxX = 0.4f, minY = 0f, maxY = 1f),
                naturalSize = landscape,
                preferredTransform = CGAffineTransform.identity,
            ),
        )
        val spec = ClipSpec(
            window = TrickWindow(startTime = 1.0, endTime = 5.0),
            cropRect = NormalizedRect(minX = 0.2f, maxX = 0.4f, minY = 0f, maxY = 1f),
        )

        val transform = ClipExporter.renderTransform(
            spec = spec,
            staticTransform = still,
            videoRange = secondsRange(1.0, 5.0),
            frameRate = 30f,
            minFrameDuration = CMTime.invalid,
            naturalSize = landscape,
            preferredTransform = CGAffineTransform.identity,
        )

        assertEquals(still.layerTransform, transform.layerTransform)
        assertTrue(transform.ramps.isEmpty())
    }

    /**
     * The trimmed composition starts where the trimmed video range does, which is where the ramps have to be timed
     * from — not the trick window's own start.
     */
    @Test
    fun testAnExportWithAFollowCropTimesItsRampsFromTheTrimmedVideoRange() {
        val still = unwrap(
            ClipExportTransform.make(
                cropRect = followCropRect,
                naturalSize = landscape,
                preferredTransform = CGAffineTransform.identity,
            ),
        )
        val crop = followCrop()
        val spec = ClipSpec(
            window = TrickWindow(startTime = 1.0, endTime = 5.0),
            cropRect = followCropRect,
            followCrop = crop,
        )

        val transform = ClipExporter.renderTransform(
            spec = spec,
            staticTransform = still,
            videoRange = secondsRange(1.5, 4.5),
            frameRate = 30f,
            minFrameDuration = CMTime.invalid,
            naturalSize = landscape,
            preferredTransform = CGAffineTransform.identity,
        )

        assertRange(transform.ramps[0].timeRange, start = 0.0, end = 0.5)
        assertTransform(transform.layerTransform, boxTransform(crop, 1.5), "at the start")
        assertRange(transform.ramps[transform.ramps.size - 1].timeRange, start = 2.5, end = 3.0)
    }

    private fun assertTransform(actual: CGAffineTransform, expected: CGAffineTransform, message: String) {
        val pairs = listOf(
            actual.a to expected.a,
            actual.b to expected.b,
            actual.c to expected.c,
            actual.d to expected.d,
            actual.tx to expected.tx,
            actual.ty to expected.ty,
        )
        for ((lhs, rhs) in pairs) {
            assertEquals(message, rhs, lhs, 0.01)
        }
    }

    /**
     * The ramps have to reach the composition: a composition that dropped them would still render at the right size
     * and hold the first frame's crop for the whole clip.
     */
    @Test
    fun testTheVideoCompositionCarriesEachRamp() {
        val transform = unwrap(
            ClipExportTransform.make(
                followCrop = uniform(
                    scale = 1.0,
                    rotationRadians = 0.0,
                    keyframes = listOf(
                        FollowKeyframe(time = 2.0, center = CGPoint(16.0, 18.0)),
                        FollowKeyframe(time = 4.0, center = CGPoint(48.0, 18.0)),
                    ),
                    restingCenter = CGPoint(32.0, 18.0),
                    isAutoFollow = false,
                ),
                cropRect = NormalizedRect(minX = 0.3f, maxX = 0.3f + 20.25f / 64, minY = 0f, maxY = 1f),
                span = 1.0..5.0,
                frameDuration = thirtieth,
                naturalSize = CGSize(width = 64.0, height = 36.0),
                preferredTransform = CGAffineTransform.identity,
            ),
        )

        val composition = transform.makeVideoComposition(
            duration = CMTime.of(4.0, 600),
            frameRate = 30f,
            minFrameDuration = CMTime.invalid,
        )

        for (expected in transform.ramps) {
            val duration = expected.timeRange.duration
            val midpoint = expected.timeRange.start + CMTime(duration.value, duration.timescale * 2)
            val ramp = composition.getTransformRamp(midpoint)
            assertNotNull(ramp)
            assertEquals(expected.start, ramp!!.start)
            assertEquals(expected.end, ramp.end)
            assertEquals(expected.timeRange, ramp.timeRange)
        }
    }

    /**
     * Keyframes whose zoom and turn change from one to the next, so a frame drawn partway through a ramp would be
     * sheared rather than merely a little off.
     */
    private fun zoomingAndTurningCrop(): FollowCrop = FollowCrop(
        keyframes = listOf(
            FollowKeyframe(time = 2.0, center = CGPoint(400.0, 540.0), scale = 1.0, rotationRadians = 0.0),
            FollowKeyframe(time = 3.0, center = CGPoint(960.0, 540.0), scale = 2.0, rotationRadians = 0.3),
            FollowKeyframe(time = 4.0, center = CGPoint(1500.0, 540.0), scale = 1.2, rotationRadians = -0.2),
        ),
        resting = FollowFraming(center = CGPoint(960.0, 540.0), scale = 1.0, rotationRadians = 0.0),
        isAutoFollow = false,
    )

    /**
     * The export's frame grid and its moving crop's stops agree for every kind of take: an even 30 fps one, an NTSC
     * 29.97 fps one, a variable-frame-rate one whose shortest frame is shorter than its nominal rate's, and one with no
     * usable timing at all (the export's 30 fps fallback).
     */
    @Test
    fun testAFollowCropsStopsLandOnTheCompositionsFrames() {
        val still = unwrap(
            ClipExportTransform.make(
                cropRect = followCropRect,
                naturalSize = landscape,
                preferredTransform = CGAffineTransform.identity,
            ),
        )
        val spec = ClipSpec(
            window = TrickWindow(startTime = 1.0, endTime = 5.0),
            cropRect = followCropRect,
            followCrop = zoomingAndTurningCrop(),
        )
        val videoRange = secondsRange(1.5, 4.5)

        data class Timing(val name: String, val nominal: Float, val minFrameDuration: CMTime)
        val timings = listOf(
            Timing(name = "30 fps", nominal = 30f, minFrameDuration = CMTime(1, 30)),
            Timing(name = "29.97 fps", nominal = 29.97f, minFrameDuration = CMTime(1001, 30000)),
            Timing(name = "variable", nominal = 29.6f, minFrameDuration = CMTime(1, 60)),
            Timing(name = "nominal only", nominal = 24f, minFrameDuration = CMTime.invalid),
            Timing(name = "no timing", nominal = 0f, minFrameDuration = CMTime.invalid),
        )
        for (timing in timings) {
            val frameRate = ClipExporter.exportFrameRate(
                nominalFrameRate = timing.nominal,
                minFrameDuration = timing.minFrameDuration,
            )
            val transform = ClipExporter.renderTransform(
                spec = spec,
                staticTransform = still,
                videoRange = videoRange,
                frameRate = frameRate,
                minFrameDuration = timing.minFrameDuration,
                naturalSize = landscape,
                preferredTransform = CGAffineTransform.identity,
            )
            val composition = transform.makeVideoComposition(
                duration = videoRange.duration,
                frameRate = frameRate,
                minFrameDuration = timing.minFrameDuration,
            )
            assertEveryFrameLandsOnAStop(composition, videoRange.duration, timing.name)
        }
    }

    /**
     * The grid derivation the exporter shares with the sampler rejects a rate that rounds to a zero timescale instead
     * of assigning a non-numeric frameDuration: a 0.3 fps nominal rate with no usable minFrameDuration throws.
     */
    @Test
    fun testVideoCompositionThrowsForSubHalfFpsRateWithNoMinFrameDuration() {
        val transform = unwrap(
            ClipExportTransform.make(
                cropRect = NormalizedRect(minX = 0f, maxX = 1f, minY = 0f, maxY = 1f),
                naturalSize = CGSize(width = 64.0, height = 36.0),
                preferredTransform = CGAffineTransform.identity,
            ),
        )

        try {
            transform.makeVideoComposition(
                duration = CMTime.of(1.0, 600),
                frameRate = 0.3f,
                minFrameDuration = CMTime.invalid,
            )
            fail("expected an error")
        } catch (_: Exception) {
            // The derivation's own error; callers map it onto theirs.
        }
    }

    /**
     * The exact per-track spacing wins over the nominal average: a variable-rate source keeps its own grid instead of
     * dropping or duplicating frames to the nominal rate's grid.
     */
    @Test
    fun testVideoCompositionPrefersMinFrameDurationOverNominalRate() {
        val transform = unwrap(
            ClipExportTransform.make(
                cropRect = NormalizedRect(minX = 0f, maxX = 1f, minY = 0f, maxY = 1f),
                naturalSize = CGSize(width = 64.0, height = 36.0),
                preferredTransform = CGAffineTransform.identity,
            ),
        )

        val composition = transform.makeVideoComposition(
            duration = CMTime.of(1.0, 600),
            frameRate = 30f,
            minFrameDuration = CMTime(1, 48),
        )
        assertEquals(CMTime(1, 48), composition.frameDuration)
    }

    // insertRanges

    /** Builds a CMTimeRange from seconds; the export path uses timescale 600. */
    private fun secondsRange(start: TimeInterval, end: TimeInterval): CMTimeRange =
        CMTimeRange.fromStartEnd(CMTime.of(start, 600), CMTime.of(end, 600))

    private fun assertRange(range: CMTimeRange, start: TimeInterval, end: TimeInterval) {
        assertEquals("start", start, range.start.seconds, 0.0001)
        assertEquals("end", end, range.end.seconds, 0.0001)
    }

    @Test
    fun testInsertRangesOffsetsAudioToTheVideoStart() {
        // Capture ramp-up: the audio track starts 20 ms after the video track. Starting both tracks at zero would pin
        // that 20 ms offset into the whole clip, so the audio must land at its offset from the video range's start
        // instead.
        val ranges = unwrap(
            ClipExporter.insertRanges(
                trim = secondsRange(0.0, 2.0),
                videoTrack = secondsRange(0.0, 10.0),
                audioTrack = secondsRange(0.02, 10.0),
            ),
        )

        assertRange(ranges.video, start = 0.0, end = 2.0)
        assertRange(ranges.audio, start = 0.02, end = 2.0)
        // The audio's composition-time origin: a source sample at 0.02 lands at 0.02 while the video's 0.0 lands at
        // 0.0, so the board-pop stays on its frame.
        assertEquals(0.02, ranges.audioOffset.seconds, 0.0001)
    }

    @Test
    fun testInsertRangesReturnsNilWhenTheTrimHoldsNoVideo() {
        // A window inside the asset's duration but past the last video sample: the audio track runs on, so
        // intersecting with the trim alone would accept it. The empty video range is deterministic in (window,
        // asset) — the caller reports InvalidTimeRange (skip the clip), not the retryable ExportFailed.
        assertNull(
            ClipExporter.insertRanges(
                trim = secondsRange(20.0, 25.0),
                videoTrack = secondsRange(0.0, 10.0),
                audioTrack = secondsRange(0.0, 30.0),
            ),
        )
    }

    @Test
    fun testInsertRangesClampsAudioToTheVideoRange() {
        // The audio track outruns the video track: without the subordinate intersection the composition would end
        // with two seconds of audio and no picture.
        val ranges = unwrap(
            ClipExporter.insertRanges(
                trim = secondsRange(0.0, 10.0),
                videoTrack = secondsRange(0.0, 8.0),
                audioTrack = secondsRange(0.0, 10.0),
            ),
        )

        assertRange(ranges.video, start = 0.0, end = 8.0)
        assertRange(ranges.audio, start = 0.0, end = 8.0)
        assertEquals(0.0, ranges.audioOffset.seconds, 0.0001)
    }

    @Test
    fun testInsertRangesWithNoAudioTrackExportsSilent() {
        val ranges = unwrap(
            ClipExporter.insertRanges(
                trim = secondsRange(0.0, 2.0),
                videoTrack = secondsRange(0.0, 10.0),
                audioTrack = null,
            ),
        )

        assertRange(ranges.video, start = 0.0, end = 2.0)
        assertEquals(0.0, ranges.audio.duration.seconds, 0.0001)
    }

    @Test
    fun testInsertRangesReturnsNilWhenTheTrimMissesTheVideoTrack() {
        assertNull(
            ClipExporter.insertRanges(
                trim = secondsRange(0.0, 2.0),
                videoTrack = secondsRange(5.0, 10.0),
                audioTrack = secondsRange(0.0, 10.0),
            ),
        )
    }

    // removeExistingFile

    @Test
    fun testRemoveExistingFileDeletesAStaleOutput() {
        val url = File(System.getProperty("java.io.tmpdir"), "${UUID.randomUUID().uuidString}.mp4")
        url.writeText("partial")
        assertTrue(url.exists())

        ClipExporter.removeExistingFile(url)

        assertFalse(url.exists())
    }

    @Test
    fun testRemoveExistingFileToleratesAMissingFile() {
        val url = File(System.getProperty("java.io.tmpdir"), "${UUID.randomUUID().uuidString}.mp4")

        // Must not throw: the first export to a fresh filename hits this path.
        ClipExporter.removeExistingFile(url)
    }

    // ClipExportError messages

    /**
     * Every case carries its own human-readable message, asserted through `message` — the exact path the save-flow
     * adapters use to flatten these errors (`ClipSaveError.ExportFailed(reason = error.message)`).
     */
    @Test
    fun testEachExportErrorCarriesItsOwnMessage() {
        assertEquals("This video has no video track to export.", ClipExportError.NoVideoTrack.message)
        assertEquals(
            "This clip's time window is outside the video, so it couldn't be exported.",
            ClipExportError.InvalidTimeRange(window = TrickWindow(startTime = 70.0, endTime = 75.0)).message,
        )
        assertEquals(
            "This clip's crop area is invalid, so it couldn't be exported.",
            ClipExportError.InvalidCropRect(window = TrickWindow(startTime = 8.0, endTime = 20.0)).message,
        )
        assertEquals(
            "Couldn't export this clip. (could not create an export session)",
            ClipExportError.ExportFailed(reason = "could not create an export session").message,
        )
        assertEquals("The export was cancelled.", ClipExportError.Cancelled.message)
    }

    companion object {
        /**
         * A crop whose keyframes and resting framing all hold one zoom and one turn. A keyframe given an `autoCenter`
         * is Auto follow's in all three, so it starts hollow. The clip editor part's `FollowCrop.uniform` test helper,
         * copied so this file compiles without that part.
         */
        fun uniform(
            scale: CGFloat = 1.0,
            rotationRadians: Double = 0.0,
            keyframes: List<FollowKeyframe>,
            restingCenter: CGPoint,
            isAutoFollow: Boolean,
        ): FollowCrop = FollowCrop(
            keyframes = keyframes.map { keyframe ->
                val held = keyframe.copy(scale = scale, rotationRadians = rotationRadians)
                if (held.autoCenter != null) {
                    held.copy(autoScale = scale, autoRotationRadians = rotationRadians)
                } else {
                    held
                }
            },
            resting = FollowFraming(center = restingCenter, scale = scale, rotationRadians = rotationRadians),
            isAutoFollow = isAutoFollow,
        )

        /**
         * Every frame the composition renders, on its own frame grid, lands exactly on one of the moving crop's stops:
         * at a ramp's end points, or inside a hold whose two ends are the same. The grid comes from the track's
         * `minFrameDuration` when it has one and from the nominal rate otherwise, and the stops have to come from the
         * same place.
         */
        fun assertEveryFrameLandsOnAStop(composition: ClipVideoComposition, duration: CMTime, message: String) {
            var movingFrames = 0
            var index = 0
            while (true) {
                val time = composition.frameDuration * index
                if (time >= duration) break
                val ramp = composition.getTransformRamp(time)
                assertNotNull("$message: no ramp at ${time.seconds}", ramp)
                val range = ramp!!.timeRange
                val onAnEnd = range.start == time || range.end == time
                if (ramp.start != ramp.end) {
                    movingFrames += 1
                    assertTrue(
                        "$message: the frame at ${time.seconds} s falls inside the ramp ${range.start.seconds}" +
                            "–${range.end.seconds} s",
                        onAnEnd,
                    )
                }
                index += 1
            }
            assertTrue("$message: the crop never moved", movingFrames > 10)
        }
    }
}
