package com.hoiekim.turnip.media

import com.hoiekim.turnip.foundation.CGSize
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * `VideoScrubBar`'s arithmetic: where a scrub lands relative to where it began (`docs/SCRUB_DESIGN.md` "Gesture
 * State"), how much of the track is filled, and the adjustable action's one-second steps.
 */
class VideoScrubBarTests {
    private val track = CGSize(300.0, 3.0)
    private val epsilon = 1e-9

    // Scrubbing

    @Test
    fun testAFullTrackWidthDragScrubsTheWholeVideo() {
        val time = VideoScrubBar.scrubTime(0.0, CGSize(300.0, 0.0), track, duration = 12.0)
        assertEquals(12.0, time, epsilon)
    }

    @Test
    fun testAHalfTrackWidthDragScrubsHalfTheVideoFromWherePlaybackStood() {
        val time = VideoScrubBar.scrubTime(2.0, CGSize(150.0, 0.0), track, duration = 12.0)
        assertEquals(8.0, time, epsilon)
    }

    @Test
    fun testATouchThatDoesNotMoveStaysPut() {
        assertEquals(5.5, VideoScrubBar.scrubTime(5.5, CGSize(0.0, 0.0), track, duration = 12.0), epsilon)
    }

    @Test
    fun testAScrubClampsToTheVideo() {
        assertEquals(0.0, VideoScrubBar.scrubTime(3.0, CGSize(-300.0, 0.0), track, duration = 12.0), epsilon)
        assertEquals(12.0, VideoScrubBar.scrubTime(10.0, CGSize(300.0, 0.0), track, duration = 12.0), epsilon)
    }

    /** Dragging upward trades reach for precision: the same sideways travel moves playback less. */
    @Test
    fun testDraggingUpwardScrubsFiner() {
        val level = VideoScrubBar.scrubTime(0.0, CGSize(60.0, 0.0), track, duration = 12.0)
        val raised = VideoScrubBar.scrubTime(0.0, CGSize(60.0, -150.0), track, duration = 12.0)
        assertTrue(raised < level)
        assertTrue(raised > 0)
    }

    @Test
    fun testAVideoWithNoDurationYetDoesNotScrub() {
        assertEquals(0.0, VideoScrubBar.scrubTime(0.0, CGSize(300.0, 0.0), track, duration = 0.0), epsilon)
    }

    // The track's fill

    @Test
    fun testTheTrackFillsWithThePlayedShare() {
        assertEquals(0.25, VideoScrubBar.fraction(3.0, 12.0), epsilon)
        assertEquals(1.0, VideoScrubBar.fraction(13.0, 12.0), epsilon)
        assertEquals(0.0, VideoScrubBar.fraction(-1.0, 12.0), epsilon)
    }

    @Test
    fun testTheTrackIsEmptyUntilTheDurationIsKnown() {
        assertEquals(0.0, VideoScrubBar.fraction(3.0, 0.0), epsilon)
    }

    // The adjustable action

    @Test
    fun testEachAdjustmentStepsOneSecond() {
        assertEquals(6.0, VideoScrubBar.adjustedTime(5.0, increment = true, duration = 12.0), epsilon)
        assertEquals(4.0, VideoScrubBar.adjustedTime(5.0, increment = false, duration = 12.0), epsilon)
    }

    @Test
    fun testAdjustmentsStopAtEitherEnd() {
        assertEquals(12.0, VideoScrubBar.adjustedTime(11.5, increment = true, duration = 12.0), epsilon)
        assertEquals(0.0, VideoScrubBar.adjustedTime(0.4, increment = false, duration = 12.0), epsilon)
    }
}
