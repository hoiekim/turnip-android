package com.hoiekim.turnip.pose

import com.hoiekim.turnip.foundation.CGAffineTransform
import com.hoiekim.turnip.foundation.CGPoint
import com.hoiekim.turnip.foundation.CGRect
import com.hoiekim.turnip.foundation.CGSize
import com.hoiekim.turnip.livepose.LivePoseKeypointRotation
import com.hoiekim.turnip.trickdetection.NormalizedRect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import kotlin.math.max

/**
 * One BGRA pixel's channels. Field names spell the channels out: single-letter `b`/`g`/`r` would trip
 * identifier_name.
 */
private data class Pixel(
    val blue: Int,
    val green: Int,
    val red: Int,
)

class FramePreprocessorTests {
    /** `LivePoseKeypointRotation` is the livepose part's; the corner-agreement test waits for it. */
    @get:Rule
    val pendingStubs = PendingStubRule()

    // Input size

    /**
     * A portrait iPhone frame keeps its aspect: 384 tall, and 216 wide rounded up to 224, the next multiple of 32.
     */
    @Test
    fun testFittingAPortraitFrameRoundsTheShortSideUpToAMultipleOf32() {
        val preprocessor = FramePreprocessor(frameSize = CGSize(1080.0, 1920.0), longSide = 384)

        assertEquals(224, preprocessor.targetWidth)
        assertEquals(384, preprocessor.targetHeight)
    }

    /**
     * Up, not to the nearer multiple: 700/1000 of 384 is 269, 8.4 multiples of 32, so the short side is 288 and the
     * frame keeps every row rather than losing 13 of them to 256.
     */
    @Test
    fun testFittingRoundsUpWhenTheNearerMultipleIsBelow() {
        val preprocessor = FramePreprocessor(frameSize = CGSize(1000.0, 700.0), longSide = 384)

        assertEquals(384, preprocessor.targetWidth)
        assertEquals(288, preprocessor.targetHeight)
    }

    @Test
    fun testFittingALandscapeFramePutsTheLongSideAcross() {
        val preprocessor = FramePreprocessor(frameSize = CGSize(1920.0, 1080.0), longSide = 384)

        assertEquals(384, preprocessor.targetWidth)
        assertEquals(224, preprocessor.targetHeight)
    }

    @Test
    fun testFittingASquareFrameIsSquare() {
        val preprocessor = FramePreprocessor(frameSize = CGSize(1080.0, 1080.0), longSide = 384)

        assertEquals(384, preprocessor.targetWidth)
        assertEquals(384, preprocessor.targetHeight)
    }

    /** A short side already on the grid stays where it is rather than growing a row of padding. */
    @Test
    fun testFittingAShortSideAlreadyOnTheGridKeepsIt() {
        val preprocessor = FramePreprocessor(frameSize = CGSize(1024.0, 512.0), longSide = 256)

        assertEquals(256, preprocessor.targetWidth)
        assertEquals(128, preprocessor.targetHeight)
    }

    /** A sliver of a frame still gets one row of the grid, not a zero-size input. */
    @Test
    fun testFittingAVeryWideFrameKeepsAtLeastOneMultiple() {
        val preprocessor = FramePreprocessor(frameSize = CGSize(4000.0, 10.0), longSide = 384)

        assertEquals(384, preprocessor.targetWidth)
        assertEquals(32, preprocessor.targetHeight)
    }

    @Test
    fun testFittingADegenerateFrameFallsBackToASquare() {
        val preprocessor = FramePreprocessor(frameSize = CGSize.zero, longSide = 384)

        assertEquals(384, preprocessor.targetWidth)
        assertEquals(384, preprocessor.targetHeight)
    }

    // Geometry

    @Test
    fun testLetterboxMapsASquareSourceOntoTheInputSquare() {
        val preprocessor = FramePreprocessor(targetWidth = 256, targetHeight = 256)
        val extent = CGRect(0.0, 0.0, 512.0, 512.0)

        val (transform, mapping) = preprocessor.letterboxGeometry(extent = extent)

        assertEquals(0.5, transform.a, 0.0001)
        assertEquals(0.5, transform.d, 0.0001)
        assertEquals(0.0, mapping.offsetX, 0.0001)
        assertEquals(0.0, mapping.offsetY, 0.0001)
        assertEquals(256.0, extent.applying(transform).width, 0.0001)
        assertEquals(256.0, extent.applying(transform).height, 0.0001)
    }

