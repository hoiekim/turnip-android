package com.hoiekim.turnip.profile

import com.hoiekim.turnip.contribution.ClipName
import com.hoiekim.turnip.contribution.LabelOrigin
import com.hoiekim.turnip.contribution.TrickVocabulary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.UUID

/**
 * The Profile's arithmetic (`docs/PROFILE_DESIGN.md` §4.4, §6, §7): which trick a name counts under, how sessions and
 * reps are counted, what is earned and what stays earned, and what the cards say.
 */
class AchievementsTests {
    private val utc: ZoneId = ZoneOffset.UTC

    /** 2026-10-27 12:00 UTC. */
    private val noon = Instant.ofEpochSecond(1_793_102_400)
    private val day: Long = 86_400

    private fun Instant.adding(seconds: Long): Instant = plusSeconds(seconds)

    private fun clip(
        names: List<String>,
        at: Instant,
        isMe: Boolean = true,
        origin: LabelOrigin = LabelOrigin.typed,
    ): LibraryClip = LibraryClip(
        id = UUID.randomUUID(),
        sourceAssetID = "source",
        startTime = 0.0,
        endTime = 1.0,
        exportAssetID = "export",
        names = names.map { ClipName(name = it, origin = origin) },
        isMe = isMe,
        isAutoDetected = false,
        recordedAt = at,
        savedAt = at,
    )

    private fun counts(
        clips: List<LibraryClip>,
        vocabulary: TrickVocabulary = TrickVocabulary.seed,
    ): Map<String, Achievements.Count> =
        Achievements.counts(clips, vocabulary = vocabulary, zone = utc).associateBy { it.trick.key }

    private fun keys(label: String, vocabulary: TrickVocabulary = TrickVocabulary.seed): List<String> =
        TrickNaming.tricks(label, vocabulary = vocabulary).map { it.key }

    /** `formatted(date: .abbreviated, time: .omitted)` in the device's time zone. */
    private fun abbreviated(date: Instant, zone: ZoneId = ZoneId.systemDefault()): String =
        DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withZone(zone).format(date)

    // region Names to tricks

    @Test
    fun testAWholeLabelResolvesThroughItsSpellings() {
        assertEquals(listOf("cork"), keys("  Corkscrew "))
        assertEquals(listOf("gainer"), keys("GAINER"))
    }

    @Test
    fun testParentheticalsAreStrippedBeforeTheLookup() {
        assertEquals(listOf("gainer"), keys("gainer (combo)"))
    }

    /** The farm's own example (`TRAINING_DESIGN.md` §2.2): only a whole-label miss is split. */
    @Test
    fun testAComboLabelSplitsOnItsSeparators() {
        assertEquals(listOf("hook", "scoot", "gainer", "cartfull"), keys("hook - scoot - gainer - cartfull (combo)"))
        assertEquals(listOf("cork", "gainer", "hook", "scoot"), keys("cork+gainer/hook,scoot"))
    }

    @Test
    fun testAMappedNameWithASeparatorIsNotSplit() {
        val vocabulary = TrickVocabulary(
            taxonomyVersion = 2,
            entries = listOf(TrickVocabulary.Entry(canonical = "b-twist", aliases = listOf("btwist", "b twist"))),
        )
        assertEquals(listOf("b-twist"), keys("B-Twist", vocabulary = vocabulary))
        assertEquals(listOf("b-twist"), keys("b twist", vocabulary = vocabulary))
    }

    /** A name the vocabulary doesn't know is still the user's trick, under its normalized text. */
    @Test
    fun testAnUnmappedNameKeepsItsNormalizedText() {
        assertEquals(listOf("back flip"), keys("Back   Flip"))
        assertEquals(listOf("cork", "flash kick"), keys("cork + flash kick"))
        assertEquals(emptyList<String>(), keys("(combo)"))
    }

