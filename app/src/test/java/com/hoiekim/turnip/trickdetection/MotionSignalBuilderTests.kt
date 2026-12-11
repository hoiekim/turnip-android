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

class MotionSignalBuilderTests {
    /**
     * Square, so a normalized unit is the same number of pixels on both axes: the fixtures' default 0.1 torso is
     * 100 px.
     */
    private val square = CGSize(width = 1000.0, height = 1000.0)

    // Units

    @Test
    fun testAStillAthleteReadsZero() {
        val samples = build(PoseFixture.bodies(hipXPositions = listOf(0.5f, 0.5f, 0.5f, 0.5f)))

        assertEquals(3, samples.size)
        for (sample in samples) {
            assertEquals(0f, sample.speed!!, 0.0001f)
        }
    }

    /** 10 px per 0.1 s against a 100 px torso is one torso length per second. */
    @Test
    fun testSpeedIsInTorsoLengthsPerSecond() {
        val samples = build(PoseFixture.bodies(hipXPositions = (0 until 6).map { 0.5f + it.toFloat() * 0.01f }))

        for (sample in samples) {
            assertEquals(1f, sample.speed!!, 0.0001f)
        }
    }

    /** The same move filmed from four times further away covers a quarter of the frame — and reads the same. */
    @Test
    fun testTheSameMotionReadsTheSameNearAndFar() {
        val far = build(
            PoseFixture.bodies(hipXPositions = (0 until 6).map { 0.5f + it.toFloat() * 0.025f }, torso = 0.05f),
        )
        val near = build(
            PoseFixture.bodies(hipXPositions = (0 until 6).map { 0.2f + it.toFloat() * 0.1f }, torso = 0.2f),
        )

        for ((farSample, nearSample) in far.zip(near)) {
            assertEquals(5f, farSample.speed!!, 0.0001f)
            assertEquals(5f, nearSample.speed!!, 0.0001f)
        }
    }

    /**
     * In a portrait frame a normalized unit is 1920 px down but 1080 px across. Measured in frame fractions, a jump
     * would read 1.78x slower than the same pixels of sideways travel.
     */
    @Test
    fun testUpAndSidewaysReadAlikeInAPortraitFrame() {
        val portrait = CGSize(width = 1080.0, height = 1920.0)
        val pixelsPerFrame = 54f
        val sideways = (0 until 6).map { index ->
            PoseFixture.body(index = index, hip = (0.3f + index.toFloat() * pixelsPerFrame / 1080) to 0.5f)
        }
        val upward = (0 until 6).map { index ->
            PoseFixture.body(index = index, hip = 0.5f to (0.6f - index.toFloat() * pixelsPerFrame / 1920))
        }

        val sidewaysSpeed = MotionSignalBuilder.buildSignal(frames = sideways, renderedPixelSize = portrait)[2].speed
        val upwardSpeed = MotionSignalBuilder.buildSignal(frames = upward, renderedPixelSize = portrait)[2].speed
        assertNotNull(sidewaysSpeed)
        assertNotNull(upwardSpeed)

        assertEquals(upwardSpeed!!, sidewaysSpeed!!, 0.0001f)
        assertTrue(upwardSpeed > 0)
    }

    /** Every located joint counts, so a leg moving under still hips is motion. */
    @Test
    fun testLimbMotionCountsWithoutHipTravel() {
        val frames = (0 until 6).map { index ->
            PoseFixture.body(
                index = index,
                hip = 0.5f to 0.5f,
                offsets = mapOf(
                    "right_knee" to (0f to -0.05f * index.toFloat()),
                    "right_ankle" to (0f to -0.1f * index.toFloat()),
                ),
            )
        }

        val speed = build(frames)[2].speed
        assertNotNull(speed)

        // 50 px + 100 px of the 17 joints' travel per 0.1 s, over a 100 px torso.
        assertEquals(150f / 17 / 100 / 0.1f, speed!!, 0.0001f)
    }