    /** The letterbox fit: the longer side fills the input, the shorter side is centered with zeroed padding. */
    @Test
    fun testLetterboxFitsANonSquareSourceInsideTheInputSquare() {
        val preprocessor = FramePreprocessor(targetWidth = 256, targetHeight = 256)

        for (size in listOf(CGSize(1920.0, 1080.0), CGSize(1080.0, 1920.0))) {
            val extent = CGRect(CGPoint.zero, size)
            val scaled = extent.applying(preprocessor.letterboxGeometry(extent = extent).transform)

            assertTrue("$size overflows the input square", scaled.width <= 256.0001)
            assertTrue("$size overflows the input square", scaled.height <= 256.0001)
            assertEquals("$size underfills it", 256.0, max(scaled.width, scaled.height), 0.0001)
        }
    }

    @Test
    fun testLetterboxCentersLandscapeAndPortraitFrames() {
        val preprocessor = FramePreprocessor(targetWidth = 256, targetHeight = 256)

        // 1920x1080: uniform scale is 256/1920, so the frame is 256x144 and the 112 leftover pixels split evenly
        // above and below.
        val landscape = preprocessor.letterboxGeometry(extent = CGRect(0.0, 0.0, 1920.0, 1080.0))
        assertEquals(256.0 / 1920.0, landscape.mapping.scale, 0.0001)
        assertEquals(0.0, landscape.mapping.offsetX, 0.0001)
        assertEquals(56.0, landscape.mapping.offsetY, 0.0001)
        val placedLandscape = CGRect(0.0, 0.0, 1920.0, 1080.0).applying(landscape.transform)
        assertEquals(0.0, placedLandscape.origin.x, 0.0001)
        assertEquals(56.0, placedLandscape.origin.y, 0.0001)
        assertEquals(256.0, placedLandscape.width, 0.0001)
        assertEquals(144.0, placedLandscape.height, 0.0001)

        // 1080x1920: the inverse — padding on the sides instead of top and bottom.
        val portrait = preprocessor.letterboxGeometry(extent = CGRect(0.0, 0.0, 1080.0, 1920.0))
        assertEquals(256.0 / 1920.0, portrait.mapping.scale, 0.0001)
        assertEquals(56.0, portrait.mapping.offsetX, 0.0001)
        assertEquals(0.0, portrait.mapping.offsetY, 0.0001)
    }

    /**
     * Keypoints come back in normalized input coordinates; the recorded (scale, offsetX, offsetY) must invert them
     * exactly, since the crop-rect and empirical-baseline work depends on it.
     */
    @Test
    fun testLetterboxMappingInvertsNormalizedKeypoints() {
        val preprocessor = FramePreprocessor(targetWidth = 256, targetHeight = 256)
        val mapping = preprocessor.letterboxGeometry(extent = CGRect(0.0, 0.0, 1920.0, 1080.0)).mapping

        // Center of the input square is the center of the source frame.
        val center = mapping.sourcePoint(normalizedX = 0.5, normalizedY = 0.5)
        assertEquals(960.0, center.x, 0.0001)
        assertEquals(540.0, center.y, 0.0001)

        // The scaled frame occupies x in [0, 256], y in [56, 200] — the pad boundary maps back to the frame edges,
        // not into the padding.
        val topLeft = mapping.sourcePoint(normalizedX = 0.0, normalizedY = 56.0 / 256.0)
        assertEquals(0.0, topLeft.x, 0.0001)
        assertEquals(0.0, topLeft.y, 0.0001)
        val bottomRight = mapping.sourcePoint(normalizedX = 1.0, normalizedY = 200.0 / 256.0)
        assertEquals(1920.0, bottomRight.x, 0.0001)
        assertEquals(1080.0, bottomRight.y, 0.0001)
    }