    @Test
    fun testAClipsNamesGiveEachTrickOnce() {
        val names = listOf("gainer", "Gainer (combo)", "cork - gainer").map { ClipName(it, LabelOrigin.typed) }
        assertEquals(
            listOf("gainer", "cork"),
            TrickNaming.tricks(names, vocabulary = TrickVocabulary.seed).map { it.key },
        )
    }

    @Test
    fun testATricksTitleCapitalizesItsName() {
        assertEquals("Back flip", Trick(key = "back flip", name = "back flip").title)
        assertEquals("back-flip", Trick(key = "back flip", name = "back flip").identifier)
    }

    // endregion

    // region Gallery

    @Test
    fun testTheGalleryGroupsByTrickNewestFirstAndAComboUnderEach() {
        val old = clip(listOf("cork"), at = noon)
        val combo = clip(listOf("cork + gainer"), at = noon.adding(day))
        val other = clip(listOf("gainer"), at = noon.adding(2 * day), isMe = false)

        val mine = TrickGallery.groups(listOf(old, combo, other), TrickGallery.Filter.mine, TrickVocabulary.seed)
        assertEquals(listOf("cork", "gainer"), mine.map { it.trick.key })
        assertEquals(listOf(combo, old), mine[0].clips)
        assertEquals(listOf(combo), mine[1].clips)

        val someoneElse =
            TrickGallery.groups(listOf(old, combo, other), TrickGallery.Filter.someoneElse, TrickVocabulary.seed)
        assertEquals(listOf("gainer"), someoneElse.map { it.trick.key })
        assertEquals(listOf(other), someoneElse[0].clips)
    }

    /** The two filters split the library: a clip of the user's never shows under someone else. */
    @Test
    fun testEachClipIsUnderExactlyOneFilter() {
        val mine = clip(listOf("cork"), at = noon)
        val theirs = clip(listOf("cork"), at = noon.adding(day), isMe = false)

        assertEquals(
            listOf(mine),
            TrickGallery.groups(listOf(mine, theirs), TrickGallery.Filter.mine, TrickVocabulary.seed)
                .flatMap { it.clips },
        )
        assertEquals(
            listOf(theirs),
            TrickGallery.groups(listOf(mine, theirs), TrickGallery.Filter.someoneElse, TrickVocabulary.seed)
                .flatMap { it.clips },
        )
    }

    @Test
    fun testAnUnnamedClipIsInNoGalleryRow() {
        for (filter in TrickGallery.Filter.entries) {
            assertEquals(
                emptyList<TrickGallery.Group>(),
                TrickGallery.groups(listOf(clip(emptyList(), at = noon)), filter, TrickVocabulary.seed),
            )
            assertEquals(
                emptyList<TrickGallery.Group>(),
                TrickGallery.groups(listOf(clip(emptyList(), at = noon, isMe = false)), filter, TrickVocabulary.seed),
            )
        }
    }

    // endregion

    // region Gallery grouping

    /**
     * Two of the user's days: on the first, a gainer an hour after a cork + gainer combo; on the next, a gainer. Then
     * a clip of someone else and an unnamed clip, which the user's gallery leaves out. The earlier day comes first, so
     * only sorting puts the later one ahead.
     */
    private data class TwoDays(
        val gainer: LibraryClip,
        val combo: LibraryClip,
        val nextDay: LibraryClip,
        val all: List<LibraryClip>,
    )

    private val twoDays: TwoDays
        get() {
            val combo = clip(listOf("cork + gainer"), at = noon)
            val gainer = clip(listOf("gainer"), at = noon.adding(3_600))
            val nextDay = clip(listOf("gainer"), at = noon.adding(day))
            val all = listOf(
                combo,
                gainer,
                nextDay,
                clip(listOf("hook"), at = noon.adding(day), isMe = false),
                clip(emptyList(), at = noon.adding(2 * day)),
            )
            return TwoDays(gainer = gainer, combo = combo, nextDay = nextDay, all = all)
        }

