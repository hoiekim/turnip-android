package com.hoiekim.turnip.processing

/**
 * Which of a run's progress reports a screen reader actually hears.
 *
 * The pipeline reports once per processed frame — hundreds of times in a run — and TalkBack speaks announcements
 * in sequence rather than coalescing them, so posting every report would bury the screen's own controls under
 * minutes of speech. A report is spoken only when the run crosses into a new quarter of its length, which is the
 * "sparingly" that `docs/ACCESSIBILITY.md` asks of progress.
 */
object ProcessingAnnouncements {
    /** How many equal parts a run of known length is divided into for speech. */
    const val milestoneCount = 4

    /** What a report says, and the milestone that answer consumes. */
    data class Announcement(val message: String, val milestone: Int)

    /**
     * The quarter [progress] lands in, or null when the track reported no frame rate and the run therefore has no
     * length to cross quarters of.
     */
    fun milestone(progress: ProcessingProgress): Int? {
        val fraction = progress.fraction ?: return null
        return minOf((fraction * milestoneCount).toInt(), milestoneCount - 1)
    }

    /**
     * What [progress] should say, and the milestone that answer consumes, or null to stay silent. [lastAnnounced]
     * is the milestone already spoken in this run, null before the first report.
     *
     * A run whose length is unknown has no quarters, so it speaks its first report and then stays quiet until the
     * run ends — a bare frame counter repeated every frame carries no information a listener can act on.
     */
    fun progressAnnouncement(progress: ProcessingProgress, lastAnnounced: Int?): Announcement? {
        val milestone = milestone(progress)
            ?: return if (lastAnnounced == null) Announcement(progress.label, 0) else null
        if (lastAnnounced == null) return Announcement(progress.label, milestone)
        if (milestone <= lastAnnounced) return null
        return Announcement(progress.label, milestone)
    }

    /**
     * What a failed run says. [message] is the error the screen already shows, so a listener hears the same reason
     * a reader sees rather than a generic failure.
     */
    fun failureAnnouncement(message: String): String = "Analysis failed. $message"
}
