package com.hoiekim.turnip.profile

import com.hoiekim.turnip.contribution.ClipName
import com.hoiekim.turnip.contribution.TrickVocabulary
import com.hoiekim.turnip.foundation.uuidString
import java.text.BreakIterator
import java.time.LocalDate
import java.time.ZoneId

/**
 * A trick the Profile counts and groups by: a canonical name from the vocabulary, or the normalized text of a name
 * the vocabulary doesn't map yet, which is still the user's trick.
 */
data class Trick(
    /** Normalized: what grouping compares. */
    val key: String,
    /** The vocabulary's spelling, or the normalized name for one it doesn't know. */
    val name: String,
) {
    val id: String get() = key

    /** The name as a title: "Gainer". Its first character (grapheme), upper-cased. */
    val title: String
        get() {
            if (name.isEmpty()) return name
            val characters = BreakIterator.getCharacterInstance().apply { setText(name) }
            val end = characters.next().takeIf { it != BreakIterator.DONE } ?: name.length
            return name.substring(0, end).uppercase() + name.substring(end)
        }

    /** A stable identifier fragment: the key with its spaces as dashes. */
    val identifier: String get() = key.replace(" ", "-")
}

/**
 * Resolves names to tricks with the pipeline training uses (`docs/PROFILE_DESIGN.md` §4.4, `TRAINING_DESIGN.md`
 * §2.2): normalize, strip parentheticals, look the whole label up — as given, then without parentheticals — and only
 * on a miss split it on `-`, `/`, `+` and `,` and look up each part. A part the vocabulary doesn't map keeps its
 * normalized text, so it groups by itself until a vocabulary update maps it.
 */
object TrickNaming {
    private val separators = charArrayOf('-', '/', '+', ',')
    private val parenthetical = Regex("""\([^)]*\)""")

    fun tricks(label: String, vocabulary: TrickVocabulary): List<Trick> {
        val normalized = TrickVocabulary.normalized(label)
        if (normalized.isEmpty()) return emptyList()
        vocabulary.canonicalName(normalized)?.let { return listOf(trick(it)) }
        val stripped = TrickVocabulary.normalized(parenthetical.replace(normalized, " "))
        if (stripped.isNotEmpty()) vocabulary.canonicalName(stripped)?.let { return listOf(trick(it)) }
        val parts = stripped
            .split(*separators)
            .map { TrickVocabulary.normalized(it) }
            .filter { it.isNotEmpty() }
        return distinct(
            parts.map { part -> vocabulary.canonicalName(part)?.let(::trick) ?: Trick(key = part, name = part) },
        )
    }

    /**
     * Every distinct trick a clip's names resolve to, in the order the names give them: a combo counts once under
     * each of its tricks.
     */
    fun tricks(names: List<ClipName>, vocabulary: TrickVocabulary): List<Trick> =
        distinct(names.flatMap { tricks(it.name, vocabulary) })

    private fun trick(canonical: String): Trick = Trick(key = TrickVocabulary.normalized(canonical), name = canonical)

    private fun distinct(tricks: List<Trick>): List<Trick> {
        val seen = HashSet<String>()
        return tricks.filter { seen.add(it.key) }
    }
}

/**
 * The Profile's gallery (`docs/PROFILE_DESIGN.md` §7): saved clips with a name, grouped by trick, a combo under each
 * of its tricks, and by the day they were recorded, as the user chooses.
 *
 * A day is a [LocalDate] in the zone the caller passes, where iOS keeps a calendar's era, year, month and day.
 */
object TrickGallery {
    data class Group(
        val trick: Trick,
        /** Newest first. */
        val clips: List<LibraryClip>,
    ) {
        val id: String get() = trick.key
    }

    /**
     * How the gallery splits its clips: under a heading per day, and into a row per trick. With neither, every clip
     * is in one row.
     */
    data class Grouping(
        val byDate: Boolean,
        val byTrick: Boolean,
    )

    /**
     * The clips one gallery row holds and the grid it opens shows: the ones the filter keeps, narrowed to one day and
     * to one trick where the gallery groups by them.
     */
    data class Scope(
        val filter: Filter,
        /** The local calendar day, the one a session is counted by (`Achievements.counts`). */
        val day: LocalDate?,
        val trickKey: String?,
    )

    data class Row(
        val scope: Scope,
        /** The row's trick, when the gallery groups by trick. */
        val trick: Trick?,
        /** Newest first, a combo once. */
        val clips: List<LibraryClip>,
    ) {
        val id: Scope get() = scope
    }

    /**
     * A day's rows under its heading, when the gallery groups by both; otherwise the gallery's one run of rows, with
     * no heading.
     */
    data class Section(
        val day: LocalDate?,
        val rows: List<Row>,
    ) {
        val id: LocalDate? get() = day
    }