    // Unknown motion

    /** Two frames in a row with five joints: too few to measure, and too long a stretch to bridge. */
    @Test
    fun testAPairWithFewerThanSixSharedJointsIsUnknown() {
        val keep = setOf("left_shoulder", "right_shoulder", "left_hip", "right_hip", "nose")
        val frames = (0 until 6).map { index ->
            PoseFixture.body(
                index = index,
                hip = 0.5f to 0.5f,
                dropped = if (index in 2..3) PoseKeypoint.names.toSet() - keep else emptySet(),
            )
        }

        val samples = build(frames)

        assertNotNull(samples[0].speed)
        assertNull("five joints were enough to measure", samples[1].speed)
        assertNull("five joints were enough to measure", samples[2].speed)
        assertNull("five joints were enough to measure", samples[3].speed)
        assertNotNull(samples[4].speed)
    }

    /**
     * Legs passing close to the lens have no torso in view, so nothing tells their size and their motion stays
     * unknown — rather than reading as fast because they fill the frame.
     */
    @Test
    fun testABodyWithNoTorsoInViewHasUnknownSpeed() {
        val frames = (0 until 6).map { index ->
            PoseFixture.body(
                index = index,
                hip = (0.2f + index.toFloat() * 0.1f) to 0.5f,
                dropped = setOf("left_shoulder", "right_shoulder"),
            )
        }

        assertTrue(build(frames).all { it.speed == null })
    }

    /**
     * A torso lost for a moment — a shoulder hidden mid-turn — keeps the scale its neighbours measured, so the motion
     * through it is still measured.
     */
    @Test
    fun testTheScaleHoldsThroughABriefTorsoLoss() {
        val frames = (0 until 9).map { index ->
            PoseFixture.body(
                index = index,
                hip = (0.3f + index.toFloat() * 0.01f) to 0.5f,
                dropped = if (index in 3..5) setOf("left_shoulder") else emptySet(),
            )
        }

        assertTrue(build(frames).all { it.speed != null })
    }

    // Pose-model artifacts

    /**
     * Pose models trade left and right labels when an athlete turns side-on. A still athlete whose labels cross reads
     * as still, not as every limb jumping across the body.
     */
    @Test
    fun testCrossedLeftRightLabelsOnAStillAthleteReadAsStill() {
        val torso = 0.1f
        val crossed = mutableMapOf<String, Pair<Float, Float>>()
        for ((name, position) in PoseFixture.standingLayout) {
            val mirror = when {
                name.startsWith("left_") -> "right_" + name.drop(5)
                name.startsWith("right_") -> "left_" + name.drop(6)
                else -> name
            }
            val other = PoseFixture.standingLayout[mirror] ?: continue
            crossed[name] = ((other.first - position.first) * torso) to ((other.second - position.second) * torso)
        }
        val frames = (0 until 4).map { index ->
            PoseFixture.body(
                index = index,
                hip = 0.5f to 0.5f,
                torso = torso,
                offsets = if (index == 2) crossed else emptyMap(),
            )
        }

        for (sample in build(frames)) {
            assertEquals(0f, sample.speed!!, 0.0001f)
        }
    }

    /**
     * A one-off jump — the single-person pose landing on someone else and staying — is one raw sample. The median
     * drops it, where a moving average would spread it over three samples — exactly enough to pass for sustained
     * motion.
     */
    @Test
    fun testAOneOffJumpIsSmoothedAway() {
        val positions = List(6) { 0.3f } + List(6) { 0.7f }

        for (sample in build(PoseFixture.bodies(hipXPositions = positions))) {
            assertEquals(0f, sample.speed!!, 0.0001f)
        }
    }

