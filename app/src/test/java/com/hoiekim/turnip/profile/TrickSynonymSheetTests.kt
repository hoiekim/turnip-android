package com.hoiekim.turnip.profile

import com.hoiekim.turnip.contribution.TrickVocabulary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** "Same Trick As…": the tricks it lists for a search, their other spellings, and what a merge asks and leaves. */
class TrickSynonymSheetTests {
    private val vocabulary = TrickVocabulary(
        taxonomyVersion = 1,
        entries = listOf(
            TrickVocabulary.Entry(canonical = "Back Flip", aliases = listOf("back flip", "backflip", "Backflip", "BF")),
            TrickVocabulary.Entry(canonical = "Gainer", aliases = listOf("gainer flip")),
            TrickVocabulary.Entry(canonical = "Cork", aliases = emptyList()),
        ),
    )
    private val gainer = Trick(key = "gainer", name = "Gainer")
    private val cork = Trick(key = "cork", name = "Cork")
    private val hook = Trick(key = "hook", name = "hook")

    @Test
    fun otherSpellingsLeaveOutTheTricksOwnAndRepeats() {
        val backFlip = Trick(key = "back flip", name = "Back Flip")
        assertEquals(listOf("backflip", "BF"), TrickSynonymSheet.otherSpellings(backFlip, vocabulary))
        assertEquals(emptyList<String>(), TrickSynonymSheet.otherSpellings(hook, vocabulary))
    }

    @Test
    fun aSearchMatchesANameOrAnyOtherSpelling() {
        assertTrue(TrickSynonymSheet.matches(gainer, "", vocabulary))
        assertTrue(TrickSynonymSheet.matches(gainer, "  GAIN ", vocabulary))
        assertTrue(TrickSynonymSheet.matches(gainer, "flip", vocabulary))
        assertFalse(TrickSynonymSheet.matches(cork, "flip", vocabulary))
    }

    @Test
    fun ownTricksListEveryOtherOfTheUsersTricks() {
        val own = listOf(gainer, hook, cork)
        assertEquals(listOf(hook, cork), TrickSynonymSheet.matchingOwn(gainer, own, "", vocabulary))
        assertEquals(listOf(hook), TrickSynonymSheet.matchingOwn(gainer, own, "ho", vocabulary))
    }

    @Test
    fun vocabularyListLeavesOutTheTrickAndTheUsersOwn() {
        val listed = TrickSynonymSheet.matchingVocabulary(gainer, listOf(gainer, cork), "", vocabulary)
        assertEquals(listOf(Trick(key = "back flip", name = "Back Flip")), listed)
        assertEquals(listOf(cork), TrickSynonymSheet.matchingVocabulary(gainer, listOf(gainer), "cor", vocabulary))
    }

    @Test
    fun confirmationAsksAboutBothTricks() {
        assertEquals("Are “Gainer” and “Cork” the same trick?", TrickSynonymSheet.pickedTitle(gainer, cork))
        assertEquals(
            "Their clips, reps and levels count together on this phone.",
            TrickSynonymSheet.pickedMessage(contributes = false),
        )
        assertTrue(TrickSynonymSheet.pickedMessage(contributes = true).endsWith("for everyone's trick names."))
    }

    @Test
    fun aMergeLeavesTheKeptTrickAsTheVocabularySpellsIt() {
        assertEquals(
            Trick(key = "back flip", name = "Back Flip"),
            TrickSynonymSheet.keptTrick(Trick(key = "backflip", name = "backflip"), vocabulary),
        )
        assertEquals(hook, TrickSynonymSheet.keptTrick(hook, vocabulary))
    }
}
