package com.hoiekim.turnip.trickdetection

import com.hoiekim.turnip.foundation.CGFloat
import com.hoiekim.turnip.foundation.CGPoint
import com.hoiekim.turnip.foundation.CGRect
import com.hoiekim.turnip.foundation.CGSize
import com.hoiekim.turnip.pose.PoseFrameResult
import com.hoiekim.turnip.pose.PoseKeypoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CropRectCalculatorTests {
    /**
     * A positioned keypoint seed: where the keypoint sits plus the confidence the fixture should carry. iOS shares it
     * from `PoseFixture.swift`, which the pose part owns; a private copy keeps this file self-contained.
     */
    private data class KeypointSeed(val x: Float, val y: Float, val confidence: Float)

    /**
     * Builds a full 17-keypoint frame: the given keypoints take the leading COCO names, and every name left over sits
     * at the origin below the confidence threshold. A calculator that dropped the confidence filter would pull every
     * box out to (0, 0), so each of these fixtures discriminates against that on its own.
     */
    private fun frame(index: Int = 0, keypoints: List<KeypointSeed>): PoseFrameResult {
        val located = PoseKeypoint.names.zip(keypoints).map { (name, keypoint) ->
            PoseKeypoint(name = name, y = keypoint.y, x = keypoint.x, confidence = keypoint.confidence)
        }
        val unlocated = PoseKeypoint.names.drop(keypoints.size).map { name ->
            PoseKeypoint(name = name, y = 0f, x = 0f, confidence = 0.05f)
        }
        return PoseFrameResult(frameIndex = index, timestamp = index.toDouble() * 0.1, keypoints = located + unlocated)
    }

    private fun frame(keypoints: List<KeypointSeed>): PoseFrameResult = frame(index = 0, keypoints = keypoints)

    private fun confident(vararg points: Pair<Float, Float>): List<KeypointSeed> =
        points.map { KeypointSeed(x = it.first, y = it.second, confidence = 0.9f) }

    private fun assertRect(rect: NormalizedRect?, minX: Float, maxX: Float, minY: Float, maxY: Float) {
        assertNotNull("expected a crop rect, got null", rect)
        rect!!
        assertEquals("minX", minX, rect.minX, 0.00001f)
        assertEquals("maxX", maxX, rect.maxX, 0.00001f)
        assertEquals("minY", minY, rect.minY, 0.00001f)
        assertEquals("maxY", maxY, rect.maxY, 0.00001f)
    }

    private fun assertPixelRect(rect: CGRect, x: CGFloat, y: CGFloat, width: CGFloat, height: CGFloat) {
        assertEquals("x", x, rect.minX, 0.001)
        assertEquals("y", y, rect.minY, 0.001)
        assertEquals("width", width, rect.width, 0.001)
        assertEquals("height", height, rect.height, 0.001)
    }

    private val square = CGSize(width = 1000.0, height = 1000.0)

    /**
     * Auto follow's margin puts half the joint box's width of air on its left and its right, padding included, so the
     * air beside the athlete is narrower than the athlete's box: here a 200 × 100 px box gets 100 px each side. The
     * height the ratio then adds is split two to one above, as the padding is: 200 px above the box and 100 below.
     */
    @Test
    fun testAMarginLeavesHalfTheBoxsWidthBesideItAndTwiceAsMuchAboveAsBelow() {
        val calculator = CropRectCalculator(targetAspectRatio = 1f, margin = CropMargin.follow)
        val rect = calculator.cropRect(
            points = listOf(CGPoint(0.4, 0.5), CGPoint(0.6, 0.6)),
            renderedPixelSize = square,
            slidIntoFrame = false,
        )

        assertRect(rect, minX = 0.3f, maxX = 0.7f, minY = 0.3f, maxY = 0.7f)
    }

    /**
     * A box too tall for the margin's width to reach the ratio grows sideways about its center, as the static crop's
     * does: a 100 × 400 px box padded to 200 × 520 px is widened to 260, 80 px beside it on each side, still narrower
     * than the box. Above and below it keeps the padding, twice as much above.
     */
    @Test
    fun testAMarginOnATallBoxGrowsItsWidthAboutTheCenter() {
        val calculator = CropRectCalculator(targetAspectRatio = 0.5f, margin = CropMargin.follow)
        val rect = calculator.cropRect(
            points = listOf(CGPoint(0.45, 0.3), CGPoint(0.55, 0.7)),
            renderedPixelSize = square,
            slidIntoFrame = false,
        )

        assertRect(rect, minX = 0.37f, maxX = 0.63f, minY = 0.22f, maxY = 0.74f)
    }

    @Test
    fun testBoxIsTheUnionAcrossEveryFrameInTheWindow() {
        val frames = listOf(
            frame(index = 0, keypoints = confident(0.40f to 0.40f, 0.50f to 0.60f)),
            frame(index = 1, keypoints = confident(0.45f to 0.35f, 0.55f to 0.65f)),
        )

        val rect = CropRectCalculator().cropRect(frames = frames, renderedPixelSize = square)

        // Union x 0.40-0.55, y 0.35-0.65; padded to 0.18 x 0.36; 9:16 wants 0.2025 wide.
        assertRect(rect, minX = 0.37375f, maxX = 0.57625f, minY = 0.32f, maxY = 0.68f)
    }

    @Test
    fun testPaddingExpandsEachSideByATenthOfTheBox() {
        // 0.09 x 0.16 is already 9:16 on a square source, and padding scales both axes by 1.2, so the aspect snap is
        // a no-op here and the assertion sees padding alone.
        val frames = listOf(frame(confident(0.455f to 0.42f, 0.545f to 0.58f)))

        val rect = CropRectCalculator().cropRect(frames = frames, renderedPixelSize = square)

        assertRect(rect, minX = 0.446f, maxX = 0.554f, minY = 0.404f, maxY = 0.596f)
    }

    @Test
    fun testBoxTallerThanTargetRatioGrowsWidthAroundTheCenter() {
        val frames = listOf(frame(confident(0.45f to 0.20f, 0.55f to 0.80f)))

        val rect = CropRectCalculator().cropRect(frames = frames, renderedPixelSize = square)

        // Padded 0.12 x 0.72. Height is untouched; width grows to 0.72 * 9/16 around x 0.5.
        assertRect(rect, minX = 0.2975f, maxX = 0.7025f, minY = 0.14f, maxY = 0.86f)
    }

    @Test
    fun testRectOverhangingTheFrameEdgeSlidesInsideAndKeepsTheTargetRatio() {
        val frames = listOf(frame(confident(0.00f to 0.40f, 0.10f to 0.50f)))

        val rect = CropRectCalculator().cropRect(frames = frames, renderedPixelSize = square)

        // Padding pushes minX to -0.01; the rect still fits, so it slides right instead of being cut down, and stays
        // 0.12 x 0.2133 = 9:16.
        assertRect(rect, minX = 0f, maxX = 0.12f, minY = 0.3433333f, maxY = 0.5566667f)
    }

    @Test
    fun testRectTallerThanTheFrameShrinksToItAndKeepsTheTargetRatio() {
        val frames = listOf(frame(confident(0.20f to 0.35f, 0.80f to 0.65f)))

        val rect = CropRectCalculator().cropRect(frames = frames, renderedPixelSize = square)
        assertNotNull(rect)

        // 9:16 on a 0.72-wide box wants 1.28 of height, which no slide can fit. The rect shrinks about its center
        // until the height is the frame's — the crop shows video in every part of it rather than letterboxing — and
        // stays 9:16, cutting the athlete's sides rather than showing black above and below.
        assertRect(rect, minX = 0.21875f, maxX = 0.78125f, minY = 0f, maxY = 1f)
        val pixels = rect!!.denormalized(square)
        assertEquals(9.0f / 16.0f, (pixels.width / pixels.height).toFloat(), 0.00001f)
    }

    @Test
    fun testKeypointPastTheFrameEdgeCountsAsOnTheEdge() {
        // A joint the model places outside the frame (a pad-region keypoint) can't be shown, so it must not pull the
        // box out past the frame: the box stops at the edge.
        val frames = listOf(frame(confident(0.90f to 0.50f, 1.30f to 0.50f)))

        val rect = CropRectCalculator().cropRect(frames = frames, renderedPixelSize = square)
        assertNotNull(rect)

        // Box 0.90-1.00 (floored to 0.05 tall), padded to 0.12 x 0.06, snapped, slid to the edge; a box reaching 1.30
        // would have come out 0.48 wide instead.
        assertRect(rect, minX = 0.88f, maxX = 1f, minY = 0.3933333f, maxY = 0.6066667f)
    }

    @Test
    fun testLowConfidenceKeypointsAreExcludedFromTheBox() {
        val frames = listOf(
            frame(
                listOf(
                    KeypointSeed(x = 0.45f, y = 0.45f, confidence = 0.9f),
                    KeypointSeed(x = 0.55f, y = 0.55f, confidence = 0.9f),
                    KeypointSeed(x = 0.95f, y = 0.95f, confidence = 0.2f),
                    // The threshold is exclusive, so a keypoint sitting exactly on it is unusable.
                    KeypointSeed(x = 0.05f, y = 0.05f, confidence = PoseKeypoint.confidenceThreshold),
                ),
            ),
        )

        val rect = CropRectCalculator().cropRect(frames = frames, renderedPixelSize = square)

        assertRect(rect, minX = 0.44f, maxX = 0.56f, minY = 0.3933333f, maxY = 0.6066667f)
    }

    @Test
    fun testAspectRatioIsSnappedInPixelSpaceNotNormalizedSpace() {
        val landscape = CGSize(width = 1920.0, height = 1080.0)
        val frames = listOf(frame(confident(0.4375f to 0.375f, 0.5625f to 0.625f)))

        val rect = CropRectCalculator().cropRect(frames = frames, renderedPixelSize = landscape)
        assertNotNull(rect)

        // The normalized rect is 0.15 x 0.4741 — deliberately not 9:16 in normalized units, because the frame is 16:9
        // and only the pixel rect has to hit the target.
        assertRect(rect, minX = 0.425f, maxX = 0.575f, minY = 0.2629630f, maxY = 0.7370370f)
        assertPixelRect(rect!!.denormalized(landscape), x = 816.0, y = 284.0, width = 288.0, height = 512.0)
    }

    @Test
    fun testDenormalizedRectIsInSourcePixels() {
        val portrait = CGSize(width = 1080.0, height = 1920.0)
        val frames = listOf(frame(confident(0.375f to 0.4375f, 0.625f to 0.5625f)))

        val rect = CropRectCalculator().cropRect(frames = frames, renderedPixelSize = portrait)
        assertNotNull(rect)

        assertRect(rect, minX = 0.35f, maxX = 0.65f, minY = 0.35f, maxY = 0.65f)
        assertPixelRect(rect!!.denormalized(portrait), x = 378.0, y = 672.0, width = 324.0, height = 576.0)
    }

    @Test
    fun testTargetAspectRatioIsConfigurable() {
        val frames = listOf(frame(confident(0.40f to 0.45f, 0.60f to 0.55f)))

        val rect = CropRectCalculator(targetAspectRatio = 1f).cropRect(frames = frames, renderedPixelSize = square)

        assertRect(rect, minX = 0.38f, maxX = 0.62f, minY = 0.38f, maxY = 0.62f)
    }

    @Test
    fun testReturnsNilWhenNoKeypointIsConfident() {
        val frames = listOf(frame(index = 0, keypoints = emptyList()), frame(index = 1, keypoints = emptyList()))

        assertNull(CropRectCalculator().cropRect(frames = frames, renderedPixelSize = square))
        assertNull(CropRectCalculator().cropRect(frames = emptyList<PoseFrameResult>(), renderedPixelSize = square))
    }

    @Test
    fun testReturnsNilWhenTheSourceDimensionsAreUnknown() {
        val frames = listOf(frame(confident(0.45f to 0.45f, 0.55f to 0.55f)))

        assertNull(CropRectCalculator().cropRect(frames = frames, renderedPixelSize = CGSize.zero))
    }

    @Test
    fun testSingleConfidentKeypointIsFlooredToMinimumExtent() {
        val frames = listOf(frame(confident(0.5f to 0.5f)))

        val rect = CropRectCalculator().cropRect(frames = frames, renderedPixelSize = square)
        assertNotNull(rect)

        // One keypoint is a zero-area box, not a located athlete: the 5%-of-shorter-axis floor grows it to
        // 0.05 x 0.05 around the center before padding and the aspect snap.
        assertRect(rect, minX = 0.47f, maxX = 0.53f, minY = 0.4466667f, maxY = 0.5533333f)
        // A zero-area rect that every later stage preserves is exactly what the floor exists to prevent.
        val pixels = rect!!.denormalized(square)
        assertTrue("crop width must be positive", pixels.width > 0)
        assertTrue("crop height must be positive", pixels.height > 0)
    }

    @Test
    fun testNearCoincidentClusterIsFlooredToMinimumExtent() {
        val portrait = CGSize(width = 1080.0, height = 1920.0)
        // Nose + one eye, 0.01 apart in x and 0.005 in y: without the floor this exports a 16.2 x 28.8-pixel clip
        // upscaled to the full output size.
        val frames = listOf(frame(confident(0.495f to 0.4975f, 0.505f to 0.5025f)))

        val rect = CropRectCalculator().cropRect(frames = frames, renderedPixelSize = portrait)
        assertNotNull(rect)

        // The 5%-of-1080 floor grows the 0.01 x 0.005 box to 0.05 x 0.028125 around its center; padding and the 9:16
        // snap then give a 0.06 x 0.06 normalized rect.
        assertRect(rect, minX = 0.47f, maxX = 0.53f, minY = 0.47f, maxY = 0.53f)
        assertPixelRect(rect!!.denormalized(portrait), x = 507.6, y = 902.4, width = 64.8, height = 115.2)
    }

    @Test
    fun testFloorMeansTheSamePixelSizeOnLandscape() {
        val landscape = CGSize(width = 1920.0, height = 1080.0)
        // The floor is measured against the shorter axis (1080 here), so a single keypoint on a landscape source lands
        // on the same 64.8 x 115.2-pixel rect as the portrait fixture — only the normalized shape differs
        // (0.03375 x 0.1066667) because the normalized unit is a fraction of each axis. A regression that floored each
        // axis against its own axis (minWidth = 5% of the width, minHeight = 5% of the height) would pad the single
        // keypoint to 115.2 x 64.8 pixels, snap to 115.2 x 204.8, and fail this test.
        val frames = listOf(frame(confident(0.5f to 0.5f)))

        val rect = CropRectCalculator().cropRect(frames = frames, renderedPixelSize = landscape)
        assertNotNull(rect)

        assertRect(rect, minX = 0.483125f, maxX = 0.516875f, minY = 0.4466667f, maxY = 0.5533333f)
        assertPixelRect(rect!!.denormalized(landscape), x = 927.6, y = 482.4, width = 64.8, height = 115.2)
    }
}
