package com.hoiekim.turnip.trickdetection

import com.hoiekim.turnip.foundation.CGSize
import com.hoiekim.turnip.foundation.TimeInterval
import com.hoiekim.turnip.pose.PoseFrameResult
import com.hoiekim.turnip.pose.PoseKeypoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TrickWindowDetectorTests {
    private val detector = TrickWindowDetector()

    // End-to-end over synthetic pose frames

    /** 15 still frames, a 6-frame slide at 2 torso lengths per frame (20 torso lengths/s), then 14 still frames. */
    @Test
    fun testDetectsASingleSustainedSlide() {
        val frames = PoseFixture.bodies(hipXPositions = singleSlidePositions)

        val windows = detector.detectWindows(signal(frames))

        assertEquals(1, windows.size)
        assertWindow(windows.firstOrNull(), start = 0.4, end = 5.0)
    }

    /**
     * A kick moves a leg, not the hips: the athlete's hip midpoint never moves here, and the kick must still read as a
     * trick.
     */
    @Test
    fun testDetectsAKickThatNeverMovesTheHips() {
        val frames = (0 until 40).map { index ->
            val kicking = index in 15 until 21
            val lift = if (kicking) (if (index % 2 == 0) -0.25f else 0f) else 0f
            PoseFixture.body(
                index = index,
                hip = 0.5f to 0.5f,
                offsets = mapOf(
                    "right_knee" to (0.1f * lift to lift),
                    "right_ankle" to (0.2f * lift to 2 * lift),
                    "left_wrist" to (0f to lift),
                    "right_wrist" to (0f to lift),
                ),
            )
        }

        val windows = detector.detectWindows(signal(frames))

        assertEquals("a kick with still hips was not detected", 1, windows.size)
    }

    /**
     * One frame where the pose lands somewhere else entirely — the model's single-person output jumping to a bystander
     * and back. The two spikes it makes last 0.2 s, under the sustained minimum, as long as smoothing does not spread
     * them across their neighbours.
     */
    @Test
    fun testIgnoresASingleGlitchedFrame() {
        val positions = MutableList(30) { 0.5f }
        positions[15] = 0.8f

        val windows = detector.detectWindows(signal(PoseFixture.bodies(hipXPositions = positions)))

        assertTrue("a one-frame glitch passed for a trick", windows.isEmpty())
    }

    /** The same failure as a one-way jump: the pose switches to another person and stays. */
    @Test
    fun testIgnoresAOneOffJumpInPosition() {
        val positions = List(15) { 0.3f } + List(15) { 0.7f }

        val windows = detector.detectWindows(signal(PoseFixture.bodies(hipXPositions = positions)))

        assertTrue("a one-off jump passed for a trick", windows.isEmpty())
    }

    /**
     * The frame in the middle of the slide loses every keypoint to blur. Without bridging it, the two unknown samples
     * around it end the burst, both halves fall under the sustained minimum, and the trick disappears.
     */
    @Test
    fun testADroppedFrameMidTrickDoesNotSplitIt() {
        val frames = PoseFixture.bodies(hipXPositions = singleSlidePositions).toMutableList()
        frames[17] = PoseFixture.body(
            index = 17,
            hip = singleSlidePositions[17] to 0.5f,
            dropped = PoseKeypoint.names.toSet(),
        )

        val windows = detector.detectWindows(signal(frames))

        assertEquals(1, windows.size)
        assertWindow(windows.firstOrNull(), start = 0.4, end = 5.0)
    }

    /**
     * Someone walking past close to the lens crosses 6% of the frame per sample — more than the far athlete's flips
     * cover — but in torso lengths it is a walk, 1.5 per second.
     */
    @Test
    fun testAPasserByAtTheLensIsNotATrick() {
        val positions = (0 until 30).map { 0.2f + it.toFloat() * 0.06f }

        val windows = detector.detectWindows(signal(PoseFixture.bodies(hipXPositions = positions, torso = 0.4f)))

        assertTrue("a close walker was read as a trick", windows.isEmpty())
    }

    // Burst rules

    @Test
    fun testIgnoresABurstShorterThanTheSustainedMinimum() {
        assertTrue(detector.detectWindows(speeds(still(30) + fast(2) + still(30))).isEmpty())
    }

    @Test
    fun testAcceptsABurstAtExactlyTheSustainedMinimum() {
        assertEquals(1, detector.detectWindows(speeds(still(30) + fast(3) + still(30))).size)
    }

    @Test
    fun testQuietAtTheMinimumSplitsTwoBursts() {
        val windows = detector.detectWindows(speeds(still(30) + fast(3) + still(10) + fast(3) + still(30)))

        assertEquals(2, windows.size)
    }

    @Test
    fun testQuietShorterThanTheMinimumMergesTwoBursts() {
        val windows = detector.detectWindows(speeds(still(30) + fast(3) + still(9) + fast(3) + still(30)))

        assertEquals(1, windows.size)
    }

    /**
     * A sample with no speed is evidence of neither motion nor rest. Counting it as quiet would cut a trick in half
     * wherever pose dropped out mid-air.
     */
    @Test
    fun testUnknownSamplesDoNotSeparateTwoBursts() {
        val windows = detector.detectWindows(speeds(still(30) + fast(3) + unknown(12) + fast(3) + still(30)))

        assertEquals(1, windows.size)
    }

    /**
     * One frame pair of lost pose inside a burst is bridged. Closing the burst there would leave two halves each under
     * the sustained minimum, and the trick would disappear.
     */
    @Test
    fun testASingleUnknownSampleDoesNotEndABurst() {
        val windows = detector.detectWindows(speeds(still(30) + fast(2) + unknown(1) + fast(2) + still(30)))

        assertEquals(1, windows.size)
        assertWindow(windows.firstOrNull(), start = 2.0, end = 3.5 + 3)
    }

    @Test
    fun testTwoConsecutiveUnknownSamplesEndABurst() {
        val windows = detector.detectWindows(speeds(still(30) + fast(2) + unknown(2) + fast(2) + still(30)))

        assertTrue(windows.isEmpty())
    }

    /**
     * The two bursts sit 1.3 s apart, but no single quiet stretch between them reaches 1 s — the blip in the middle
     * interrupts both.
     */
    @Test
    fun testMotionBetweenTwoBurstsBreaksTheQuietThatWouldSeparateThem() {
        val windows = detector.detectWindows(
            speeds(still(30) + fast(3) + still(6) + fast(1) + still(6) + fast(3) + still(30)),
        )

        assertEquals(1, windows.size)
    }

    // Measured against the athlete's own activity

    /**
     * Bouncing on a sprung floor is steady motion well above the speed floor. A burst only a little faster than it is
     * more of the same, not a trick.
     */
    @Test
    fun testABurstThatDoesNotStandOutFromSteadyActivityIsIgnored() {
        val windows = detector.detectWindows(speeds(steady(4f, 50) + steady(6f, 5) + steady(4f, 50)))

        assertTrue(windows.isEmpty())
    }

    @Test
    fun testABurstThatStandsOutFromSteadyActivityIsDetected() {
        val windows = detector.detectWindows(speeds(steady(4f, 50) + steady(10f, 5) + steady(4f, 50)))

        assertEquals(1, windows.size)
        assertWindow(windows.firstOrNull(), start = 4.0, end = 5.5 + 3)
    }

    /**
     * Below the floor nothing counts, however still the athlete was before: a still athlete's keypoint jitter over a
     * near-zero median would otherwise read as a burst.
     */
    @Test
    fun testSpeedsAtOrBelowTheFloorNeverCount() {
        val floor = detector.minimumSpeed

        assertTrue(detector.detectWindows(speeds(still(30) + steady(floor, 5) + still(30))).isEmpty())
        assertEquals(1, detector.detectWindows(speeds(still(30) + steady(floor + 0.5f, 5) + still(30))).size)
    }

    /**
     * Mid-trick moments that read slower than the peak (the top of a flip, a plant between two kicks) stay inside the
     * burst while they hold above the exit ratio.
     */
    @Test
    fun testABurstHoldsThroughASlowerMomentAboveTheExitRatio() {
        // Over a steady 4, a 7 is 1.75x: under the 2x entry ratio, over the 1.4x exit ratio.
        val burst = steady(10f, 2) + steady(7f, 2) + steady(10f, 2)

        val windows = detector.detectWindows(speeds(steady(4f, 50) + burst + steady(4f, 50)))

        assertEquals(1, windows.size)
        assertWindow(windows.firstOrNull(), start = 4.0, end = 5.6 + 3)
    }

    /**
     * A known limitation, pinned so that changing it is a decision: a burst holding one speed for longer than about
     * `baselineHalfWindow` fills most of its own baseline window and stops standing out from it. Four seconds still
     * reads as a trick; six seconds reads as the athlete's normal activity. Capping the baseline at an activity level
     * would keep long bursts, but no labelled footage yet has a burst that long to choose the cap from.
     */
    @Test
    fun testAUniformBurstLongerThanTheBaselineHalfWindowIsLost() {
        assertEquals(1, detector.detectWindows(speeds(still(60) + fast(40) + still(60))).size)
        assertTrue(detector.detectWindows(speeds(still(60) + fast(60) + still(60))).isEmpty())
    }

    // Sample rate

    /** Every threshold is a duration, so the same signal sampled three times as densely detects the same window. */
    @Test
    fun testDurationsDoNotDependOnTheSampleRate() {
        val tenPerSecond = detector.detectWindows(speeds(still(30) + fast(5) + still(30)))
        val thirtyPerSecond = detector.detectWindows(speeds(still(90) + fast(15) + still(90), interval = 1.0 / 30))

        assertEquals(1, tenPerSecond.size)
        assertEquals(1, thirtyPerSecond.size)
        assertWindow(thirtyPerSecond.firstOrNull(), start = tenPerSecond[0].startTime, end = tenPerSecond[0].endTime)
    }

    /**
     * 0.2 s of motion is under the 0.3 s minimum at any rate — six samples at 30 per second are not "sustained" just
     * because six is more than three.
     */
    @Test
    fun testTheSustainedMinimumIsADurationNotASampleCount() {
        val windows = detector.detectWindows(speeds(still(90) + fast(6) + still(90), interval = 1.0 / 30))

        assertTrue(windows.isEmpty())
    }

    // Window bounds

    @Test
    fun testExpandsEachWindowByItsOwnLeadingAndTrailingBuffer() {
        val samples = speeds(still(30) + fast(3) + still(30))

        val unbuffered = TrickWindowDetector(leadingBufferSeconds = 0.0, trailingBufferSeconds = 0.0)
            .detectWindows(samples)
        val buffered = detector.detectWindows(samples)

        assertWindow(unbuffered.firstOrNull(), start = 3.0, end = 3.3)
        // The trailing buffer is larger, so a detected trick keeps playing well past the moment its motion goes quiet
        // instead of cutting at the landing.
        assertWindow(buffered.firstOrNull(), start = 2.0, end = 6.3)
    }

    @Test
    fun testClampsTheLeadingBufferAtTheStartOfTheVideo() {
        val windows = detector.detectWindows(speeds(fast(3) + still(30)))

        assertWindow(windows.firstOrNull(), start = 0.0, end = 3.3)
    }

    @Test
    fun testAnEmptySignalProducesNoWindows() {
        assertTrue(detector.detectWindows(emptyList()).isEmpty())
    }

    // Fixtures

    private val singleSlidePositions = PoseFixture.slide(
        quietFrames = 15,
        start = 0.2f,
        perFrame = 0.2f,
        movingFrames = 6,
        tailFrames = 14,
    )

    private fun signal(frames: List<PoseFrameResult>): List<MotionSample> =
        MotionSignalBuilder.buildSignal(frames = frames, renderedPixelSize = CGSize(width = 1000.0, height = 1000.0))

    /**
     * A signal built directly from speeds, so a burst rule can be exercised without routing pose fixtures through the
     * signal builder.
     */
    private fun speeds(values: List<Float?>, interval: TimeInterval = PoseFixture.frameInterval): List<MotionSample> =
        values.mapIndexed { index, speed ->
            MotionSample(
                startTime = index.toDouble() * interval,
                endTime = (index + 1).toDouble() * interval,
                speed = speed,
            )
        }

    private fun still(count: Int): List<Float?> = List(count) { 0f }

    private fun fast(count: Int): List<Float?> = List(count) { 8f }

    private fun steady(speed: Float, count: Int): List<Float?> = List(count) { speed }

    private fun unknown(count: Int): List<Float?> = List(count) { null }

    private fun assertWindow(window: TrickWindow?, start: TimeInterval, end: TimeInterval) {
        assertNotNull("expected a window", window)
        assertEquals(start, window!!.startTime, 0.0001)
        assertEquals(end, window.endTime, 0.0001)
    }

    /**
     * The builders of the pose part's `PoseFixture` test helper this file uses, copied privately so it compiles
     * without that part: synthetic `PoseFrameResult`s, no video and no model.
     */
    private object PoseFixture {
        /** 30 fps sampled at the pipeline's stride of 3. */
        const val frameInterval: TimeInterval = 0.1

        /**
         * Where each joint of a standing athlete sits relative to the hip midpoint, in torso lengths (shoulder midpoint
         * to hip midpoint), y down.
         */
        val standingLayout: Map<String, Pair<Float, Float>> = mapOf(
            "nose" to (0f to -1.4f), "left_eye" to (-0.1f to -1.5f), "right_eye" to (0.1f to -1.5f),
            "left_ear" to (-0.2f to -1.45f), "right_ear" to (0.2f to -1.45f),
            "left_shoulder" to (-0.4f to -1f), "right_shoulder" to (0.4f to -1f),
            "left_elbow" to (-0.5f to -0.5f), "right_elbow" to (0.5f to -0.5f),
            "left_wrist" to (-0.5f to 0f), "right_wrist" to (0.5f to 0f),
            "left_hip" to (-0.25f to 0f), "right_hip" to (0.25f to 0f),
            "left_knee" to (-0.25f to 0.9f), "right_knee" to (0.25f to 0.9f),
            "left_ankle" to (-0.25f to 1.8f), "right_ankle" to (0.25f to 1.8f),
        )

        /**
         * A whole athlete with every joint confident, laid out around the hip midpoint [hip] with a torso [torso] long
         * in normalized units. [offsets] moves single joints off the standing layout, in normalized units (a kick moves
         * a leg, not the hips); [dropped] puts joints below the confidence threshold.
         */
        fun body(
            index: Int,
            hip: Pair<Float, Float>,
            torso: Float = 0.1f,
            offsets: Map<String, Pair<Float, Float>> = emptyMap(),
            dropped: Set<String> = emptySet(),
            interval: TimeInterval = frameInterval,
        ): PoseFrameResult {
            val keypoints = PoseKeypoint.names.map { name ->
                val layout = standingLayout[name] ?: (0f to 0f)
                val offset = offsets[name] ?: (0f to 0f)
                PoseKeypoint(
                    name = name,
                    y = hip.second + layout.second * torso + offset.second,
                    x = hip.first + layout.first * torso + offset.first,
                    confidence = if (name in dropped) 0.05f else 0.9f,
                )
            }
            return PoseFrameResult(
                frameIndex = index * 3,
                timestamp = index.toDouble() * interval,
                keypoints = keypoints,
            )
        }

        /** One whole-body frame per hip x position, y fixed. */
        fun bodies(
            hipXPositions: List<Float>,
            torso: Float = 0.1f,
            interval: TimeInterval = frameInterval,
        ): List<PoseFrameResult> = hipXPositions.mapIndexed { index, x ->
            body(index = index, hip = x to 0.5f, torso = torso, interval = interval)
        }

        /** Positions for a quiet head, a constant-speed slide, then a quiet tail. */
        fun slide(quietFrames: Int, start: Float, perFrame: Float, movingFrames: Int, tailFrames: Int): List<Float> {
            val moving = (1..movingFrames).map { start + perFrame * it.toFloat() }
            return List(quietFrames) { start } + moving + List(tailFrames) { moving[moving.size - 1] }
        }
    }
}

class TrickWindowClampedTests {
    @Test
    fun testClampsEndToTheDuration() {
        assertEquals(
            TrickWindow(startTime = 4.0, endTime = 6.0),
            TrickWindow(startTime = 4.0, endTime = 9.0).clamped(6.0),
        )
    }

    @Test
    fun testFloorsStartAtZero() {
        assertEquals(
            TrickWindow(startTime = 0.0, endTime = 3.0),
            TrickWindow(startTime = -1.0, endTime = 3.0).clamped(6.0),
        )
    }

    @Test
    fun testLeavesAWindowInsideTheAssetAlone() {
        val window = TrickWindow(startTime = 1.0, endTime = 3.0)
        assertEquals(window, window.clamped(6.0))
    }

    @Test
    fun testReturnsNilWhenNothingLiesInsideTheAsset() {
        assertNull(TrickWindow(startTime = 7.0, endTime = 9.0).clamped(6.0))
        assertNull(TrickWindow(startTime = 6.0, endTime = 9.0).clamped(6.0))
    }
}