    /**
     * A zero-extent source would divide by zero and produce an infinite scale that silently emits nothing
     * downstream, so the geometry refuses it up front instead of shipping bad geometry.
     */
    @Test
    fun testLetterboxRejectsADegenerateExtent() {
        val preprocessor = FramePreprocessor(targetWidth = 256, targetHeight = 256)

        assertThrows(PoseError::class.java) { preprocessor.letterboxGeometry(extent = CGRect.zero) }
        assertThrows(PoseError::class.java) {
            preprocessor.letterboxGeometry(extent = CGRect(0.0, 0.0, 640.0, 0.0))
        }
    }

    /**
     * `frameNormalized(keypoints)` must restore the frame fractions the downstream consumers read: on a 1080x1920
     * portrait source in a 256x256 input the padded x axis reports `0.5625 f + 0.21875`, but `CropRectCalculator`
     * and `MotionSignalBuilder` assume frame fractions — so the mapping is inverted and divided by the recorded
     * source extent before keypoints enter `PoseFrameResult`. The extent rides on the mapping rather than arriving
     * as a second parameter, so no caller can invert against a size the geometry was not computed from.
     */
    @Test
    fun testFrameNormalizedKeypointsInvertTheLetterbox() {
        val mapping = LetterboxMapping(
            scale = 256.0 / 1920.0,
            offsetX = 56.0,
            offsetY = 0.0,
            inputSize = CGSize(256.0, 256.0),
            sourceExtent = CGRect(0.0, 0.0, 1080.0, 1920.0),
        )

        // The input square's center is the source frame's center.
        val center = mapping.frameNormalized(
            keypoints = listOf(PoseKeypoint(name = "nose", y = 0.5f, x = 0.5f, confidence = 0.9f)),
        )
        assertEquals(1, center.size)
        assertEquals(0.5f, center[0].x, 0.0001f)
        assertEquals(0.5f, center[0].y, 0.0001f)
        assertEquals("nose", center[0].name)
        assertEquals(0.9f, center[0].confidence, 0.0001f)

        // A frame fraction round-trips through the forward and inverse maps.
        val inputX = ((270.0 * (256.0 / 1920.0) + 56.0) / 256.0).toFloat()
        val inputY = ((960.0 * (256.0 / 1920.0)) / 256.0).toFloat()
        val roundTripped = mapping.frameNormalized(
            keypoints = listOf(PoseKeypoint(name = "nose", y = inputY, x = inputX, confidence = 0.9f)),
        )
        assertEquals(0.25f, roundTripped[0].x, 0.0001f)
        assertEquals(0.5f, roundTripped[0].y, 0.0001f)

        // A keypoint the model places in the letterbox pad maps outside [0, 1] — off-frame is reported honestly
        // rather than clamped. x = 0.10 sits in the 56-pixel left pad and reads -0.2111 of the 1080-wide frame;
        // x = 0.95 sits in the right pad and reads 1.30.
        val padLeft = mapping.frameNormalized(
            keypoints = listOf(PoseKeypoint(name = "nose", y = 0.5f, x = 0.10f, confidence = 0.9f)),
        )
        assertEquals(-0.2111f, padLeft[0].x, 0.0001f)
        assertEquals(0.5f, padLeft[0].y, 0.0001f)
        val padRight = mapping.frameNormalized(
            keypoints = listOf(PoseKeypoint(name = "nose", y = 0.5f, x = 0.95f, confidence = 0.9f)),
        )
        assertEquals(1.30f, padRight[0].x, 0.0001f)
        assertEquals(0.5f, padRight[0].y, 0.0001f)
    }

    /**
     * A person's box is made of input-normalized points like their keypoints, so it inverts through the same
     * letterbox: a box drawn in the pad region of a portrait frame's input lands outside [0, 1] on x, and the score
     * passes through.
     */
    @Test
    fun testFrameNormalizedPersonInvertsTheBoxLikeTheKeypoints() {
        val mapping = LetterboxMapping(
            scale = 256.0 / 1920.0,
            offsetX = 56.0,
            offsetY = 0.0,
            inputSize = CGSize(256.0, 256.0),
            sourceExtent = CGRect(0.0, 0.0, 1080.0, 1920.0),
        )
        val person = DetectedPerson(
            score = 0.7f,
            box = NormalizedRect(minX = 0.10f, maxX = 0.5f, minY = 0.25f, maxY = 0.75f),
            keypoints = listOf(PoseKeypoint(name = "nose", y = 0.5f, x = 0.5f, confidence = 0.9f)),
        )

        val mapped = mapping.frameNormalized(person = person)

        assertEquals(0.7f, mapped.score, 0.0001f)
        assertEquals(-0.2111f, mapped.box.minX, 0.0001f)
        assertEquals(0.5f, mapped.box.maxX, 0.0001f)
        assertEquals(0.25f, mapped.box.minY, 0.0001f)
        assertEquals(0.75f, mapped.box.maxY, 0.0001f)
        assertEquals(0.5f, mapped.keypoints[0].x, 0.0001f)
        assertEquals(0.5f, mapped.keypoints[0].y, 0.0001f)
    }