    private fun sections(
        clips: List<LibraryClip>,
        byDate: Boolean,
        byTrick: Boolean,
        filter: TrickGallery.Filter = TrickGallery.Filter.mine,
        zone: ZoneId? = null,
    ): List<TrickGallery.Section> = TrickGallery.sections(
        clips,
        filter = filter,
        grouping = TrickGallery.Grouping(byDate = byDate, byTrick = byTrick),
        vocabulary = TrickVocabulary.seed,
        zone = zone ?: utc,
    )

    private fun utcDay(date: Instant): LocalDate = date.atZone(utc).toLocalDate()

    /** Grouped by trick alone, the gallery is today's rows: one per trick, under no heading. */
    @Test
    fun testGroupedByTrickAloneTheRowsAreTheTrickGroups() {
        val clips = twoDays.all
        val result = sections(clips, byDate = false, byTrick = true)

        assertEquals(listOf<LocalDate?>(null), result.map { it.day })
        val rows = result.flatMap { it.rows }
        val groups = TrickGallery.groups(clips, TrickGallery.Filter.mine, TrickVocabulary.seed)
        assertEquals(groups.map { it.trick }, rows.map { it.trick })
        assertEquals(groups.map { it.clips }, rows.map { it.clips })
        assertEquals(listOf<LocalDate?>(null, null), rows.map { it.scope.day })
        assertEquals(listOf("gainer", "cork"), rows.map { it.scope.trickKey })
    }

    /**
     * Each day, newest first, has a row per trick, the trick practiced latest that day first, and a combo under each
     * of its tricks.
     */
    @Test
    fun testGroupedByDateAndTrickEachDayHasARowPerTrick() {
        val fixture = twoDays
        val (gainer, combo, nextDay) = fixture
        val result = sections(fixture.all, byDate = true, byTrick = true)

        assertEquals(listOf(utcDay(nextDay.recordedAt), utcDay(noon)), result.map { it.day })
        assertEquals(listOf("gainer"), result[0].rows.map { it.trick?.key })
        assertEquals(listOf(nextDay), result[0].rows[0].clips)
        assertEquals(listOf("gainer", "cork"), result[1].rows.map { it.trick?.key })
        assertEquals(listOf(gainer, combo), result[1].rows[0].clips)
        assertEquals(listOf(combo), result[1].rows[1].clips)
        assertEquals(
            TrickGallery.Scope(filter = TrickGallery.Filter.mine, day = utcDay(noon), trickKey = "cork"),
            result[1].rows[1].scope,
        )
    }

    /** Grouped by date alone, each day is one row under no heading, and a combo is in it once. */
    @Test
    fun testGroupedByDateAloneEachDayIsOneRow() {
        val fixture = twoDays
        val result = sections(fixture.all, byDate = true, byTrick = false)

        assertEquals(listOf<LocalDate?>(null), result.map { it.day })
        assertEquals(listOf(utcDay(fixture.nextDay.recordedAt), utcDay(noon)), result[0].rows.map { it.scope.day })
        assertEquals(listOf<Trick?>(null, null), result[0].rows.map { it.trick })
        assertEquals(
            listOf(listOf(fixture.nextDay), listOf(fixture.gainer, fixture.combo)),
            result[0].rows.map { it.clips },
        )
    }

    /** Grouped by neither, every named clip the filter keeps is in one row, newest first, a combo once. */
    @Test
    fun testGroupedByNeitherEveryNamedClipIsInOneRow() {
        val fixture = twoDays
        val result = sections(fixture.all, byDate = false, byTrick = false)

        assertEquals(listOf<LocalDate?>(null), result.map { it.day })
        assertEquals(
            listOf(TrickGallery.Scope(filter = TrickGallery.Filter.mine, day = null, trickKey = null)),
            result[0].rows.map { it.scope },
        )
        assertEquals(listOf(fixture.nextDay, fixture.gainer, fixture.combo), result[0].rows[0].clips)
        val someoneElse =
            sections(fixture.all, byDate = false, byTrick = false, filter = TrickGallery.Filter.someoneElse)
        assertEquals(1, someoneElse[0].rows[0].clips.size)
    }

