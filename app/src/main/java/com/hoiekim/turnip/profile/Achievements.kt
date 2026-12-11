package com.hoiekim.turnip.profile

import com.hoiekim.turnip.contribution.TrickVocabulary
import kotlinx.serialization.Serializable
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

@Serializable
enum class AchievementKind(val rawValue: String) {
    /** Counts sessions: distinct days with the trick. */
    level("level"),

    /** Counts clips of the trick. */
    reps("reps"),
    ;

    companion object {
        fun fromRawValue(rawValue: String): AchievementKind? = entries.firstOrNull { it.rawValue == rawValue }
    }
}

/**
 * A level or rep milestone once reached (`docs/PROFILE_DESIGN.md` §6.4). Never deleted: a count that later drops
 * leaves it earned.
 */
@Serializable
data class EarnedAchievement(
    /**
     * The trick's key when it was earned. Read back through the vocabulary, so a later merge or rename carries it
     * to the trick it now resolves to.
     */
    val trick: String,
    val kind: AchievementKind,
    /** The level for [AchievementKind.level], the rep count for [AchievementKind.reps]. */
    val step: Int,
    @Serializable(with = LibraryDateSerializer::class)
    val earnedAt: Instant,
)

/** The two ladders every trick has (`docs/PROFILE_DESIGN.md` §6.1), bundled with the app. */
object AchievementLadder {
    /** Sessions needed for levels 1 through 5. */
    val levelSessions = listOf(1, 3, 10, 25, 50)
    val repMilestones = listOf(10, 50, 100, 250, 500)

    /** The level [sessions] reaches; 0 below the first. */
    fun level(sessions: Int): Int = levelSessions.count { sessions >= it }

    /** Every rep milestone [reps] reaches. */
    fun milestones(reps: Int): List<Int> = repMilestones.filter { reps >= it }

    /** The sessions the level after [level] needs; `null` past the top. */
    fun sessions(level: Int): Int? = levelSessions.getOrNull(level)

    fun milestone(reps: Int): Int? = repMilestones.firstOrNull { it > reps }
}

/** One trick's standing: what the library counts now, and the highest it has ever earned. */
data class TrickProgress(
    val trick: Trick,
    val sessions: Int,
    val reps: Int,
    /** The date of the trick's first clip; `null` once every clip of it has left the library. */
    val firstClipAt: Instant?,
    val lastClipAt: Instant?,
    /** The level shown: the highest earned, which a later drop in sessions never lowers. */
    val level: Int,
    /** The highest rep milestone earned; `null` before the first. */
    val repMilestone: Int?,
) {
    /** The next level and the sessions it needs: Swift's `(level:, sessions:)` tuple. */
    data class NextLevel(val level: Int, val sessions: Int)

    val id: String get() = trick.key

    /** The next level and the sessions it needs, past the level shown; `null` at the top. */
    val nextLevel: NextLevel?
        get() = AchievementLadder.sessions(level)?.let { NextLevel(level + 1, it) }

    /** The next rep milestone past the highest earned; `null` at the top. */
    val nextRepMilestone: Int?
        get() = AchievementLadder.milestone(repMilestone ?: 0)
}

/**
 * What the Profile's achievements are computed from (`docs/PROFILE_DESIGN.md` §6): a function of each clip's
 * tricks, whether it shows the user, and its date — nothing else. Where a name came from, the blind sample and
 * contribution never enter it.
 */
object Achievements {
    data class Count(
        val trick: Trick,
        val sessions: Int,
        val reps: Int,
        val firstClipAt: Instant,
        val lastClipAt: Instant,
    )

    private class Tally(val trick: Trick) {
        val days = mutableSetOf<LocalDate>()
        var reps = 0
        var first: Instant = Instant.MAX
        var last: Instant = Instant.MIN
    }

    /**
     * The user's own clips counted per trick: a rep per clip, a session per local calendar day in [zone], a combo
     * once under each of its tricks.
     */
    fun counts(clips: List<LibraryClip>, vocabulary: TrickVocabulary, zone: ZoneId): List<Count> {
        val tallies = LinkedHashMap<String, Tally>()
        for (clip in clips) {
            if (!clip.isMe) continue
            val day = clip.recordedAt.atZone(zone).toLocalDate()
            for (trick in TrickNaming.tricks(clip.names, vocabulary)) {
                val tally = tallies.getOrPut(trick.key) { Tally(trick) }
                tally.days.add(day)
                tally.reps += 1
                tally.first = minOf(tally.first, clip.recordedAt)
                tally.last = maxOf(tally.last, clip.recordedAt)
            }
        }
        return tallies.values.map {
            Count(
                trick = it.trick,
                sessions = it.days.size,
                reps = it.reps,
                firstClipAt = it.first,
                lastClipAt = it.last,
            )
        }
    }

