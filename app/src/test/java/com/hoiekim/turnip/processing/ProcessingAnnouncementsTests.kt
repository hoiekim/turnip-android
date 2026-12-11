package com.hoiekim.turnip.processing

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The pipeline reports once per processed frame, so the throttle is the whole point of this policy: a regression
 * that speaks every report is silent at compile time and turns the Processing screen into minutes of uninterruptible
 * speech. Each case therefore pins the milestone a report consumes, not just whether it spoke.
 */
class ProcessingAnnouncementsTests {
    @Test
    fun testTheFirstReportSpeaksEvenAtTheStartOfTheRun() {
        val spoken = ProcessingAnnouncements.progressAnnouncement(
            ProcessingProgress(frame = 1, totalFrames = 1200), lastAnnounced = null,
        )

        assertEquals("Analyzing frame 1 of 1200", spoken?.message)
        assertEquals(0, spoken?.milestone)
    }

    @Test
    fun testReportsInsideTheQuarterAlreadySpokenStaySilent() {
        for (frame in listOf(2, 100, 299)) {
            assertNull(
                "frame $frame is still in the first quarter and must not speak again",
                ProcessingAnnouncements.progressAnnouncement(
                    ProcessingProgress(frame = frame, totalFrames = 1200), lastAnnounced = 0,
                ),
            )
        }
    }

    @Test
    fun testCrossingIntoANewQuarterSpeaks() {
        val crossings = listOf(300 to 1, 600 to 2, 900 to 3)
        for ((frame, milestone) in crossings) {
            val spoken = ProcessingAnnouncements.progressAnnouncement(
                ProcessingProgress(frame = frame, totalFrames = 1200), lastAnnounced = milestone - 1,
            )

            assertEquals("frame $frame", milestone, spoken?.milestone)
            assertEquals("frame $frame", "Analyzing frame $frame of 1200", spoken?.message)
        }
    }

    /**
     * A run of known length crosses three quarters after its first report, so a full run speaks four times — the
     * ceiling this policy exists to hold.
     */
    @Test
    fun testAFullRunOfKnownLengthSpeaksFourTimes() {
        var lastAnnounced: Int? = null
        var spokenCount = 0
        for (frame in 1..1200) {
            val progress = ProcessingProgress(frame = frame, totalFrames = 1200)
            val spoken = ProcessingAnnouncements.progressAnnouncement(progress, lastAnnounced) ?: continue
            lastAnnounced = spoken.milestone
            spokenCount += 1
        }

        assertEquals(4, spokenCount)
        assertEquals(ProcessingAnnouncements.milestoneCount - 1, lastAnnounced)
    }

    /**
     * The last frame lands on a fraction of exactly 1, which is one past the final quarter's index — unclamped it
     * would be a fifth milestone and a fifth announcement.
     */
    @Test
    fun testTheCompletedFractionClampsIntoTheFinalQuarter() {
        assertEquals(
            ProcessingAnnouncements.milestoneCount - 1,
            ProcessingAnnouncements.milestone(ProcessingProgress(frame = 1200, totalFrames = 1200)),
        )
        assertNull(
            ProcessingAnnouncements.progressAnnouncement(
                ProcessingProgress(frame = 1200, totalFrames = 1200), lastAnnounced = 3,
            ),
        )
    }

    /**
     * The denominator is estimated from an average frame rate, so a variable-frame-rate capture overruns it and
     * `fraction` clamps several reports onto the final quarter.
     */
    @Test
    fun testAnOverrunningCountDoesNotSpeakAgain() {
        assertNull(
            ProcessingAnnouncements.progressAnnouncement(
                ProcessingProgress(frame = 1412, totalFrames = 1200), lastAnnounced = 3,
            ),
        )
    }

    @Test
    fun testAReportBehindTheQuarterAlreadySpokenStaysSilent() {
        assertNull(
            ProcessingAnnouncements.progressAnnouncement(
                ProcessingProgress(frame = 300, totalFrames = 1200), lastAnnounced = 3,
            ),
        )
    }

    /**
     * A track that reports no frame rate has no quarters to cross, so it announces that the run started and then
     * leaves the listener alone; a bare frame counter repeated every frame carries nothing to act on.
     */
    @Test
    fun testAnUnknownLengthSpeaksOnceAndThenStaysSilent() {
        val first = ProcessingAnnouncements.progressAnnouncement(
            ProcessingProgress(frame = 42, totalFrames = null), lastAnnounced = null,
        )
        assertEquals("Analyzing frame 42…", first?.message)
        assertEquals(0, first?.milestone)

        assertNull(
            ProcessingAnnouncements.progressAnnouncement(
                ProcessingProgress(frame = 900, totalFrames = null), lastAnnounced = 0,
            ),
        )
        assertNull(ProcessingAnnouncements.milestone(ProcessingProgress(frame = 42, totalFrames = null)))
    }

    @Test
    fun testTheFailureAnnouncementCarriesTheReasonTheScreenShows() {
        assertEquals(
            "Analysis failed. The video couldn't be read.",
            ProcessingAnnouncements.failureAnnouncement(message = "The video couldn't be read."),
        )
    }
}