    // Upright rotation

    @Test
    fun testUprightTransformIsIdentityAtZeroDegrees() {
        val extent = CGRect(0.0, 0.0, 1920.0, 1080.0)

        val (transform, rotated) = FramePreprocessor.uprightTransform(extent = extent, degrees = 0)

        assertEquals(CGAffineTransform.identity, transform)
        assertEquals(extent, rotated)
    }

    @Test
    fun testUprightTransformSwapsDimensionsForAQuarterTurn() {
        val extent = CGRect(0.0, 0.0, 1920.0, 1080.0)

        for (degrees in listOf(90, 270)) {
            val (_, rotated) = FramePreprocessor.uprightTransform(extent = extent, degrees = degrees)
            assertEquals("$degrees° must swap width and height", CGRect(0.0, 0.0, 1080.0, 1920.0), rotated)
        }
    }

    @Test
    fun testUprightTransformKeepsDimensionsForAHalfTurn() {
        val extent = CGRect(0.0, 0.0, 1920.0, 1080.0)

        val (_, rotated) = FramePreprocessor.uprightTransform(extent = extent, degrees = 180)

        assertEquals(extent, rotated)
    }

    /**
     * A value that is not a multiple of 90 is exactly what `LivePoseKeypointRotation.rotated` also refuses to guess
     * at — no capture connection ever reports one, so both types fall back to leaving their input alone.
     */
    @Test
    fun testUprightTransformIsIdentityForANonQuarterTurn() {
        val extent = CGRect(0.0, 0.0, 1920.0, 1080.0)

        val (transform, rotated) = FramePreprocessor.uprightTransform(extent = extent, degrees = 45)

        assertEquals(CGAffineTransform.identity, transform)
        assertEquals(extent, rotated)
    }

    /**
     * Rotating the pixels by `uprightTransform` and rotating a normalized keypoint by
     * `LivePoseKeypointRotation.rotatedPoint` must agree on where content moves for every corner and every quarter
     * turn, since production applies the first before inference and relies on the second having already validated
     * that same "clockwise degrees" convention. A sign or axis error here would upright frames using an implicit
     * rotation not actually matching the sensor-to-movie relationship the app measures.
     */
    @Test
    fun testUprightTransformAgreesWithKeypointRotationOnEveryCorner() {
        val extent = CGRect(0.0, 0.0, 1920.0, 1080.0)
        val corners: List<Pair<Float, Float>> = listOf(0f to 0f, 1f to 0f, 0f to 1f, 1f to 1f)

        for (degrees in listOf(90, 180, 270)) {
            val (transform, rotated) = FramePreprocessor.uprightTransform(extent = extent, degrees = degrees)

            for ((normalizedX, normalizedY) in corners) {
                // Frame-normalized coordinates (top-left origin, y down, what `rotatedPoint` reasons in) convert to
                // Core Image pixel coordinates (bottom-left origin, y up) by flipping y only — x is not mirrored
                // between the two conventions.
                val sourcePixel = CGPoint(
                    x = normalizedX.toDouble() * extent.width,
                    y = (1 - normalizedY.toDouble()) * extent.height,
                )
                val transformedPixel = sourcePixel.applying(transform)

                val (expectedNormalizedX, expectedNormalizedY) = LivePoseKeypointRotation.rotatedPoint(
                    x = normalizedX,
                    y = normalizedY,
                    degrees = degrees,
                )
                val expectedPixel = CGPoint(
                    x = expectedNormalizedX.toDouble() * rotated.width,
                    y = (1 - expectedNormalizedY.toDouble()) * rotated.height,
                )

                assertEquals(
                    "$degrees° x for corner ($normalizedX, $normalizedY)",
                    expectedPixel.x,
                    transformedPixel.x,
                    1e-6,
                )
                assertEquals(
                    "$degrees° y for corner ($normalizedX, $normalizedY)",
                    expectedPixel.y,
                    transformedPixel.y,
                    1e-6,
                )
            }
        }
    }

