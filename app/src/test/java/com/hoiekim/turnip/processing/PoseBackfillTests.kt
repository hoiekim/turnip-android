package com.hoiekim.turnip.processing

import com.hoiekim.turnip.foundation.TimeInterval
import com.hoiekim.turnip.pose.PoseFrameResult
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The grid arithmetic that decides which file times Processing samples for a take the camera scored live in part,
 * and how those samples merge back in. All at the shipped 10 samples/s.
 */
class PoseBackfillTests {
    private val interval = 0.1

    // Wanted times

    /** Live spacing jitters by up to a capture frame around the grid; that is not a gap. */
    @Test
    fun testJitterAroundTheGridLeavesNothingToSample() {
        val atTwentyFourFPS = listOf(0.0, 0.125, 0.2083, 0.3333, 0.4167, 0.5)
        assertTimes(PoseBackfill.wantedTimes(atTwentyFourFPS, interval, 0.55), emptyList())
    }

    /** Shed samples leave a hole; it is filled on the grid of the sample before it. */
    @Test
    fun testAMidTakeGapIsFilledOnTheLiveGrid() {
        val scored = listOf(0.0, 0.1, 0.2, 0.6, 0.7)
        assertTimes(PoseBackfill.wantedTimes(scored, interval, 0.75), listOf(0.3, 0.4, 0.5))
    }

    /** A stretch at the halved thermal rate is a gap between every pair of samples. */
    @Test
    fun testAHalvedRateStretchIsFilledBackToTheFullRate() {
        val scored = listOf(0.0, 0.2, 0.4, 0.6)
        assertTimes(PoseBackfill.wantedTimes(scored, interval, 0.65), listOf(0.1, 0.3, 0.5))
    }

    /**
     * A gap that ends off the grid, as after the frame gate re-anchors, stops more than half an interval short of the
     * sample after it.
     */
    @Test
    fun testAGapStopsShortOfAnOffGridSampleAfterIt() {
        val scored = listOf(0.0, 0.1, 0.35)
        assertTimes(PoseBackfill.wantedTimes(scored, interval, 0.4), listOf(0.2))
    }

    /** A thermal stop or a drain cut short leaves the tail; it is filled to the end of the file. */
    @Test
    fun testTheTailIsFilledToTheEndOfTheFile() {
        val scored = listOf(0.0, 0.1, 0.2)
        assertTimes(PoseBackfill.wantedTimes(scored, interval, 0.55), listOf(0.3, 0.4, 0.5))
    }

    /**
     * A tail time past the file's last frame has no frame to sample, and asking for it every time would keep a take
     * scored whole from ever reading as whole. Real frames up to the last stay.
     */
    @Test
    fun testNothingIsAskedForPastTheFilesLastFrame() {
        // 29.97 fps at 10 a second: the tail lands a hair short of the end.
        val ntsc = 1 / 29.97
        assertTimes(PoseBackfill.sampleable(listOf(3.3, 3.4, 3.5 - 0.0001), 3.5, ntsc), listOf(3.3, 3.4))
        // 25 fps at 10 a second: it lands half a frame short, between the last frame's start and the end.
        assertTimes(PoseBackfill.sampleable(listOf(3.38, 3.48), 3.5, 0.04), listOf(3.38))
        // The last frame's own start is a frame, float noise and all.
        assertTimes(PoseBackfill.sampleable(listOf(3.4000000000000004), 3.5, 0.1), listOf(3.4))
        assertTimes(PoseBackfill.sampleable(listOf(3.4999), 3.5, 0.0), listOf(3.4999))
    }

    @Test
    fun testTheHeadIsFilledBackwardFromTheFirstSample() {
        assertTimes(PoseBackfill.wantedTimes(listOf(0.35, 0.45), interval, 0.5), listOf(0.05, 0.15, 0.25))
        assertTimes(PoseBackfill.wantedTimes(listOf(0.04, 0.14), interval, 0.2), emptyList())
    }

    @Test
    fun testNoScoredSamplesMeansTheWholeTake() {
        assertTimes(PoseBackfill.wantedTimes(emptyList(), interval, 0.35), listOf(0.0, 0.1, 0.2, 0.3))
    }

    // Merge

    /**
     * A file frame lands at or after the time it was wanted for, so one can end up a few milliseconds from the live
     * sample after its gap. Kept, it would put a few milliseconds of keypoint jitter under the motion signal's divide.
     */
    @Test
    fun testABackfilledFrameCrowdingALiveSampleIsDropped() {
        val merged = PoseBackfill.merged(
            live = listOf(frame(0.7), frame(0.9)),
            backfilled = listOf(frame(0.8), frame(0.896)),
            interval = interval,
        )
        assertTimes(merged.map { it.timestamp }, listOf(0.7, 0.8, 0.9))
    }

    @Test
    fun testMergedFramesAreInTimestampOrder() {
        val merged = PoseBackfill.merged(
            live = listOf(frame(0.0), frame(0.4)),
            backfilled = listOf(frame(0.3), frame(0.1), frame(0.2)),
            interval = interval,
        )
        assertTimes(merged.map { it.timestamp }, listOf(0.0, 0.1, 0.2, 0.3, 0.4))
    }

    // Helpers

    private fun frame(timestamp: TimeInterval): PoseFrameResult =
        PoseFrameResult(frameIndex = 0, timestamp = timestamp, keypoints = emptyList())

    private fun assertTimes(actual: List<TimeInterval>, expected: List<TimeInterval>) {
        assertEquals("got $actual", expected.size, actual.size)
        for ((value, want) in actual.zip(expected)) {
            assertEquals("got $actual", want, value, 1e-9)
        }
    }
}
