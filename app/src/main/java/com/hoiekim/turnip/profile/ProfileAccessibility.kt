package com.hoiekim.turnip.profile

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.time.temporal.TemporalAccessor
import java.util.Locale

/**
 * What the Profile says out loud, and what its cards and rows are called (`docs/ACCESSIBILITY.md` § "Profile"). A
 * progress bar's fill and a grid's tiles are otherwise visual only; their words live here, as plain functions, so the
 * wording is assertable.
 */
object ProfileAccessibility {
    fun clipCount(count: Int): String = if (count == 1) "1 clip" else "$count clips"

    /** The removal confirmation's question (`libraryClipRemovalDialog`): "Delete 3 clips?". */
    fun removalTitle(count: Int): String = if (count == 1) "Delete this clip?" else "Delete $count clips?"

    fun needsANameLabel(count: Int): String = "Needs a name, ${clipCount(count)}"

    fun galleryRowLabel(title: String, count: Int): String = "$title, ${clipCount(count)}"

    /** The gallery menu's value: whose clips it shows, then how it groups them, "Me, by date and trick". */
    fun galleryOptionsValue(filter: TrickGallery.Filter, grouping: TrickGallery.Grouping): String {
        val whose = if (filter == TrickGallery.Filter.mine) "Me" else "Someone else"
        return "$whose, ${groupingValue(grouping).lowercase(Locale.getDefault())}"
    }

    /** The gallery's grouping: "By date and trick". */
    fun groupingValue(grouping: TrickGallery.Grouping): String = when {
        grouping.byDate && grouping.byTrick -> "By date and trick"
        grouping.byDate -> "By date"
        grouping.byTrick -> "By trick"
        else -> "Not grouped"
    }

    /** A gallery day, as its heading or row says it and a clip's tile does: "1 Dec 2026" (the locale's medium date). */
    fun galleryDay(day: LocalDate): String = abbreviated(day)

    /** A gallery row's name: its trick, else its day, else "All tricks". A day heading above it names its day. */
    fun galleryRowTitle(row: TrickGallery.Row): String =
        row.trick?.title ?: galleryTitle(trick = null, day = row.scope.day)

    /**
     * The title of the grid a gallery row opens, which has no heading above it: its trick and its day,
     * "Gainer · 1 Dec 2026", or whichever of the two it has, or "All tricks".
     */
    fun galleryTitle(trick: Trick?, day: LocalDate?): String {
        val parts = listOfNotNull(trick?.title, day?.let { galleryDay(it) })
        return if (parts.isEmpty()) "All tricks" else parts.joinToString(" · ")
    }

    fun levelCardLabel(progress: TrickProgress): String = "${progress.trick.title}, level ${progress.level}"

    /** The figures the level card's bar draws: "2 of 3 sessions to level 3". */
    fun levelCardValue(progress: TrickProgress): String {
        val next = progress.nextLevel ?: return "Top level"
        return "${progress.sessions} of ${next.sessions} sessions to level ${next.level}"
    }

    fun repsCardLabel(progress: TrickProgress, milestone: Int): String = "${progress.trick.title}, $milestone reps"

    /** The figures the reps card's bar draws: "14 of 50 reps". */
    fun repsCardValue(progress: TrickProgress): String {
        val next = progress.nextRepMilestone ?: return "Top milestone"
        return "${progress.reps} of $next reps"
    }

    /** An achievements page tile's reps line: the highest milestone shown, "50 reps". */
    fun repsHeadline(progress: TrickProgress): String =
        progress.repMilestone?.let { "$it reps" } ?: "No rep milestone yet"