    @Test
    fun testAGalleryWithNoNamedClipHasNoRows() {
        val clips = listOf(clip(emptyList(), at = noon), clip(listOf("gainer"), at = noon, isMe = false))
        for (byDate in listOf(false, true)) {
            for (byTrick in listOf(false, true)) {
                assertEquals(emptyList<TrickGallery.Section>(), sections(clips, byDate = byDate, byTrick = byTrick))
            }
        }
    }

    /**
     * A clip's day is the calendar's: two clips ten minutes apart across midnight UTC are two days in UTC and one
     * eight hours west of it.
     */
    @Test
    fun testAGalleryDayIsTheCalendarsDay() {
        val midnight = noon.adding(12 * 3_600)
        val clips = listOf(
            clip(listOf("gainer"), at = midnight.minusSeconds(300)),
            clip(listOf("gainer"), at = midnight.adding(300)),
        )
        val west = ZoneOffset.ofHours(-8)

        assertEquals(2, sections(clips, byDate = true, byTrick = false).flatMap { it.rows }.size)
        assertEquals(1, sections(clips, byDate = true, byTrick = false, zone = west).flatMap { it.rows }.size)
    }

    /**
     * The grid a row opens reads the row back from its scope, with the row's clips; a scope whose clips are gone has no
     * row.
     */
    @Test
    fun testARowsScopeFindsTheSameRow() {
        val all = twoDays.all
        for (byDate in listOf(false, true)) {
            for (byTrick in listOf(false, true)) {
                for (row in sections(all, byDate = byDate, byTrick = byTrick).flatMap { it.rows }) {
                    assertEquals(row, TrickGallery.row(row.scope, all, vocabulary = TrickVocabulary.seed, zone = utc))
                }
            }
        }
        val emptyDay =
            TrickGallery.Scope(filter = TrickGallery.Filter.mine, day = utcDay(noon.adding(2 * day)), trickKey = null)
        assertNull(TrickGallery.row(emptyDay, all, vocabulary = TrickVocabulary.seed, zone = utc))
        val hookOfMine = TrickGallery.Scope(filter = TrickGallery.Filter.mine, day = null, trickKey = "hook")
        assertNull(TrickGallery.row(hookOfMine, all, vocabulary = TrickVocabulary.seed, zone = utc))
    }

    @Test
    fun testAGalleryRowAndGridAreNamedByTrickThenDay() {
        val all = twoDays.all
        val date = ProfileAccessibility.galleryDay(utcDay(noon))
        assertEquals(abbreviated(noon, zone = utc), date)

        val byBoth = sections(all, byDate = true, byTrick = true)[1].rows[0]
        assertEquals("Gainer", ProfileAccessibility.galleryRowTitle(byBoth))
        assertEquals("Gainer · $date", ProfileAccessibility.galleryTitle(trick = byBoth.trick, day = byBoth.scope.day))

        val byDate = sections(all, byDate = true, byTrick = false)[0].rows[1]
        assertEquals(date, ProfileAccessibility.galleryRowTitle(byDate))

        val byNeither = sections(all, byDate = false, byTrick = false)[0].rows[0]
        assertEquals("All tricks", ProfileAccessibility.galleryRowTitle(byNeither))
        assertEquals("All tricks, 3 clips", ProfileAccessibility.galleryRowLabel(title = "All tricks", count = 3))
    }

    @Test
    fun testTheGalleryMenuSaysWhoseClipsAndWhichGrouping() {
        val values = listOf(true to true, true to false, false to true, false to false).map { (byDate, byTrick) ->
            ProfileAccessibility.groupingValue(TrickGallery.Grouping(byDate = byDate, byTrick = byTrick))
        }
        assertEquals(listOf("By date and trick", "By date", "By trick", "Not grouped"), values)
        assertEquals(
            "Someone else, by date",
            ProfileAccessibility.galleryOptionsValue(
                filter = TrickGallery.Filter.someoneElse,
                grouping = TrickGallery.Grouping(byDate = true, byTrick = false),
            ),
        )
        assertEquals(
            "Me, not grouped",
            ProfileAccessibility.galleryOptionsValue(
                filter = TrickGallery.Filter.mine,
                grouping = TrickGallery.Grouping(byDate = false, byTrick = false),
            ),
        )
    }

