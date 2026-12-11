package com.hoiekim.turnip.trickdetection

import com.hoiekim.turnip.foundation.CGSize
import com.hoiekim.turnip.foundation.TimeInterval
import com.hoiekim.turnip.pose.PoseFrameResult
import com.hoiekim.turnip.pose.PoseKeypoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.sin

class CropPathCalculatorTests {
    private val landscape = CGSize(width = 1920.0, height = 1080.0)
    private val calculator = CropPathCalculator()

    /**
     * A full 17-keypoint frame at [time]: the given points take the leading COCO names and every name left over sits
     * at the origin below the confidence threshold, so a path that stopped filtering by confidence would be dragged to
     * (0, 0).
     */
    private fun frame(time: TimeInterval, points: List<Pair<Float, Float>>): PoseFrameResult {
        val located = PoseKeypoint.names.zip(points).map { (name, point) ->
            PoseKeypoint(name = name, y = point.second, x = point.first, confidence = 0.9f)
        }
        val unlocated = PoseKeypoint.names.drop(points.size).map { name ->
            PoseKeypoint(name = name, y = 0f, x = 0f, confidence = 0.05f)
        }
        return PoseFrameResult(
            frameIndex = (time * 30).roundedAwayFromZero().toInt(),
            timestamp = time,
            keypoints = located + unlocated,
        )
    }

    /** An athlete standing upright between y 0.3 and 0.7, [width] wide, left edge at [x]. */
    private fun athlete(time: TimeInterval, x: Float, width: Float = 0.02f): PoseFrameResult =
        frame(time, listOf(x to 0.3f, x + width to 0.7f))

    private fun centerX(rect: NormalizedRect): Float = (rect.minX + rect.maxX) / 2

    private fun centerY(rect: NormalizedRect): Float = (rect.minY + rect.maxY) / 2

    private fun cropPath(frames: List<PoseFrameResult>, size: CGSize = landscape): CropPath {
        val path = calculator.cropPath(frames = frames, renderedPixelSize = size)
        assertNotNull(path)
        return path!!
    }

    @Test
    fun testNoLocatedKeypointYieldsNoPath() {
        val frames = (0 until 5).map { frame(it.toDouble() * 0.1, emptyList()) }

        assertNull(calculator.cropPath(frames = frames, renderedPixelSize = landscape))
    }

    @Test
    fun testUnknownFrameSizeYieldsNoPath() {
        val frames = (0 until 5).map { athlete(it.toDouble() * 0.1, x = 0.5f) }

        assertNull(calculator.cropPath(frames = frames, renderedPixelSize = CGSize.zero))
    }

    /**
     * Keypoint jitter on an athlete standing still is the case a moving crop turns into camera shake, so it gets a
     * still crop centered on everything the window located.
     */
    @Test
    fun testAJitteringStillAthleteGetsAStillCrop() {
        val frames = (0 until 20).map { index ->
            athlete(index.toDouble() * 0.1, x = if (index % 2 == 0) 0.505f else 0.495f)
        }

        val path = cropPath(frames)

        assertTrue(path.isStatic)
        assertEquals(0.51f, centerX(path.keyframes[0].rect), 0.00001f)
        assertEquals(0.5f, centerY(path.keyframes[0].rect), 0.00001f)
    }

    @Test
    fun testTheCropFollowsAnAthleteCrossingTheFrame() {
        val frames = (0 until 40).map { athlete(it.toDouble() * 0.1, x = 0.2f + 0.015f * it.toFloat()) }

        val path = cropPath(frames)

        assertFalse(path.isStatic)
        assertEquals(40, path.keyframes.size)
        val centers = path.keyframes.map { centerX(it.rect) }
        assertTrue("$centers", centers.zipWithNext().all { (a, b) -> a < b })
        // Steady motion is followed exactly at both ends, not dragged toward the middle.
        assertEquals(0.21f, centers[0], 0.0001f)
        assertEquals(0.795f, centers[39], 0.0001f)
    }

    /**
     * The clip never zooms: every keyframe is the rect the static crop would draw around the largest single sample, at
     * the target ratio in pixels.
     */
    @Test
    fun testEveryKeyframeHoldsTheLargestSamplesRect() {
        val frames = (0 until 30).map { index ->
            val height = if (index < 15) 0.2f else 0.5f
            val x = 0.2f + 0.02f * index.toFloat()
            frame(index.toDouble() * 0.1, listOf(x to 0.4f, x + 0.02f to 0.4f + height))
        }
        val tallest = CropRectCalculator().cropRect(frames = listOf(frames[29]), renderedPixelSize = landscape)
        assertNotNull(tallest)

        val path = cropPath(frames)

        for (keyframe in path.keyframes) {
            assertEquals(tallest!!.width, keyframe.rect.width, 0.00001f)
            assertEquals(tallest.height, keyframe.rect.height, 0.00001f)
            val pixelRatio = keyframe.rect.width * landscape.width.toFloat() /
                (keyframe.rect.height * landscape.height.toFloat())
            assertEquals(9.0f / 16.0f, pixelRatio, 0.0001f)
        }
    }