    /**
     * The earned records [counts] calls for that [earned] doesn't hold: every level and milestone above the highest
     * already earned for the trick, each its own record.
     */
    fun newlyEarned(
        counts: List<Count>,
        earned: List<EarnedAchievement>,
        vocabulary: TrickVocabulary,
        date: Instant,
    ): List<EarnedAchievement> {
        val highest = highestEarned(earned, vocabulary)
        return counts.sortedBy { it.trick.key }.flatMap { count ->
            val level = AchievementLadder.level(count.sessions)
            val earnedLevel = highest[count.trick.key]?.level ?: 0
            val levels = if (level > earnedLevel) (earnedLevel + 1..level).toList() else emptyList()
            val earnedReps = highest[count.trick.key]?.reps ?: 0
            val milestones = AchievementLadder.milestones(count.reps).filter { it > earnedReps }
            levels.map { EarnedAchievement(count.trick.key, AchievementKind.level, it, date) } +
                milestones.map { EarnedAchievement(count.trick.key, AchievementKind.reps, it, date) }
        }
    }

    /**
     * Every trick with a clip of the user's or an achievement earned, the one practiced most recently first; a trick
     * whose clips are all gone keeps what it earned and sorts last.
     */
    fun progress(
        counts: List<Count>,
        earned: List<EarnedAchievement>,
        vocabulary: TrickVocabulary,
    ): List<TrickProgress> {
        val highest = highestEarned(earned, vocabulary)
        val byTrick = counts.associateBy { it.trick.key }
        val tricks = LinkedHashMap<String, Trick>()
        for (count in counts) tricks[count.trick.key] = count.trick
        for (record in earned) {
            for (trick in TrickNaming.tricks(record.trick, vocabulary)) {
                if (tricks[trick.key] == null) tricks[trick.key] = trick
            }
        }
        return tricks.values.map { trick ->
            val count = byTrick[trick.key]
            val sessions = count?.sessions ?: 0
            val reps = count?.reps ?: 0
            val earnedLevel = highest[trick.key]?.level ?: 0
            val earnedReps = highest[trick.key]?.reps ?: 0
            val milestone = maxOf(AchievementLadder.milestones(reps).lastOrNull() ?: 0, earnedReps)
            TrickProgress(
                trick = trick,
                sessions = sessions,
                reps = reps,
                firstClipAt = count?.firstClipAt,
                lastClipAt = count?.lastClipAt,
                level = maxOf(AchievementLadder.level(sessions), earnedLevel),
                repMilestone = if (milestone > 0) milestone else null,
            )
        }.sortedWith { lhs, rhs ->
            val lhsLast = lhs.lastClipAt ?: Instant.MIN
            val rhsLast = rhs.lastClipAt ?: Instant.MIN
            if (lhsLast != rhsLast) rhsLast.compareTo(lhsLast) else lhs.trick.key.compareTo(rhs.trick.key)
        }
    }

    /** The achievements page's totals (`docs/PROFILE_DESIGN.md` §6.7). */
    data class Summary(
        /** Tricks with a clip of the user's or an achievement earned: one per `progress` entry. */
        val tricks: Int,
        /** Distinct local calendar days with a named clip of the user's, whatever its tricks. */
        val sessions: Int,
        /** The user's named clips, a combo once. */
        val clips: Int,
        /** Every level and rep milestone each trick shows, summed. */
        val achievements: Int,
    )

    fun summary(
        clips: List<LibraryClip>,
        progress: List<TrickProgress>,
        vocabulary: TrickVocabulary,
        zone: ZoneId,
    ): Summary {
        val named = clips.filter { it.isMe && TrickNaming.tricks(it.names, vocabulary).isNotEmpty() }
        val days = named.map { it.recordedAt.atZone(zone).toLocalDate() }.toSet()
        val achievements = progress.fold(0) { total, trick ->
            total + trick.level + AchievementLadder.milestones(trick.repMilestone ?: 0).size
        }
        return Summary(tricks = progress.size, sessions = days.size, clips = named.size, achievements = achievements)
    }

    /**
     * The [limit] most recently earned records, newest first; records earned together come in trick, then ladder,
     * then step order.
     */
    fun recentlyEarned(earned: List<EarnedAchievement>, limit: Int): List<EarnedAchievement> =
        earned.sortedWith(
            compareByDescending<EarnedAchievement> { it.earnedAt }
                .thenBy { it.trick }
                .thenBy { it.kind.rawValue }
                .thenBy { it.step },
        ).take(limit)

    private data class Highest(var level: Int = 0, var reps: Int = 0)

    /** The highest level and rep milestone earned per trick key, each record read through today's vocabulary. */
    private fun highestEarned(earned: List<EarnedAchievement>, vocabulary: TrickVocabulary): Map<String, Highest> {
        val highest = HashMap<String, Highest>()
        for (record in earned) {
            for (trick in TrickNaming.tricks(record.trick, vocabulary)) {
                val entry = highest.getOrPut(trick.key) { Highest() }
                when (record.kind) {
                    AchievementKind.level -> entry.level = maxOf(entry.level, record.step)
                    AchievementKind.reps -> entry.reps = maxOf(entry.reps, record.step)
                }
            }
        }
        return highest
    }
}