    /**
     * A physically unambiguous rendered fixture, independent of the corner-math test above: a 4x2 source lit only in
     * its top-left quadrant, rendered through the real [PixelRenderer]. Where the lit region lands is checked against
     * physically rotating a marked corner by hand — 90° clockwise sends top-left to top-right, 180° to bottom-right,
     * 270° to bottom-left — not against a second derivation of the same formula, so a bug shared between the
     * transform and its own analytic check can't hide here.
     */
    @Test
    fun testUprightTransformRotatesAMarkedCornerClockwiseWhenRendered() {
        val width = 4
        val height = 2
        val source = makeQuadrantMarkedImage(width = width, height = height)

        val cases: List<Pair<Int, (Int, Int) -> Boolean>> = listOf(
            90 to { row, col -> row < 2 && col == 1 }, // top-right of the rotated 2x4 frame
            180 to { row, col -> row == 1 && col >= 2 }, // bottom-right of the rotated 4x2 frame
            270 to { row, col -> row >= 2 && col == 0 }, // bottom-left of the rotated 2x4 frame
        )

        for ((degrees, isBrightAt) in cases) {
            val (transform, extent) = FramePreprocessor.uprightTransform(
                extent = CGRect(0.0, 0.0, width.toDouble(), height.toDouble()),
                degrees = degrees,
            )

            assertRendered(
                source,
                transform,
                width = extent.width.toInt(),
                height = extent.height.toInt(),
            ) { row, col, isBright ->
                assertEquals("$degrees°: pixel (row $row, col $col)", isBrightAt(row, col), isBright)
            }
        }
    }

    // Render

    /**
     * The render must leave the letterbox pad a known constant: a non-square source rendered through the real path
     * (`makeTargetBuffer` + [PixelRenderer.render] + `packRGB`) keeps the zeroed pad the buffer was allocated with.
     * The fixture is a solid fill, so any painted pixel reads non-zero and the assertion distinguishes written from
     * allocated memory.
     *
     * Limitation, recorded honestly: this test cannot discriminate removing the `zeroFill(buffer)` call from
     * `makeTargetBuffer` — the buffer under test is always allocated through the zero-filling path itself, and fresh
     * [PixelBuffer.create] allocations read back zero, so the pad assertions pass with or without the clear. The
     * clear itself is pinned directly by [testZeroFillClearsEveryByteIncludingRowPadding] (which does run `zeroFill`
     * on a dirty buffer); what this test pins is the rest of the pipeline — the pad the render leaves behind is zero,
     * and the placed frame is actually painted.
     */
    @Test
    fun testLetterboxPadIsZeroAfterRender() {
        val preprocessor = FramePreprocessor(targetWidth = 256, targetHeight = 256)
        // 64x36 landscape: uniform scale 4, placed 256x144, 56 pad rows top and bottom.
        val source = solidImage(width = 64, height = 36, pixel = Pixel(blue = 255, green = 255, red = 255))
        val (transform, mapping) = preprocessor.letterboxGeometry(extent = CGRect(0.0, 0.0, 64.0, 36.0))
        assertEquals(56.0, mapping.offsetY, 0.0001)

        val buffer = preprocessor.makeTargetBuffer()

        // The pad assertions below are only meaningful on a zeroed buffer, so pin the allocation-time clear up front
        // (honoring row stride): on an allocator that hands back dirty memory this fails here with a clear message
        // instead of passing silently.
        val plane = buffer.planes[0]
        val byteCount = buffer.bytesPerRow * buffer.height
        val preRenderIsZeroed = (0 until byteCount).none { plane.buffer.get(plane.offset + it).toInt() != 0 }
        assertTrue(
            "makeTargetBuffer must hand back a zeroed buffer — the pad assertions assume it",
            preRenderIsZeroed,
        )

        PixelRenderer.render(source, transform, buffer)
        val rgb = preprocessor.packRGB(buffer)

        fun triplet(row: Int, col: Int): List<Int> {
            val base = (row * 256 + col) * 3
            return listOf(rgb[base], rgb[base + 1], rgb[base + 2]).map { it.toInt() and 0xFF }
        }

        // Rows above and below the placed frame are the zeroed pad.
        val padRows = mapping.offsetY.toInt()
        for (row in 0 until padRows) {
            for (col in 0 until 256) {
                assertEquals("pad pixel at row $row col $col is not zero", listOf(0, 0, 0), triplet(row, col))
            }
        }
        for (row in (256 - padRows) until 256) {
            for (col in 0 until 256) {
                assertEquals("pad pixel at row $row col $col is not zero", listOf(0, 0, 0), triplet(row, col))
            }
        }

        // The placed frame itself rendered — the buffer is not just a zeroed allocation.
        var painted = 0
        for (row in padRows until (256 - padRows)) {
            for (col in 0 until 256) {
                if (triplet(row, col) != listOf(0, 0, 0)) painted += 1
            }
        }
        assertTrue("no rendered content found inside the placed rect", painted > 0)
    }

