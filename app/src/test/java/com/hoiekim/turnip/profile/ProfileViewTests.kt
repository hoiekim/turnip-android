package com.hoiekim.turnip.profile

import com.hoiekim.turnip.contribution.TrickVocabulary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import java.time.Instant
import java.time.LocalDate

/** The Profile tab's identifiers, its empty gallery's line, and what its achievement cards and tiles draw. */
class ProfileViewTests {
    private fun scope(day: LocalDate? = null, trickKey: String? = null) =
        TrickGallery.Scope(filter = TrickGallery.Filter.mine, day = day, trickKey = trickKey)

    private fun progress(sessions: Int, reps: Int, level: Int, repMilestone: Int?) = TrickProgress(
        trick = Trick(key = "back flip", name = "back flip"),
        sessions = sessions,
        reps = reps,
        firstClipAt = Instant.EPOCH,
        lastClipAt = Instant.EPOCH,
        level = level,
        repMilestone = repMilestone,
    )

    @Test
    fun rowIdentifiersNameTheirDayAndTrick() {
        val day = LocalDate.of(2026, 12, 1)
        assertEquals("gallery-all", ProfileView.identifier(scope()))
        assertEquals("gallery-trick-back-flip", ProfileView.identifier(scope(trickKey = "back flip")))
        assertEquals("gallery-day-2026-12-01", ProfileView.identifier(scope(day = day)))
        assertEquals(
            "gallery-day-2026-12-01-trick-gainer",
            ProfileView.identifier(scope(day = day, trickKey = "gainer")),
        )
        assertEquals("day-0987-03-04", ProfileView.dayIdentifier(LocalDate.of(987, 3, 4)))
    }

    @Test
    fun emptyGalleryNamesWhoseClipsItLacks() {
        assertEquals("No named clips of yours yet.", ProfileView.galleryEmptyMessage(TrickGallery.Filter.mine))
        assertEquals(
            "No named clips of someone else yet.",
            ProfileView.galleryEmptyMessage(TrickGallery.Filter.someoneElse),
        )
    }

    @Test
    fun stackStateKeysTellPlacesInTheStackApart() {
        val gallery = ProfileRoute.Gallery(scope(trickKey = "gainer"))
        assertEquals("0/null", ProfileView.stateKey(emptyList()))
        assertEquals(
            ProfileView.stateKey(listOf(gallery)),
            ProfileView.stateKey(listOf(ProfileRoute.Gallery(scope(trickKey = "gainer")))),
        )
        assertNotEquals(ProfileView.stateKey(listOf(gallery)), ProfileView.stateKey(listOf(ProfileRoute.Achievements)))
        assertNotEquals(ProfileView.stateKey(listOf(gallery)), ProfileView.stateKey(listOf(gallery, gallery)))
    }

    @Test
    fun cardBarsReadTodaysCountAgainstTheNextStep() {
        val trick = progress(sessions = 5, reps = 30, level = 2, repMilestone = 10)
        assertEquals(0.5, AchievementCard.fraction(trick, AchievementKind.level), 1e-9)
        assertEquals(0.6, AchievementCard.fraction(trick, AchievementKind.reps), 1e-9)
        assertEquals("Level 2", AchievementCard.headline(trick, AchievementKind.level))
        assertEquals("10 reps", AchievementCard.headline(trick, AchievementKind.reps))
    }

    @Test
    fun cardBarsFillAtTheTopOfTheLadderAndNeverOverflow() {
        val top = progress(sessions = 80, reps = 900, level = 5, repMilestone = 500)
        assertEquals(1.0, AchievementCard.fraction(top, AchievementKind.level), 0.0)
        assertEquals(1.0, AchievementCard.fraction(top, AchievementKind.reps), 0.0)
        // A level kept after its sessions dropped reads today's count, capped at a full bar.
        val kept = progress(sessions = 12, reps = 0, level = 1, repMilestone = null)
        assertEquals(1.0, AchievementCard.fraction(kept, AchievementKind.level), 0.0)
        assertEquals(0.0, AchievementCard.fraction(kept, AchievementKind.reps), 0.0)
        assertEquals("0 reps", AchievementCard.headline(kept, AchievementKind.reps))
    }

    @Test
    fun earnedRecordsReadThroughTheVocabulary() {
        val vocabulary = TrickVocabulary(
            taxonomyVersion = 1,
            entries = listOf(TrickVocabulary.Entry(canonical = "back flip", aliases = listOf("backflip"))),
        )
        fun record(trick: String) =
            EarnedAchievement(trick = trick, kind = AchievementKind.level, step = 1, earnedAt = Instant.EPOCH)
        assertEquals("Back flip", AchievementsView.earnedTrickTitle(record("backflip"), vocabulary))
        assertEquals("Cork", AchievementsView.earnedTrickTitle(record("cork"), vocabulary))
    }
}