    // endregion

    // region Achievements page

    /** A combo is one clip but a rep of each trick; someone else's clips and unnamed ones count toward no total. */
    @Test
    fun testTheSummaryCountsTheUsersNamedClipsOnce() {
        val lateNight = Instant.ofEpochSecond(1_793_143_800) // 2026-10-27 23:30 UTC
        val clips = listOf(
            clip(listOf("cork + gainer"), at = noon),
            clip(listOf("gainer"), at = lateNight.adding(3_600)),
            clip(emptyList(), at = noon.adding(5 * day)),
            clip(listOf("hook"), at = noon.adding(9 * day), isMe = false),
        )
        val progress = Achievements.progress(
            counts = Achievements.counts(clips, vocabulary = TrickVocabulary.seed, zone = utc),
            earned = emptyList(),
            vocabulary = TrickVocabulary.seed,
        )
        val summary = Achievements.summary(clips, progress = progress, vocabulary = TrickVocabulary.seed, zone = utc)

        assertEquals(Achievements.Summary(tricks = 2, sessions = 2, clips = 2, achievements = 2), summary)
    }

    /** Every level and rep milestone a trick shows counts, earned ones a dropped count no longer reaches among them. */
    @Test
    fun testTheSummaryCountsEveryLevelAndMilestoneShown() {
        val earned = listOf(
            EarnedAchievement(trick = "gainer", kind = AchievementKind.level, step = 3, earnedAt = noon),
            EarnedAchievement(trick = "gainer", kind = AchievementKind.reps, step = 50, earnedAt = noon),
        )
        val clips = listOf(clip(listOf("gainer"), at = noon))
        val progress = Achievements.progress(
            counts = Achievements.counts(clips, vocabulary = TrickVocabulary.seed, zone = utc),
            earned = earned,
            vocabulary = TrickVocabulary.seed,
        )
        val summary = Achievements.summary(clips, progress = progress, vocabulary = TrickVocabulary.seed, zone = utc)

        assertEquals(5, summary.achievements)
        assertEquals(1, summary.sessions)
    }

    @Test
    fun testRecentlyEarnedIsNewestFirstAndCapped() {
        val first = EarnedAchievement(trick = "gainer", kind = AchievementKind.level, step = 1, earnedAt = noon)
        val together = listOf(
            EarnedAchievement(trick = "gainer", kind = AchievementKind.reps, step = 10, earnedAt = noon.adding(day)),
            EarnedAchievement(trick = "cork", kind = AchievementKind.level, step = 2, earnedAt = noon.adding(day)),
            EarnedAchievement(trick = "gainer", kind = AchievementKind.level, step = 2, earnedAt = noon.adding(day)),
        )
        val latest =
            EarnedAchievement(trick = "hook", kind = AchievementKind.level, step = 1, earnedAt = noon.adding(2 * day))

        assertEquals(
            listOf(latest, together[1], together[2], together[0]),
            Achievements.recentlyEarned(listOf(first) + together + listOf(latest), limit = 4),
        )
        assertEquals(listOf(latest, first), Achievements.recentlyEarned(listOf(first, latest), limit = 10))
    }

    // endregion

    // region Ladders

    @Test
    fun testTheLevelLadderCountsSessions() {
        assertEquals(
            listOf(0, 1, 1, 2, 2, 3, 4, 4, 5, 5),
            listOf(0, 1, 2, 3, 9, 10, 25, 49, 50, 400).map(AchievementLadder::level),
        )
        assertEquals(1, AchievementLadder.sessions(0))
        assertEquals(10, AchievementLadder.sessions(2))
        assertNull(AchievementLadder.sessions(5))
    }