    /**
     * The median spans a fixed duration, so at 30 samples per second a 0.1 s flicker is dropped the way a single
     * sample is at 10.
     */
    @Test
    fun testTheMedianSpansAFixedDurationAtAnySampleRate() {
        val interval = 1.0 / 30
        val positions = List(10) { 0.5f } + listOf(0.6f, 0.7f, 0.8f) + List(10) { 0.8f }
        val frames = positions.mapIndexed { index, x ->
            PoseFixture.body(index = index, hip = x to 0.5f, interval = interval)
        }

        for (sample in MotionSignalBuilder.buildSignal(frames = frames, renderedPixelSize = square)) {
            assertEquals(0f, sample.speed!!, 0.0001f)
        }
    }

    @Test
    fun testSpeedDoesNotDependOnTheSampleRate() {
        val tenPerSecond = build(PoseFixture.bodies(hipXPositions = (0 until 6).map { 0.5f + it.toFloat() * 0.03f }))
        val thirtyPerSecond = build(
            PoseFixture.bodies(hipXPositions = (0 until 18).map { 0.5f + it.toFloat() * 0.01f }, interval = 1.0 / 30),
        )

        assertEquals(3f, tenPerSecond[2].speed!!, 0.0001f)
        assertEquals(3f, thirtyPerSecond[8].speed!!, 0.0001f)
    }

    /**
     * One frame that lost every joint, mid-motion: the frames either side of it are measured against each other, and
     * both samples touching it take that speed.
     */
    @Test
    fun testASingleFrameDropoutIsBridgedFromItsNeighbours() {
        val frames = (0 until 7).map { index ->
            PoseFixture.body(
                index = index,
                hip = (0.3f + index.toFloat() * 0.01f) to 0.5f,
                dropped = if (index == 3) PoseKeypoint.names.toSet() else emptySet(),
            )
        }

        for (sample in build(frames)) {
            assertEquals(1f, sample.speed!!, 0.0001f)
        }
    }

    // Shape of the signal

    /**
     * Filling a gap would hand peak detection a speed for a frame pair where the athlete was never located. Two
     * missing frames in a row are a gap, not a dropout to bridge.
     */
    @Test
    fun testGapsSurviveSmoothing() {
        val frames = (0 until 7).map { index ->
            PoseFixture.body(
                index = index,
                hip = (0.3f + index.toFloat() * 0.01f) to 0.5f,
                dropped = if (index in 3..4) PoseKeypoint.names.toSet() else emptySet(),
            )
        }

        val samples = build(frames)

        assertNotNull(samples[1].speed)
        assertNull(samples[2].speed)
        assertNull(samples[3].speed)
        assertNull(samples[4].speed)
        assertNotNull(samples[5].speed)
    }

    @Test
    fun testSampleTimesSpanTheFramePairTheyMeasure() {
        val samples = build(PoseFixture.bodies(hipXPositions = listOf(0.1f, 0.2f, 0.3f)))

        assertEquals("n frames yield n-1 samples", 2, samples.size)
        assertEquals(0.0, samples[0].startTime, 0.0001)
        assertEquals(0.1, samples[0].endTime, 0.0001)
        assertEquals(0.1, samples[1].startTime, 0.0001)
        assertEquals(0.2, samples[1].endTime, 0.0001)
    }

    @Test
    fun testFewerThanTwoFramesProduceNoSamples() {
        assertTrue(build(emptyList()).isEmpty())
        assertTrue(build(PoseFixture.bodies(hipXPositions = listOf(0.5f))).isEmpty())
    }

    private fun build(frames: List<PoseFrameResult>): List<MotionSample> =
        MotionSignalBuilder.buildSignal(frames = frames, renderedPixelSize = square)

    /**
     * The whole-body builders of the pose part's `PoseFixture` test helper this file uses, copied privately so it
     * compiles without that part: synthetic `PoseFrameResult`s, no video and no model.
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
         * in normalized units. [offsets] moves single joints off the standing layout, in normalized units; [dropped]
         * puts joints below the confidence threshold.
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
    }
}