    /**
     * An achievements page tile's days: "First 3 Oct 2026 · Last 12 Nov 2026", or "Practiced 3 Oct 2026" when
     * they're one day in [zone]; `null` once every clip of the trick has gone. The dates are written in the device's
     * own zone, as iOS's `formatted(date:time:)` writes them.
     */
    fun practicedDays(progress: TrickProgress, zone: ZoneId = ZoneId.systemDefault()): String? {
        val first = progress.firstClipAt ?: return null
        val last = progress.lastClipAt ?: return null
        val firstDay = abbreviated(first)
        if (first.atZone(zone).toLocalDate() == last.atZone(zone).toLocalDate()) return "Practiced $firstDay"
        return "First $firstDay · Last ${abbreviated(last)}"
    }

    /** An achievements page tile's value, in the order the tile draws it. */
    fun tileValue(progress: TrickProgress): String =
        listOfNotNull(
            levelCardValue(progress),
            repsHeadline(progress),
            repsCardValue(progress),
            practicedDays(progress),
        ).joinToString(", ")

    /** An earned record on the achievements page: "Gainer, level 2", "Gainer, 50 reps". */
    fun earnedTitle(record: EarnedAchievement, trickTitle: String): String = when (record.kind) {
        AchievementKind.level -> "$trickTitle, level ${record.step}"
        AchievementKind.reps -> "$trickTitle, ${record.step} reps"
    }

    /** How the level ladder climbs: "Levels 1 to 5 take 1, 3, 10, 25, and 50 sessions." */
    val levelLadder: String
        get() {
            val steps = listAnd(AchievementLadder.levelSessions.map { it.toString() })
            return "Levels 1 to ${AchievementLadder.levelSessions.size} take $steps sessions."
        }

    /** Where the rep milestones fall: "Rep milestones come at 10, 50, 100, 250, and 500 reps." */
    val repLadder: String
        get() = "Rep milestones come at ${listAnd(AchievementLadder.repMilestones.map { it.toString() })} reps."

    /** What a session and a rep are, and what counts. */
    val ladderNote: String =
        "A session is a day with a clip of the trick, and a rep is a clip of it. Only clips marked " +
            "as you count, and what's earned stays earned when clips are deleted."

    /** A clip's download, as its status's value: "42 percent". */
    fun downloadValue(fraction: Double): String {
        val percent = Math.round(fraction.coerceIn(0.0, 1.0) * 100).toInt()
        return "$percent percent"
    }

    /**
     * Spoken once, as an achievement is earned: "Earned Gainer, level 2". A record is named by the key it was just
     * earned under, which is the trick's current name.
     */
    fun earnedAnnouncement(earned: List<EarnedAchievement>): String = earned.joinToString(". ") { record ->
        val title = Trick(key = record.trick, name = record.trick).title
        when (record.kind) {
            AchievementKind.level -> "Earned $title, level ${record.step}"
            AchievementKind.reps -> "Earned $title, ${record.step} reps"
        }
    }

    /** A gallery tile: its names, its length, its date, and whose clip it is when not the user's. */
    fun tileLabel(clip: LibraryClip, spokenDuration: String, date: String, isInPhotos: Boolean): String {
        val parts = mutableListOf(
            if (clip.names.isEmpty()) "Unnamed clip" else clip.names.joinToString(", ") { it.name },
        )
        parts.add(spokenDuration)
        parts.add(date)
        if (!clip.isMe) parts.add("someone else")
        if (!isInPhotos) parts.add("video not in your gallery")
        return parts.joinToString(", ")
    }

    /** An English list joined with "and", as Foundation's `.list(type: .and)` writes it: "1, 3, and 10". */
    private fun listAnd(items: List<String>): String = when (items.size) {
        0 -> ""
        1 -> items[0]
        2 -> "${items[0]} and ${items[1]}"
        else -> items.dropLast(1).joinToString(", ") + ", and " + items.last()
    }

    /** `formatted(date: .abbreviated, time: .omitted)`: the locale's medium date, "Oct 27, 2026". */
    private fun abbreviated(date: TemporalAccessor): String =
        DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).format(date)

    private fun abbreviated(instant: Instant): String = abbreviated(instant.atZone(ZoneId.systemDefault()))
}