    @Test
    fun testRepMilestones() {
        assertEquals(emptyList<Int>(), AchievementLadder.milestones(9))
        assertEquals(listOf(10, 50, 100), AchievementLadder.milestones(120))
        assertEquals(10, AchievementLadder.milestone(0))
        assertEquals(250, AchievementLadder.milestone(100))
        assertNull(AchievementLadder.milestone(500))
    }

    // endregion

    // region Counting

    /**
     * Sessions are local calendar days: two clips the same day are one session, and a session past midnight counts as
     * two.
     */
    @Test
    fun testSessionsAreCalendarDaysAndRepsAreClips() {
        val lateNight = Instant.ofEpochSecond(1_793_143_800) // 2026-10-27 23:30 UTC
        val clips = listOf(
            clip(listOf("gainer"), at = noon),
            clip(listOf("gainer"), at = lateNight),
            clip(listOf("gainer"), at = lateNight.adding(3_600)),
        )
        val gainer = counts(clips)["gainer"]
        assertEquals(2, gainer?.sessions)
        assertEquals(3, gainer?.reps)
        assertEquals(noon, gainer?.firstClipAt)
        assertEquals(lateNight.adding(3_600), gainer?.lastClipAt)
    }

    @Test
    fun testAClipOfSomeoneElseCountsTowardNothing() {
        assertNull(counts(listOf(clip(listOf("gainer"), at = noon, isMe = false)))["gainer"])
    }

    /** Two spellings of one trick on a clip are still one rep; a combo is a rep of each trick. */
    @Test
    fun testAComboCountsOncePerDistinctTrick() {
        val tallies = counts(listOf(clip(listOf("cork", "corkscrew", "gainer"), at = noon)))
        assertEquals(1, tallies["cork"]?.reps)
        assertEquals(1, tallies["gainer"]?.reps)
    }

    /** Rule 3: where a name came from never changes what it counts. */
    @Test
    fun testOriginDoesNotChangeTheCount() {
        val typed = counts(listOf(clip(listOf("gainer"), at = noon, origin = LabelOrigin.typed)))
        val model = counts(listOf(clip(listOf("gainer"), at = noon, origin = LabelOrigin.model)))
        assertEquals(model["gainer"]?.reps, typed["gainer"]?.reps)
        assertEquals(model["gainer"]?.sessions, typed["gainer"]?.sessions)
    }

    // endregion

    // region Earning

    @Test
    fun testEachLevelAndMilestoneReachedIsItsOwnRecord() {
        val clips = (0 until 10).map { clip(listOf("gainer"), at = noon.adding((it % 3) * day)) }
        val earned = Achievements.newlyEarned(
            counts = Achievements.counts(clips, vocabulary = TrickVocabulary.seed, zone = utc),
            earned = emptyList(),
            vocabulary = TrickVocabulary.seed,
            date = noon,
        )
        assertEquals(listOf("level-1", "level-2", "reps-10"), earned.map { "${it.kind.rawValue}-${it.step}" })
        assertTrue(earned.all { it.trick == "gainer" && it.earnedAt == noon })
    }

    @Test
    fun testOnlyWhatIsNotYetRecordedIsEarnedAgain() {
        val already =
            listOf(EarnedAchievement(trick = "gainer", kind = AchievementKind.level, step = 1, earnedAt = noon))
        val clips = (0 until 3).map { clip(listOf("gainer"), at = noon.adding(it * day)) }
        val earned = Achievements.newlyEarned(
            counts = Achievements.counts(clips, vocabulary = TrickVocabulary.seed, zone = utc),
            earned = already,
            vocabulary = TrickVocabulary.seed,
            date = noon,
        )
        assertEquals(listOf(2), earned.map { it.step })
    }