    @Test
    fun testZeroFillClearsEveryByteIncludingRowPadding() {
        // A 250-wide buffer with rows padded to 1024 bytes, as Core Video pads a 250x8 BGRA allocation.
        val bytesPerRow = 1024
        val height = 8
        val storage = ByteArray(bytesPerRow * height) { 0xA5.toByte() }
        val buffer = PixelBuffer.withBytes(width = 250, height = height, bytes = storage, bytesPerRow = bytesPerRow)

        FramePreprocessor.zeroFill(buffer)

        for (row in 0 until height) {
            for (col in 0 until bytesPerRow) {
                assertEquals("byte $col of row $row not cleared", 0, storage[row * bytesPerRow + col].toInt())
            }
        }
    }

    // Packing

    @Test
    fun testPackEmitsRGBTripletsFromABGRASource() {
        val preprocessor = FramePreprocessor(targetWidth = 2, targetHeight = 2)

        withBGRABuffer(
            width = 2,
            height = 2,
            bytesPerRow = 8,
            fill = { _, _ -> Pixel(blue = 10, green = 20, red = 30) },
        ) { buffer ->
            val packed = preprocessor.packRGB(buffer)

            assertEquals("one RGB triplet per pixel", 2 * 2 * 3, packed.size)
            assertEquals(listOf(30, 20, 10, 30, 20, 10, 30, 20, 10, 30, 20, 10), packed.map { it.toInt() and 0xFF })
        }
    }

    /**
     * A buffer whose rows are padded past `width * 4`. A walk that steps by `width * 4` reads progressively further
     * into the previous row's padding as it descends the frame.
     */
    @Test
    fun testPackFollowsRowStrideRatherThanPixelWidth() {
        val width = 250
        val height = 8
        val bytesPerRow = 1024
        val preprocessor = FramePreprocessor(targetWidth = width, targetHeight = height)

        val fill: (Int, Int) -> Pixel = { row, col ->
            Pixel(blue = row, green = col % 256, red = (row + col) % 256)
        }

        withBGRABuffer(width = width, height = height, bytesPerRow = bytesPerRow, fill = fill) { buffer ->
            assertEquals(
                "fixture is only meaningful if the buffer kept the padded stride",
                bytesPerRow,
                buffer.bytesPerRow,
            )

            val packed = preprocessor.packRGB(buffer).map { it.toInt() and 0xFF }
            assertEquals(width * height * 3, packed.size)

            for (row in 0 until height) {
                for (col in 0 until width) {
                    val expected = fill(row, col)
                    val index = (row * width + col) * 3
                    assertEquals("R at row $row col $col", expected.red, packed[index])
                    assertEquals("G at row $row col $col", expected.green, packed[index + 1])
                    assertEquals("B at row $row col $col", expected.blue, packed[index + 2])
                }
            }
        }
    }

    @Test
    fun testPackRejectsABufferOfADifferentSize() {
        val preprocessor = FramePreprocessor(targetWidth = 2, targetHeight = 2)

        withBGRABuffer(
            width = 4,
            height = 4,
            bytesPerRow = 16,
            fill = { _, _ -> Pixel(blue = 1, green = 2, red = 3) },
        ) { buffer ->
            assertThrows(PoseError::class.java) { preprocessor.packRGB(buffer) }
        }
    }