    /**
     * Which clips the gallery shows: the user's own (the default), or the ones marked someone else. Each clip is
     * under exactly one of the two.
     */
    enum class Filter {
        mine,
        someoneElse,
        ;

        fun keeps(clip: LibraryClip): Boolean = clip.isMe == (this == mine)
    }

    /** One group per trick with a clip the filter keeps, the trick practiced most recently first. */
    fun groups(clips: List<LibraryClip>, filter: Filter, vocabulary: TrickVocabulary): List<Group> =
        groupsOfNamed(namedClips(clips, filter, vocabulary))

    /**
     * The gallery's rows: by day, newest first, when grouped by date, and within a day (or the whole gallery) one
     * row per trick as [groups] orders them when grouped by trick, else one row. A clip with no name is in no row.
     * Empty when the filter keeps no named clip.
     */
    fun sections(
        clips: List<LibraryClip>,
        filter: Filter,
        grouping: Grouping,
        vocabulary: TrickVocabulary,
        zone: ZoneId,
    ): List<Section> {
        val named = namedClips(clips, filter, vocabulary)
        if (named.isEmpty()) return emptyList()
        if (!grouping.byDate) {
            return listOf(Section(day = null, rows = rows(named, filter, day = null, byTrick = grouping.byTrick)))
        }
        val byDay = named.groupBy { day(it.clip, zone) }
        val days = byDay.keys.sortedDescending()
        if (!grouping.byTrick) {
            return listOf(
                Section(
                    day = null,
                    rows = days.flatMap { day -> rows(byDay[day].orEmpty(), filter, day, byTrick = false) },
                ),
            )
        }
        return days.map { day -> Section(day = day, rows = rows(byDay[day].orEmpty(), filter, day, byTrick = true)) }
    }

    /**
     * The row the gallery shows for [scope], read the way [sections] builds it, so a grid opened from a row holds
     * the row's clips; `null` once it holds none.
     */
    fun row(scope: Scope, clips: List<LibraryClip>, vocabulary: TrickVocabulary, zone: ZoneId): Row? {
        val grouping = Grouping(byDate = scope.day != null, byTrick = scope.trickKey != null)
        return sections(clips, scope.filter, grouping, vocabulary, zone)
            .asSequence()
            .flatMap { it.rows }
            .firstOrNull { it.scope == scope }
    }

    fun day(clip: LibraryClip, zone: ZoneId): LocalDate = clip.recordedAt.atZone(zone).toLocalDate()

    /** A clip the filter keeps, with the tricks its names resolve to: at least one. */
    private class NamedClip(val clip: LibraryClip, val tricks: List<Trick>)

    private fun namedClips(clips: List<LibraryClip>, filter: Filter, vocabulary: TrickVocabulary): List<NamedClip> =
        clips.mapNotNull { clip ->
            if (!filter.keeps(clip)) return@mapNotNull null
            val tricks = TrickNaming.tricks(clip.names, vocabulary)
            if (tricks.isEmpty()) null else NamedClip(clip, tricks)
        }

    private fun rows(named: List<NamedClip>, filter: Filter, day: LocalDate?, byTrick: Boolean): List<Row> {
        if (!byTrick) {
            val clips = named.map { it.clip }.sortedWith(newestFirst)
            return listOf(Row(scope = Scope(filter, day, trickKey = null), trick = null, clips = clips))
        }
        return groupsOfNamed(named).map { group ->
            Row(scope = Scope(filter, day, group.trick.key), trick = group.trick, clips = group.clips)
        }
    }

    private fun groupsOfNamed(named: List<NamedClip>): List<Group> {
        val byTrick = LinkedHashMap<String, Pair<Trick, MutableList<LibraryClip>>>()
        for (item in named) {
            for (trick in item.tricks) {
                byTrick.getOrPut(trick.key) { trick to mutableListOf() }.second.add(item.clip)
            }
        }
        return byTrick.values
            .map { (trick, clips) -> Group(trick, clips.sortedWith(newestFirst)) }
            .sortedWith { lhs, rhs ->
                val lhsLatest = lhs.clips.firstOrNull()?.recordedAt
                val rhsLatest = rhs.clips.firstOrNull()?.recordedAt
                if (lhsLatest != rhsLatest) {
                    compareValues(rhsLatest, lhsLatest)
                } else {
                    lhs.trick.key.compareTo(rhs.trick.key)
                }
            }
    }

    /** Newest first; clips recorded together in their IDs' order. */
    val newestFirst: Comparator<LibraryClip> = Comparator { lhs, rhs ->
        if (lhs.recordedAt != rhs.recordedAt) {
            rhs.recordedAt.compareTo(lhs.recordedAt)
        } else {
            lhs.id.uuidString.compareTo(rhs.id.uuidString)
        }
    }
}