    /**
     * Alternating keypoint noise four times the size of each step forward would make a crop that chased the raw
     * centers step back on every other frame.
     */
    @Test
    fun testJitterOnAMovingAthleteDoesNotShakeTheCrop() {
        val frames = (0 until 40).map { index ->
            val noise = if (index % 2 == 0) 0.01f else -0.01f
            athlete(index.toDouble() * 0.1, x = 0.3f + 0.005f * index.toFloat() + noise)
        }

        val path = cropPath(frames)

        assertFalse(path.isStatic)
        val centers = path.keyframes.map { centerX(it.rect) }
        assertTrue("$centers", centers.zipWithNext().all { (a, b) -> a <= b })
    }

    /** Smoothing lets the crop lag a sudden move; the containment step is what keeps the athlete in the shot anyway. */
    @Test
    fun testEveryLocatedJointStaysInsideItsKeyframe() {
        val frames = (0 until 30).map { index ->
            athlete(index.toDouble() * 0.1, x = if (index < 15) 0.2f else 0.7f, width = 0.05f)
        }

        val path = cropPath(frames)

        for ((frame, keyframe) in frames.zip(path.keyframes)) {
            for (point in CropRectCalculator.locatedPoints(listOf(frame))) {
                assertTrue("t=${keyframe.time}", point.x.toFloat() >= keyframe.rect.minX - 0.00001f)
                assertTrue("t=${keyframe.time}", point.x.toFloat() <= keyframe.rect.maxX + 0.00001f)
            }
        }
    }

    /**
     * A joint misplaced in one detection, or a second person's arm caught in one frame, widens that sample's box
     * alone. The de-spike takes it out before the path sees it, so the crop doesn't jerk toward it for one sample and
     * back.
     */
    @Test
    fun testAOneSampleOutlierDoesNotMoveThePath() {
        fun crossing(outlier: Int?): List<PoseFrameResult> = (0 until 30).map { index ->
            val x = 0.2f + 0.01f * index.toFloat()
            if (index != outlier) {
                athlete(index.toDouble() * 0.1, x = x)
            } else {
                frame(index.toDouble() * 0.1, listOf(x to 0.3f, x + 0.02f to 0.7f, x + 0.35f to 0.5f))
            }
        }

        val clean = cropPath(crossing(outlier = null))
        val spiked = cropPath(crossing(outlier = 15))
        val undespiked = CropPathCalculator(despikeSamples = 1)
            .cropPath(frames = crossing(outlier = 15), renderedPixelSize = landscape)
        assertNotNull(undespiked)

        // Edge by edge, the outlier's other edges give way to a neighbour's, so its sample's box can move by one
        // sample's step (0.01 here): nothing like the outlier's 0.35.
        for ((spikedKeyframe, cleanKeyframe) in spiked.keyframes.zip(clean.keyframes)) {
            assertEquals(
                "t=${spikedKeyframe.time}",
                centerX(cleanKeyframe.rect),
                centerX(spikedKeyframe.rect),
                0.006f,
            )
        }
        assertTrue(
            "without the de-spike the outlier pulls its sample's crop toward it",
            centerX(undespiked!!.keyframes[15].rect) > centerX(clean.keyframes[15].rect) + 0.05f,
        )
    }

    /**
     * A median keeps steady motion and steps alike: away from the window's ends, each sample's box is still its own.
     */
    @Test
    fun testTheDespikeLeavesSteadyMotionAlone() {
        val frames = (0 until 30).map { athlete(it.toDouble() * 0.1, x = 0.2f + 0.01f * it.toFloat()) }

        val despiked = cropPath(frames)
        val raw = CropPathCalculator(despikeSamples = 1).cropPath(frames = frames, renderedPixelSize = landscape)
        assertNotNull(raw)

        for (index in 6 until 24) {
            assertEquals(
                "t=${despiked.keyframes[index].time}",
                centerX(raw!!.keyframes[index].rect),
                centerX(despiked.keyframes[index].rect),
                0.002f,
            )
        }
    }