    /**
     * Rule 6: a level reached stays shown when the count drops, and the next step reads from the count as it is now.
     */
    @Test
    fun testEarnedStaysEarnedWhenTheCountDrops() {
        val earned = listOf(
            EarnedAchievement(trick = "gainer", kind = AchievementKind.level, step = 3, earnedAt = noon),
            EarnedAchievement(trick = "gainer", kind = AchievementKind.reps, step = 50, earnedAt = noon),
        )
        val progress = Achievements.progress(
            counts = Achievements.counts(listOf(clip(listOf("gainer"), at = noon)), TrickVocabulary.seed, zone = utc),
            earned = earned,
            vocabulary = TrickVocabulary.seed,
        )
        val gainer = checkNotNull(progress.firstOrNull())
        assertEquals(3, gainer.level)
        assertEquals(1, gainer.sessions)
        assertEquals(4, gainer.nextLevel?.level)
        assertEquals(25, gainer.nextLevel?.sessions)
        assertEquals(50, gainer.repMilestone)
        assertEquals(100, gainer.nextRepMilestone)
    }

    /** A vocabulary update that maps a name the user had been using carries what it earned to the canonical trick. */
    @Test
    fun testWhatAnUnmappedNameEarnedMovesWithAVocabularyUpdate() {
        val earned =
            listOf(EarnedAchievement(trick = "gaynor", kind = AchievementKind.level, step = 2, earnedAt = noon))
        val mapped = TrickVocabulary(
            taxonomyVersion = 2,
            entries = listOf(TrickVocabulary.Entry(canonical = "gainer", aliases = listOf("gainer", "gaynor"))),
        )
        val progress = Achievements.progress(
            counts = Achievements.counts(listOf(clip(listOf("gainer"), at = noon)), vocabulary = mapped, zone = utc),
            earned = earned,
            vocabulary = mapped,
        )
        assertEquals(listOf("gainer"), progress.map { it.trick.key })
        assertEquals(2, checkNotNull(progress.firstOrNull()).level)
    }

    @Test
    fun testATrickWithOnlyWhatItEarnedSortsLast() {
        val earned = listOf(EarnedAchievement(trick = "hook", kind = AchievementKind.level, step = 1, earnedAt = noon))
        val progress = Achievements.progress(
            counts = Achievements.counts(listOf(clip(listOf("cork"), at = noon)), TrickVocabulary.seed, zone = utc),
            earned = earned,
            vocabulary = TrickVocabulary.seed,
        )
        assertEquals(listOf("cork", "hook"), progress.map { it.trick.key })
        assertNull(progress[1].lastClipAt)
        assertEquals(0, progress[1].reps)
    }

    // endregion

    // region Words

    private fun progress(sessions: Int, reps: Int, level: Int, milestone: Int?): TrickProgress = TrickProgress(
        trick = Trick(key = "gainer", name = "gainer"),
        sessions = sessions,
        reps = reps,
        firstClipAt = noon,
        lastClipAt = noon,
        level = level,
        repMilestone = milestone,
    )

    @Test
    fun testCardsSayTheirFigures() {
        val gainer = progress(sessions = 7, reps = 14, level = 2, milestone = 10)
        assertEquals("Gainer, level 2", ProfileAccessibility.levelCardLabel(gainer))
        assertEquals("7 of 10 sessions to level 3", ProfileAccessibility.levelCardValue(gainer))
        assertEquals("Gainer, 10 reps", ProfileAccessibility.repsCardLabel(gainer, milestone = 10))
        assertEquals("14 of 50 reps", ProfileAccessibility.repsCardValue(gainer))

        val top = progress(sessions = 60, reps = 600, level = 5, milestone = 500)
        assertEquals("Top level", ProfileAccessibility.levelCardValue(top))
        assertEquals("Top milestone", ProfileAccessibility.repsCardValue(top))
    }