    @Test
    fun testPackRejectsANonBGRAPixelFormat() {
        val preprocessor = FramePreprocessor(targetWidth = 2, targetHeight = 2)

        val buffer = PixelBuffer.create(width = 2, height = 2, pixelFormat = PixelFormat.yCbCr420FullRange)

        assertThrows(PoseError::class.java) { preprocessor.packRGB(buffer) }
    }

    // Fixture

    /**
     * A `width`x`height` BGRA image, bright only where `row == 0 && col < width / 2` — the top-left quadrant, a mark
     * asymmetric on both axes so all four quarter turns land it somewhere different.
     */
    private fun makeQuadrantMarkedImage(width: Int, height: Int): PixelBuffer {
        val buffer = PixelBuffer.create(width = width, height = height)
        fillTopLeftQuadrant(buffer, width = width, height = height)
        return buffer
    }

    private fun fillTopLeftQuadrant(buffer: PixelBuffer, width: Int, height: Int) {
        val plane = buffer.planes[0]
        val bytesPerRow = buffer.bytesPerRow
        for (row in 0 until height) {
            for (col in 0 until width) {
                val value = (if (row == 0 && col < width / 2) 255 else 0).toByte()
                val offset = plane.offset + row * bytesPerRow + col * 4
                plane.buffer.put(offset, value)
                plane.buffer.put(offset + 1, value)
                plane.buffer.put(offset + 2, value)
                plane.buffer.put(offset + 3, 255.toByte())
            }
        }
    }

    /** `CIImage(color:).cropped(to:)`'s counterpart: an opaque `width`x`height` BGRA image of one colour. */
    private fun solidImage(width: Int, height: Int, pixel: Pixel): PixelBuffer {
        val buffer = PixelBuffer.create(width = width, height = height)
        val plane = buffer.planes[0]
        for (row in 0 until height) {
            for (col in 0 until width) {
                val offset = plane.offset + row * buffer.bytesPerRow + col * 4
                plane.buffer.put(offset, pixel.blue.toByte())
                plane.buffer.put(offset + 1, pixel.green.toByte())
                plane.buffer.put(offset + 2, pixel.red.toByte())
                plane.buffer.put(offset + 3, 255.toByte())
            }
        }
        return buffer
    }

    /**
     * Renders [image] through [transform] into a fresh `width`x`height` buffer and hands each pixel's brightness to
     * [body] as `(row, col)` in the same top-down, left-right order the fixtures above fill in.
     */
    private fun assertRendered(
        image: PixelBuffer,
        transform: CGAffineTransform,
        width: Int,
        height: Int,
        body: (row: Int, col: Int, isBright: Boolean) -> Unit,
    ) {
        val buffer = PixelBuffer.create(width = width, height = height)
        PixelRenderer.render(image, transform, buffer)

        val plane = buffer.planes[0]
        val bytesPerRow = buffer.bytesPerRow
        for (row in 0 until height) {
            for (col in 0 until width) {
                val isBright = (plane.buffer.get(plane.offset + row * bytesPerRow + col * 4).toInt() and 0xFF) > 128
                body(row, col, isBright)
            }
        }
    }

    /**
     * Builds a BGRA pixel buffer over test-owned storage so `bytesPerRow` is chosen by the test rather than by the
     * allocator.
     */
    private fun withBGRABuffer(
        width: Int,
        height: Int,
        bytesPerRow: Int,
        fill: (Int, Int) -> Pixel,
        body: (PixelBuffer) -> Unit,
    ) {
        val storage = ByteArray(bytesPerRow * height)
        for (row in 0 until height) {
            for (col in 0 until width) {
                val pixel = fill(row, col)
                val offset = row * bytesPerRow + col * 4
                storage[offset] = pixel.blue.toByte()
                storage[offset + 1] = pixel.green.toByte()
                storage[offset + 2] = pixel.red.toByte()
                storage[offset + 3] = 255.toByte()
            }
        }
        body(PixelBuffer.withBytes(width = width, height = height, bytes = storage, bytesPerRow = bytesPerRow))
    }
}