    @Test
    fun testAFrameWithNoLocatedJointIsPlacedByItsNeighbours() {
        val frames = (0 until 30).map { index ->
            if (index in 10..12) {
                frame(index.toDouble() * 0.1, emptyList())
            } else {
                athlete(index.toDouble() * 0.1, x = 0.2f + 0.015f * index.toFloat())
            }
        }

        val path = cropPath(frames)

        assertEquals(30, path.keyframes.size)
        val athleteCenterAtFrame11 = 0.2f + 0.015f * 11 + 0.01f
        assertEquals(athleteCenterAtFrame11, centerX(path.keyframes[11].rect), 0.0001f)
    }

    /**
     * A trick window's lead-in and trailing buffers often hold frames where nothing was located. Continuing the fitted
     * line into them would turn the last samples' jitter into a pan.
     */
    @Test
    fun testUnlocatedFramesBeyondTheLocatedSpanKeepAStillCropStill() {
        val jittering = (0 until 20).map { index ->
            athlete(1 + index.toDouble() * 0.1, x = if (index % 2 == 0) 0.505f else 0.495f)
        }
        val leadIn = (0 until 10).map { frame(it.toDouble() * 0.1, emptyList()) }
        val trailing = (0 until 30).map { frame(3 + it.toDouble() * 0.1, emptyList()) }

        val path = cropPath(leadIn + jittering + trailing)

        assertTrue(path.isStatic)
        assertEquals(0.51f, centerX(path.keyframes[0].rect), 0.00001f)
    }

    @Test
    fun testUnlocatedFramesBeyondTheLocatedSpanHoldTheCropAtThatEnd() {
        val moving = (0 until 20).map { athlete(it.toDouble() * 0.1, x = 0.2f + 0.015f * it.toFloat()) }
        val trailing = (0 until 20).map { frame(2 + it.toDouble() * 0.1, emptyList()) }

        val path = cropPath(moving + trailing)

        assertEquals(40, path.keyframes.size)
        val lastLocated = path.keyframes[19].rect
        for (keyframe in path.keyframes.drop(20)) {
            assertEquals("t=${keyframe.time}", lastLocated, keyframe.rect)
        }
    }

    /**
     * The last located keyframe can sit off its smoothed center, shifted to keep a sudden move in; the frames after it
     * hold that keyframe rather than stepping back to the center.
     */
    @Test
    fun testUnlocatedFramesAfterAContainedJumpHoldTheShiftedKeyframe() {
        val located = (0 until 20).map { index ->
            athlete(index.toDouble() * 0.1, x = if (index < 18) 0.3f else 0.6f)
        }
        val trailing = (0 until 10).map { frame(2 + it.toDouble() * 0.1, emptyList()) }

        val path = cropPath(located + trailing)

        assertTrue(0.62f <= path.keyframes[19].rect.maxX + 0.00001f)
        for (keyframe in path.keyframes.drop(20)) {
            assertEquals("t=${keyframe.time}", path.keyframes[19].rect, keyframe.rect)
        }
    }

    /**
     * An athlete taller than a 9:16 crop of the frame's height can hold: the crop shrinks uniformly to the frame's
     * height and keeps its ratio.
     */
    @Test
    fun testAFullHeightAthleteShrinksTheCropToTheFrame() {
        val frames = (0 until 20).map { index ->
            val x = 0.3f + 0.02f * index.toFloat()
            frame(index.toDouble() * 0.1, listOf(x to 0.05f, x + 0.05f to 0.95f))
        }

        val path = cropPath(frames)

        for (keyframe in path.keyframes) {
            assertEquals(0f, keyframe.rect.minY, 0.00001f)
            assertEquals(1f, keyframe.rect.maxY, 0.00001f)
            assertEquals(1080f * 9 / 16, keyframe.rect.width * landscape.width.toFloat(), 0.01f)
        }
    }

    /**
     * A jump moves the athlete up and down a portrait frame; the crop follows on that axis, keeps the athlete in, and
     * stops at the frame's bottom edge.
     */
    @Test
    fun testTheCropFollowsVerticalMotionWithinTheFrame() {
        val portrait = CGSize(width = 1080.0, height = 1920.0)
        val frames = (0 until 30).map { index ->
            val top = if (index < 20) 0.3f + 0.01f * index.toFloat() else 0.85f
            frame(index.toDouble() * 0.1, listOf(0.5f to top, 0.52f to top + 0.15f))
        }

        val path = cropPath(frames, portrait)

        assertFalse(path.isStatic)
        val centers = path.keyframes.take(20).map { centerY(it.rect) }
        assertTrue("$centers", centers.zipWithNext().all { (a, b) -> a < b })
        for ((frame, keyframe) in frames.zip(path.keyframes)) {
            assertTrue(keyframe.rect.maxY <= 1)
            for (point in CropRectCalculator.locatedPoints(listOf(frame))) {
                assertTrue("t=${keyframe.time}", point.y.toFloat() >= keyframe.rect.minY - 0.00001f)
                assertTrue("t=${keyframe.time}", point.y.toFloat() <= keyframe.rect.maxY + 0.00001f)
            }
        }
        assertEquals(1f, path.keyframes[29].rect.maxY, 0.00001f)
    }