    @Test
    fun testAnAchievementsTileSaysItsFiguresAndDays() {
        val gainer = TrickProgress(
            trick = Trick(key = "gainer", name = "gainer"),
            sessions = 7,
            reps = 14,
            firstClipAt = noon,
            lastClipAt = noon.adding(3 * day),
            level = 2,
            repMilestone = 10,
        )
        val first = abbreviated(noon)
        val last = abbreviated(noon.adding(3 * day))

        assertEquals("10 reps", ProfileAccessibility.repsHeadline(gainer))
        assertEquals("First $first · Last $last", ProfileAccessibility.practicedDays(gainer, zone = utc))
        assertEquals(
            "7 of 10 sessions to level 3, 10 reps, 14 of 50 reps, First $first · Last $last",
            ProfileAccessibility.tileValue(gainer),
        )
    }

    /**
     * One day reads as one, a trick with no milestone yet says so, and one whose clips are all gone has no days to
     * give.
     */
    @Test
    fun testAnAchievementsTileWithOneDayNoMilestoneOrNoClips() {
        val oneDay = progress(sessions = 1, reps = 3, level = 1, milestone = null)
        assertEquals("No rep milestone yet", ProfileAccessibility.repsHeadline(oneDay))
        assertEquals("Practiced ${abbreviated(noon)}", ProfileAccessibility.practicedDays(oneDay, zone = utc))

        val earnedOnly = TrickProgress(
            trick = Trick(key = "hook", name = "hook"),
            sessions = 0,
            reps = 0,
            firstClipAt = null,
            lastClipAt = null,
            level = 1,
            repMilestone = null,
        )
        assertNull(ProfileAccessibility.practicedDays(earnedOnly))
    }

    @Test
    fun testTheLaddersAndEarnedRecordsSayTheirSteps() {
        assertEquals(
            "Gainer, 50 reps",
            ProfileAccessibility.earnedTitle(
                EarnedAchievement(trick = "gainer", kind = AchievementKind.reps, step = 50, earnedAt = noon),
                trickTitle = "Gainer",
            ),
        )
        assertEquals(
            "Gainer, level 2",
            ProfileAccessibility.earnedTitle(
                EarnedAchievement(trick = "gainer", kind = AchievementKind.level, step = 2, earnedAt = noon),
                trickTitle = "Gainer",
            ),
        )
        assertEquals("Levels 1 to 5 take 1, 3, 10, 25, and 50 sessions.", ProfileAccessibility.levelLadder)
        assertEquals("Rep milestones come at 10, 50, 100, 250, and 500 reps.", ProfileAccessibility.repLadder)
    }

    @Test
    fun testTheRemovalQuestionCountsTheClips() {
        assertEquals("Delete this clip?", ProfileAccessibility.removalTitle(count = 1))
        assertEquals("Delete 12 clips?", ProfileAccessibility.removalTitle(count = 12))
    }

    @Test
    fun testAnEarnedAnnouncementNamesEachStep() {
        val earned = listOf(
            EarnedAchievement(trick = "gainer", kind = AchievementKind.level, step = 2, earnedAt = noon),
            EarnedAchievement(trick = "back flip", kind = AchievementKind.reps, step = 10, earnedAt = noon),
        )
        assertEquals(
            "Earned Gainer, level 2. Earned Back flip, 10 reps",
            ProfileAccessibility.earnedAnnouncement(earned),
        )
    }

    @Test
    fun testRowsAndTilesSayWhatTheyHold() {
        assertEquals("Needs a name, 1 clip", ProfileAccessibility.needsANameLabel(count = 1))
        assertEquals("Cork, 3 clips", ProfileAccessibility.galleryRowLabel(title = "Cork", count = 3))
        val someoneElse = clip(listOf("cork", "gainer"), at = noon, isMe = false)
        assertEquals(
            "cork, gainer, 1 second, Oct 27, someone else, video not in your gallery",
            ProfileAccessibility.tileLabel(
                someoneElse,
                spokenDuration = "1 second",
                date = "Oct 27",
                isInPhotos = false,
            ),
        )
    }

    // endregion
}