    /** An athlete in the bottom-left corner pushes the padded crop past two edges at once. */
    @Test
    fun testTheCropNeverLeavesTheFrame() {
        val frames = (0 until 30).map { index ->
            val x = 0.002f * index.toFloat()
            frame(index.toDouble() * 0.1, listOf(x to 0.6f, x + 0.02f to 0.99f))
        }

        val path = cropPath(frames)

        for (keyframe in path.keyframes) {
            assertTrue(keyframe.rect.minX >= 0)
            assertTrue(keyframe.rect.maxX <= 1)
            assertTrue(keyframe.rect.minY >= 0)
            assertTrue(keyframe.rect.maxY <= 1)
        }
        assertEquals(0f, path.keyframes[0].rect.minX, 0.00001f)
        assertEquals(1f, path.keyframes[0].rect.maxY, 0.00001f)
    }

    /**
     * A wide athlete — mid-roll, say — on a portrait frame leaves the crop room above and below, so drifting down it
     * moves the crop without ever needing the containment step.
     */
    @Test
    fun testTheCropFollowsVerticalDriftThatStaysInsideIt() {
        val portrait = CGSize(width = 1080.0, height = 1920.0)
        val frames = (0 until 30).map { index ->
            val y = 0.3f + 0.005f * index.toFloat()
            frame(index.toDouble() * 0.1, listOf(0.35f to y, 0.65f to y + 0.02f))
        }

        val path = cropPath(frames, portrait)

        assertFalse(path.isStatic)
        val centers = path.keyframes.map { centerY(it.rect) }
        assertTrue("$centers", centers.zipWithNext().all { (a, b) -> a < b })
    }

    /**
     * Smoothing is measured in seconds, so the analysis granularity setting changes how often the athlete is sampled
     * and not how the crop moves.
     */
    @Test
    fun testTheSamplingRateDoesNotChangeThePath() {
        // Swift's `stride(from: 0.0, through: 4.0, by:)`: each time is start + index × interval, not a running sum.
        fun frames(interval: TimeInterval): List<PoseFrameResult> =
            generateSequence(0) { it + 1 }.map { it * interval }.takeWhile { it <= 4.0 }.map { time ->
                athlete(time, x = 0.3f + 0.2f * sin(time * 1.5).toFloat())
            }.toList()

        val coarse = cropPath(frames(0.1))
        val fine = cropPath(frames(0.05))

        for (keyframe in coarse.keyframes) {
            assertEquals("t=${keyframe.time}", centerX(keyframe.rect), centerX(fine.rect(keyframe.time)), 0.003f)
        }
    }

    @Test
    fun testFramesOutOfTimeOrderGiveTheSamePath() {
        val frames = (0 until 20).map { athlete(it.toDouble() * 0.1, x = 0.2f + 0.02f * it.toFloat()) }

        val sorted = calculator.cropPath(frames = frames, renderedPixelSize = landscape)
        val shuffled = calculator.cropPath(frames = frames.reversed(), renderedPixelSize = landscape)

        assertEquals(sorted, shuffled)
    }

    @Test
    fun testRectAtInterpolatesBetweenKeyframesAndHoldsOutsideThem() {
        val left = NormalizedRect(minX = 0f, maxX = 0.2f, minY = 0f, maxY = 0.5f)
        val right = NormalizedRect(minX = 0.4f, maxX = 0.6f, minY = 0.5f, maxY = 1f)
        val path = CropPath(
            keyframes = listOf(CropKeyframe(time = 1.0, rect = left), CropKeyframe(time = 2.0, rect = right)),
        )

        assertEquals(left, path.rect(0.0))
        assertEquals(right, path.rect(3.0))
        val halfway = path.rect(1.5)
        assertEquals(0.2f, halfway.minX, 0.00001f)
        assertEquals(0.4f, halfway.maxX, 0.00001f)
        assertEquals(0.25f, halfway.minY, 0.00001f)
        assertEquals(0.75f, halfway.maxY, 0.00001f)
    }
}
