package com.hoiekim.turnip.personalization

import com.hoiekim.turnip.contribution.*
import com.hoiekim.turnip.foundation.TimeInterval
import com.hoiekim.turnip.foundation.uuidString
import com.hoiekim.turnip.nameclips.*
import com.hoiekim.turnip.profile.*
import com.hoiekim.turnip.trickdetection.*
import com.hoiekim.turnip.trickmodel.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.util.UUID
import kotlin.math.sqrt

/**
 * Vectors for the personal layer's tests: one axis per direction, so which prototype is nearest is plain to read.
 */
object PersonalFixture {
    val vocabulary = TrickVocabulary(
        taxonomyVersion = 1,
        entries = listOf(
            TrickVocabulary.Entry(canonical = "cork", aliases = listOf("cork", "corkscrew")),
            TrickVocabulary.Entry(canonical = "gainer", aliases = listOf("gainer")),
            TrickVocabulary.Entry(canonical = "hook", aliases = listOf("hook")),
            TrickVocabulary.Entry(canonical = "scoot", aliases = listOf("scoot")),
        ),
    )

    /** A unit vector along [axis], leaning a little toward the next axis by [lean]. */
    fun axis(axis: Int, lean: Float = 0f, width: Int = 8): List<Float> {
        val vector = MutableList(width) { 0f }
        vector[axis] = 1f
        vector[(axis + 1) % width] = lean
        return vector.unitLength ?: vector
    }

    fun example(
        names: Map<String, Float>,
        vector: List<Float>,
        central: List<String> = emptyList(),
        listed: Set<String> = emptySet(),
        seconds: TimeInterval = 0.0,
        spellings: Map<String, String> = emptyMap(),
    ): PersonalExample = PersonalExample(
        id = UUID.randomUUID(),
        vector = vector,
        weights = names,
        spellings = spellings,
        centralKeys = central,
        listedKeys = listed,
        recordedAt = date(seconds),
    )

    fun clip(
        names: List<ClipName>,
        source: String = UUID.randomUUID().uuidString,
        seconds: TimeInterval = 0.0,
        id: UUID = UUID.randomUUID(),
        proposal: ModelProposal? = null,
        poseID: String? = null,
    ): LibraryClip = LibraryClip(
        id = id,
        sourceAssetID = source,
        startTime = 0.0,
        endTime = 1.0,
        exportAssetID = "export",
        names = names,
        isMe = true,
        isAutoDetected = true,
        proposal = proposal,
        poseID = poseID,
        recordedAt = date(seconds),
        savedAt = date(seconds),
    )

    fun typed(name: String): ClipName = ClipName(name = name, origin = LabelOrigin.typed)

    /** `Date(timeIntervalSince1970:)`. */
    fun date(seconds: TimeInterval): Instant = Instant.EPOCH.plusNanos(Math.round(seconds * 1e9))
}

/** `MODEL_CONTRACT.md` §3.5's clip embedding, on a grid where row `i` covers frames `[5i, 5i + 10)`. */
class ClipEmbeddingTests {
    private val descriptor = TrickModelDescriptor(
        classes = listOf("background", "cork", "gainer", "cork+gainer", "hook"),
        windowFrames = 10,
        windowStride = 5,
    )

    private fun embeddings(rows: List<List<Float>>, probabilities: List<List<Float>>? = null): WindowEmbeddings =
        WindowEmbeddings(
            personID = null,
            modelVersion = "v1",
            descriptor = descriptor,
            rows = rows,
            probabilities = probabilities ?: rows.map { listOf(1f, 0f, 0f, 0f, 0f) },
        )

    /** Row `i` points along axis `i`, so an embedding says exactly which rows went into it. */
    private val axisRows: List<List<Float>> get() = (0 until 8).map { PersonalFixture.axis(it) }

    private fun window(start: Double, end: Double): TrickWindow = TrickWindow(startTime = start, endTime = end)

    @Test
    fun testRowsWhollyInsideTheClipAreTheOnesItReads() {
        assertEquals(listOf(1, 2), embeddings(axisRows).rowIndices(window(0.5, 2.0)))
    }

    /** Frames 0..<15 hold rows 0 and 1 whole, and row 1 ends exactly where the clip does. */
    @Test
    fun testARowEndingExactlyAtTheClipsEndIsInside() {
        assertEquals(listOf(0, 1), embeddings(axisRows).rowIndices(window(0.0, 1.5)))
    }

    /** The mean of two orthogonal unit rows, renormalized, sits halfway between them. */
    @Test
    fun testTheEmbeddingIsTheMeanOfThoseRowsAtUnitLength() {
        val embedding = embeddings(axisRows).clipEmbedding(window(0.5, 2.0))
        assertNotNull(embedding)
        embedding!!
        assertEquals(sqrt(0.5f), embedding.vector[1], 1e-6f)
        assertEquals(sqrt(0.5f), embedding.vector[2], 1e-6f)
        assertEquals(1f, embedding.vector.dot(embedding.vector), 1e-6f)
        assertEquals("v1", embedding.modelVersion)
    }

    /**
     * A clip trimmed shorter than one window holds no row whole, so it takes the one it overlaps most: frames 7..<12
     * overlap row 0 by 3, row 1 by 5 and row 2 by 2.
     */
    @Test
    fun testAClipShorterThanAWindowTakesTheMostOverlappingRow() {
        assertEquals(listOf(1), embeddings(axisRows).rowIndices(window(0.7, 1.2)))
    }

    /** Frames 5..<10 overlap rows 0 and 1 by the same 5 frames. */
    @Test
    fun testEqualOverlapsTakeTheEarlierRow() {
        assertEquals(listOf(0), embeddings(axisRows).rowIndices(window(0.5, 1.0)))
    }

    @Test
    fun testAClipPastTheLastWindowTakesTheLastRow() {
        assertEquals(listOf(7), embeddings(axisRows).rowIndices(window(30.0, 31.0)))
    }

    @Test
    fun testAWindowIsReadInCanonicalFramesTheWayContributionReadsIt() {
        val rows = embeddings(axisRows)
        val (start, end) = ContributionPose.canonicalFrames(window(0.51, 1.49), 45)
        assertEquals(5, start)
        assertEquals(15, end)
        assertEquals(listOf(1), rows.rowIndices(window(0.51, 1.49)))
    }

    @Test
    fun testNoRowsHasNoEmbedding() {
        assertNull(embeddings(emptyList()).clipEmbedding(window(0.0, 1.0)))
    }

    @Test
    fun testAllZeroRowsHaveNoDirectionToKeep() {
        assertNull(embeddings(listOf(listOf(0f, 0f), listOf(0f, 0f))).clipEmbedding(window(0.0, 1.0)))
    }

    // The central model's names for a clip

    @Test
    fun testCentralNamesComeSurestFirstWithoutTheBackground() {
        val probabilities = listOf(listOf(0.5f, 0.1f, 0.3f, 0f, 0.1f))
        val embedding = embeddings(listOf(listOf(1f, 0f)), probabilities).clipEmbedding(window(0.0, 1.0))
        assertEquals(listOf("gainer", "cork", "hook"), embedding?.centralNames)
    }

    /** `cork+gainer` is a class of its own: each of its names takes its score when that beats the name's own class. */
    @Test
    fun testACombosClassScoresBothItsNames() {
        val probabilities = listOf(listOf(0.1f, 0.1f, 0f, 0.7f, 0.1f))
        val embedding = embeddings(listOf(listOf(1f, 0f)), probabilities).clipEmbedding(window(0.0, 1.0))
        assertEquals(listOf("cork", "gainer", "hook"), embedding?.centralNames)
    }

    /** The same rows the embedding reads, averaged: hook only wins row 0, which this clip leaves out. */
    @Test
    fun testCentralNamesReadTheClipsOwnRows() {
        val rows = (0 until 3).map { PersonalFixture.axis(it) }
        val probabilities = listOf(
            listOf(0f, 0f, 0f, 0f, 1f),
            listOf(0f, 1f, 0f, 0f, 0f),
            listOf(0f, 0.6f, 0.4f, 0f, 0f),
        )
        val embedding = embeddings(rows, probabilities).clipEmbedding(window(0.5, 2.0))
        assertEquals("cork", embedding?.centralNames?.first())
        assertEquals("hook", embedding?.centralNames?.last())
    }

    /** Every clip gets three to compare, so the gate's central side isn't short of what §5 cuts it at. */
    @Test
    fun testAClipGetsEveryNameTheModelCanOffer() {
        val embedding = embeddings(listOf(listOf(1f, 0f))).clipEmbedding(window(0.0, 1.0))
        assertEquals(setOf("cork", "gainer", "hook"), embedding?.centralNames?.toSet())
    }
}

class NamePrototypesTests {
    private val vocabulary = PersonalFixture.vocabulary

    private fun prototypes(examples: List<PersonalExample>): Map<String, NamePrototype> =
        NamePrototypes(examples).all().associateBy { it.key }

    @Test
    fun testANameNeedsThreeClips() {
        val two = (0 until 2).map { PersonalFixture.example(mapOf("cork" to 1f), vector = PersonalFixture.axis(0)) }
        assertTrue(NamePrototypes(two).all().isEmpty())
        val three = two + PersonalFixture.example(mapOf("cork" to 1f), vector = PersonalFixture.axis(0))
        assertEquals(listOf("cork"), NamePrototypes(three).all().map { it.key })
    }

    /** A kept pre-fill counts half: two clips along one axis and one along another give 2 : 0.5. */
    @Test
    fun testAPrototypeWeighsItsClipsByOrigin() {
        val prototype = prototypes(
            listOf(
                PersonalFixture.example(mapOf("cork" to 1f), vector = PersonalFixture.axis(0)),
                PersonalFixture.example(mapOf("cork" to 1f), vector = PersonalFixture.axis(0)),
                PersonalFixture.example(mapOf("cork" to 0.5f), vector = PersonalFixture.axis(1)),
            ),
        )["cork"]
        assertNotNull(prototype)
        prototype!!
        assertEquals(4f, prototype.vector[0] / prototype.vector[1], 1e-5f)
        assertEquals(1f, prototype.vector.dot(prototype.vector), 1e-5f)
    }

    @Test
    fun testOriginWeights() {
        assertEquals(1f, PersonalExample.weight(LabelOrigin.typed), 0f)
        assertEquals(1f, PersonalExample.weight(LabelOrigin.vocabulary), 0f)
        assertEquals(0.5f, PersonalExample.weight(LabelOrigin.model), 0f)
    }

    private fun examples(
        clips: List<LibraryClip>,
        vector: List<Float> = PersonalFixture.axis(0),
    ): List<PersonalExample> {
        val embedding = ClipEmbedding(modelVersion = "v1", vector = vector, centralNames = emptyList())
        val embeddings = clips.associate { it.id.uuidString to embedding }
        return PersonalExample.examples(clips, embeddings = embeddings, vocabulary = vocabulary)
    }

    /** A combo adds its embedding to each of its names. */
    @Test
    fun testAComboCountsTowardEachOfItsNames() {
        val clips = (0 until 3).map {
            PersonalFixture.clip(listOf(PersonalFixture.typed("cork"), PersonalFixture.typed("hook")))
        }
        assertEquals(setOf("cork", "hook"), NamePrototypes(examples(clips)).all().map { it.key }.toSet())
    }

    /** `cork-hook` written as one name resolves the way grouping resolves it. */
    @Test
    fun testAComboWrittenAsOneNameCountsTowardEachPart() {
        val clips = (0 until 3).map { PersonalFixture.clip(listOf(PersonalFixture.typed("cork-hook"))) }
        assertEquals(setOf("cork", "hook"), NamePrototypes(examples(clips)).all().map { it.key }.toSet())
    }

    /** An alias and its canonical name on one clip are one key: it counts once, at the higher weight. */
    @Test
    fun testTwoNamesWithOneKeyCountOnceAtTheHigherWeight() {
        val clip = PersonalFixture.clip(
            listOf(
                ClipName(name = "corkscrew", origin = LabelOrigin.model),
                ClipName(name = "cork", origin = LabelOrigin.vocabulary),
            ),
        )
        val example = examples(listOf(clip)).firstOrNull()
        assertNotNull(example)
        example!!
        assertEquals(mapOf("cork" to 1f), example.weights)
        assertTrue("two clips, not four", NamePrototypes(listOf(example, example)).all().isEmpty())
    }

    @Test
    fun testAMappedNameShowsAsTheCanonicalName() {
        val clips = (0 until 3).map { PersonalFixture.clip(listOf(PersonalFixture.typed("Corkscrew"))) }
        assertEquals(listOf("cork"), NamePrototypes(examples(clips)).all().map { it.name })
    }

    /** A name the vocabulary doesn't map keeps the user's own spelling, the latest they used. */
    @Test
    fun testAnUnmappedNameShowsAsTheMostRecentSpelling() {
        val clips = listOf(
            PersonalFixture.clip(listOf(PersonalFixture.typed("Flash Kick")), seconds = 10.0),
            PersonalFixture.clip(listOf(PersonalFixture.typed("flash KICK")), seconds = 30.0),
            PersonalFixture.clip(listOf(PersonalFixture.typed("flash kick")), seconds = 20.0),
        )
        val all = NamePrototypes(examples(clips)).all()
        assertEquals(listOf("flash kick"), all.map { it.key })
        assertEquals(listOf("flash KICK"), all.map { it.name })
    }

    @Test
    fun testOnlyNamedClipsWithAnEmbeddingAreExamples() {
        val named = PersonalFixture.clip(listOf(PersonalFixture.typed("cork")))
        val unnamed = PersonalFixture.clip(emptyList())
        val unembedded = PersonalFixture.clip(listOf(PersonalFixture.typed("cork")))
        val embedding = ClipEmbedding(modelVersion = "v1", vector = PersonalFixture.axis(0), centralNames = emptyList())
        val examples = PersonalExample.examples(
            listOf(named, unnamed, unembedded),
            embeddings = mapOf(named.id.uuidString to embedding, unnamed.id.uuidString to embedding),
            vocabulary = vocabulary,
        )
        assertEquals(listOf(named.id), examples.map { it.id })
    }

    /** What tier 1 lists for a clip is what its video's other clips are named, embedded or not. */
    @Test
    fun testListedKeysAreTheVideosOtherClipsNames() {
        val clip = PersonalFixture.clip(listOf(PersonalFixture.typed("cork")), source = "video")
        val sibling = PersonalFixture.clip(listOf(PersonalFixture.typed("hook")), source = "video")
        val elsewhere = PersonalFixture.clip(listOf(PersonalFixture.typed("scoot")), source = "other")
        val embedding = ClipEmbedding(modelVersion = "v1", vector = PersonalFixture.axis(0), centralNames = emptyList())
        val examples = PersonalExample.examples(
            listOf(clip, sibling, elsewhere),
            embeddings = mapOf(clip.id.uuidString to embedding),
            vocabulary = vocabulary,
        )
        assertNotNull(examples.firstOrNull())
        assertEquals(setOf("hook"), examples.first().listedKeys)
    }

    @Test
    fun testCentralNamesBecomeKeysInTheirOrderEachOnce() {
        val clip = PersonalFixture.clip(listOf(PersonalFixture.typed("cork")))
        val embedding = ClipEmbedding(
            modelVersion = "v1",
            vector = PersonalFixture.axis(0),
            centralNames = listOf("hook", "corkscrew", "cork"),
        )
        val examples = PersonalExample.examples(
            listOf(clip),
            embeddings = mapOf(clip.id.uuidString to embedding),
            vocabulary = vocabulary,
        )
        assertNotNull(examples.firstOrNull())
        assertEquals(listOf("hook", "cork"), examples.first().centralKeys)
    }

    /** Leaving a clip out by subtraction gives what building without it gives. */
    @Test
    fun testLeavingAClipOutMatchesNeverHavingIt() {
        val kept = (0 until 3).map {
            PersonalFixture.example(mapOf("cork" to 1f), vector = PersonalFixture.axis(0, lean = it.toFloat() / 5))
        }
        val left = PersonalFixture.example(mapOf("cork" to 0.5f), vector = PersonalFixture.axis(3))
        val subtracted = NamePrototypes(kept + left).all(left).firstOrNull()
        val without = NamePrototypes(kept).all().firstOrNull()
        assertNotNull(subtracted)
        assertNotNull(without)
        for ((lhs, rhs) in subtracted!!.vector.zip(without!!.vector)) {
            assertEquals(rhs, lhs, 1e-5f)
        }
    }

    @Test
    fun testLeavingOutAThirdClipTakesTheNameBelowTheMinimum() {
        val examples = (0 until 3).map {
            PersonalFixture.example(mapOf("cork" to 1f), vector = PersonalFixture.axis(0))
        }
        assertTrue(NamePrototypes(examples).all(examples[0]).isEmpty())
    }
}

/** The tiers of `docs/PERSONALIZATION_DESIGN.md` §4.2. */
class PersonalSuggestionsTests {
    private val vocabulary = PersonalFixture.vocabulary

    private fun prototype(key: String, axis: Int, name: String? = null): NamePrototype =
        NamePrototype(key = key, name = name ?: key, vector = PersonalFixture.axis(axis))

    private val ranking: PersonalNameRanking
        get() = PersonalNameRanking(
            modelVersion = "v1",
            prototypes = listOf(
                prototype("cork", axis = 0),
                prototype("gainer", axis = 1),
                prototype("hook", axis = 2),
                prototype("scoot", axis = 3),
                prototype("flash kick", axis = 4, name = "Flash Kick"),
            ),
            vocabulary = vocabulary,
        )

    /** Near axis 2, with axis 1 next and axis 0 after it. */
    private val target = listOf(0.1f, 0.3f, 0.9f, 0f, 0f, 0f, 0f, 0f).unitLength ?: emptyList()

    @Test
    fun testUsedNamesOrderByCloseness() {
        val suggestions = ranking.suggestions(target, used = listOf("cork", "gainer", "hook"), given = emptyList())
        assertEquals(listOf("hook", "gainer", "cork"), suggestions.used)
    }

    @Test
    fun testAUsedNameWithNoPrototypeFollowsTheOnesThatHaveOne() {
        val suggestions = ranking.suggestions(
            target,
            used = listOf("spin", "cork", "twist", "hook"),
            given = emptyList(),
        )
        assertEquals(listOf("hook", "cork", "spin", "twist"), suggestions.used)
    }

    @Test
    fun testTheNearestThreeFollowNotAlreadyListed() {
        val suggestions = ranking.suggestions(target, used = listOf("hook"), given = emptyList())
        assertEquals(3, suggestions.nearest.size)
        assertEquals(listOf("gainer", "cork"), suggestions.nearest.take(2))
        assertFalse(suggestions.nearest.contains("hook"))
    }

    @Test
    fun testANameTheClipAlreadyHasIsntSuggested() {
        val suggestions = ranking.suggestions(
            target,
            used = emptyList(),
            given = listOf(PersonalFixture.typed("Hook")),
        )
        assertFalse(suggestions.nearest.contains("hook"))
        assertEquals("gainer", suggestions.nearest.firstOrNull())
    }

    /** `corkscrew` is listed, so its canonical name isn't offered as if it were a different name. */
    @Test
    fun testAnAliasListsItsCanonicalName() {
        val suggestions = ranking.suggestions(PersonalFixture.axis(0), used = listOf("corkscrew"), given = emptyList())
        assertFalse(suggestions.nearest.contains("cork"))
    }

    @Test
    fun testAnUnmappedNameShowsAsTheUserSpellsIt() {
        val suggestions = ranking.suggestions(PersonalFixture.axis(4), used = emptyList(), given = emptyList())
        assertEquals("Flash Kick", suggestions.nearest.firstOrNull())
    }

    // On screen

    private fun ordered(
        draft: String = "",
        given: List<ClipName> = emptyList(),
        used: List<String> = emptyList(),
        nearest: List<String> = emptyList(),
        belowBar: List<String> = emptyList(),
    ): List<String> = NamingSuggestions.ordered(
        draft = draft,
        given = given,
        suggested = PersonalSuggestions(used = used, nearest = nearest, belowBar = belowBar),
        vocabulary = vocabulary,
    )

    @Test
    fun testTheVideosNamesLeadThenTheNearestThenTheVocabulary() {
        assertEquals(
            listOf("hook", "Flash Kick", "scoot", "cork", "gainer"),
            ordered(used = listOf("hook"), nearest = listOf("Flash Kick", "scoot")),
        )
    }

    /** Tier 3 sits after tier 2 and before the rest of the vocabulary. */
    @Test
    fun testBelowBarNamesFollowTheNearestAndLeadTheVocabulary() {
        assertEquals(
            listOf("hook", "scoot", "gainer", "cork"),
            ordered(used = listOf("hook"), nearest = listOf("scoot"), belowBar = listOf("gainer")),
        )
    }

    /** A below-bar name a higher tier already lists, or the clip already has, isn't repeated. */
    @Test
    fun testABelowBarNameIsSuggestedOnce() {
        assertEquals(
            listOf("gainer", "hook", "cork", "scoot"),
            ordered(used = listOf("gainer"), nearest = listOf("hook"), belowBar = listOf("gainer", "cork")),
        )
        assertEquals(
            listOf("cork", "hook", "scoot"),
            ordered(given = listOf(PersonalFixture.typed("gainer")), belowBar = listOf("gainer", "cork")),
        )
    }

    /** Tier 3 follows the draft like the other personal tiers. */
    @Test
    fun testBelowBarNamesFollowTheDraft() {
        assertEquals(listOf("gainer"), ordered(draft = "gai", belowBar = listOf("gainer", "cork")))
    }

    @Test
    fun testWithNoPersonalNamesTheOrderIsTheVideosThenTheVocabulary() {
        assertEquals(listOf("scoot", "cork", "gainer", "hook"), ordered(used = listOf("scoot")))
    }

    @Test
    fun testPersonalNamesFollowTheDraftLikeTheVideosNames() {
        assertEquals(
            listOf("Flash Kick"),
            ordered(draft = "fla", used = listOf("hook"), nearest = listOf("Flash Kick")),
        )
    }

    @Test
    fun testANameIsSuggestedOnceHoweverManyTiersHaveIt() {
        assertEquals(
            listOf("hook", "gainer", "cork", "scoot"),
            ordered(used = listOf("hook"), nearest = listOf("Hook", "gainer")),
        )
    }

    @Test
    fun testANameTheClipHasIsLeftOut() {
        assertEquals(
            listOf("gainer", "cork", "scoot"),
            ordered(given = listOf(PersonalFixture.typed("HOOK")), used = listOf("hook"), nearest = listOf("gainer")),
        )
    }

    @Test
    fun testAtMostEightShow() {
        val used = (0 until 6).map { "trick $it" }
        assertEquals(8, ordered(used = used, nearest = listOf("a", "b", "c")).size)
    }

    /** Picking from tier 2 is any other pick: the farm can't tell it from one. */
    @Test
    fun testOriginIsWhatItIsForAnyOtherPick() {
        assertEquals(LabelOrigin.vocabulary, NamingSuggestions.origin("gainer", vocabulary))
        assertEquals(LabelOrigin.vocabulary, NamingSuggestions.origin("corkscrew", vocabulary))
        assertEquals(LabelOrigin.typed, NamingSuggestions.origin("Flash Kick", vocabulary))
    }
}

/**
 * `docs/PERSONALIZATION_DESIGN.md` §5. Ten clips of `flash kick` along one axis: the name the central model can't
 * say.
 */
class NameRankingGateTests {
    private fun flashKicks(count: Int, central: List<String> = listOf("cork")): List<PersonalExample> =
        (0 until count).map {
            PersonalFixture.example(
                mapOf("flash kick" to 1f),
                vector = PersonalFixture.axis(0),
                central = central,
                seconds = it.toDouble(),
            )
        }

    private fun outcome(examples: List<PersonalExample>): NameRankingGate.Outcome {
        val outcome = NameRankingGate.outcome(examples)
        assertNotNull(outcome)
        return outcome!!
    }

    @Test
    fun testTooFewClipsSayNothing() {
        assertNull(NameRankingGate.outcome(flashKicks(9)))
        assertNotNull(NameRankingGate.outcome(flashKicks(10)))
    }

    /** A name outside the vocabulary can never be a central hit, so ranking wins every clip. */
    @Test
    fun testRankingPassesWhenItBeatsTheCentralModel() {
        val outcome = outcome(flashKicks(10))
        assertEquals(NameRankingGate.Outcome(clips = 10, personalHits = 10, centralHits = 0), outcome)
        assertTrue(outcome.passes)
    }

    @Test
    fun testRankingFailsWhenTheCentralModelBeatsIt() {
        val corks = (0 until 10).map { index ->
            PersonalFixture.example(
                mapOf("cork" to 1f),
                vector = PersonalFixture.axis(index % 8),
                central = listOf("cork"),
            )
        }
        val outcome = outcome(corks)
        assertEquals(10, outcome.centralHits)
        assertFalse(outcome.passes)
    }

    @Test
    fun testATieLeavesRankingOff() {
        val outcome = outcome(flashKicks(10, central = listOf("flash kick")))
        assertEquals(outcome.centralHits, outcome.personalHits)
        assertFalse(outcome.passes)
    }

    /**
     * Three clips of a name, ten clips in all: held out, each leaves its name two clips and no prototype, so a clip
     * can't be a hit on its own evidence.
     */
    @Test
    fun testAHeldOutClipIsNotInItsOwnPrototype() {
        val rare = (0 until 3).map { PersonalFixture.example(mapOf("rare" to 1f), vector = PersonalFixture.axis(it)) }
        val others = (0 until 7).map {
            PersonalFixture.example(mapOf("other $it" to 1f), vector = PersonalFixture.axis(7))
        }
        assertEquals(0, outcome(rare + others).personalHits)
    }

    @Test
    fun testOnlyTheNewestFiftyClipsAreHeldOut() {
        val old = (0 until 60).map {
            PersonalFixture.example(mapOf("cork" to 1f), vector = PersonalFixture.axis(0), seconds = 0.0)
        }
        val new = (0 until 50).map {
            PersonalFixture.example(mapOf("hook" to 1f), vector = PersonalFixture.axis(1), seconds = 100.0 + it)
        }
        val outcome = outcome(old + new)
        assertEquals(50, outcome.clips)
        assertEquals(50, outcome.personalHits)
    }

    /**
     * Every clip counts toward the prototypes, not just the fifty held out: only the two older hooks keep a held-out
     * hook's name above the three clips a prototype needs.
     */
    @Test
    fun testClipsOlderThanTheFiftyStillShapeThePrototypes() {
        val old = (0 until 2).map {
            PersonalFixture.example(mapOf("hook" to 1f), vector = PersonalFixture.axis(1), seconds = 0.0)
        }
        val corks = (0 until 48).map { index ->
            PersonalFixture.example(mapOf("cork" to 1f), vector = PersonalFixture.axis(0), seconds = 100.0 + index)
        }
        val hooks = (0 until 2).map { index ->
            PersonalFixture.example(mapOf("hook" to 1f), vector = PersonalFixture.axis(1), seconds = 200.0 + index)
        }
        val outcome = outcome(old + corks + hooks)
        assertEquals(50, outcome.clips)
        assertEquals(50, outcome.personalHits)
    }

    /** The central model's fourth name doesn't count, however right it is. */
    @Test
    fun testTheCentralSideIsCutAtThreeNames() {
        val clips = flashKicks(10, central = listOf("a", "b", "c", "flash kick"))
        assertEquals(0, outcome(clips).centralHits)
    }

    /** Four names closer than the clip's own leave it fourth, so tier 2 doesn't reach it. */
    @Test
    fun testThePersonalSideIsCutAtThreeNames() {
        val clips = mutableListOf<PersonalExample>()
        for ((index, key) in listOf("a", "b", "c").withIndex()) {
            clips += (0 until 3).map {
                PersonalFixture.example(
                    mapOf(key to 1f),
                    vector = PersonalFixture.axis(0, lean = index.toFloat() * 0.01f),
                    seconds = 0.0,
                )
            }
        }
        val far = (0 until 4).map { index ->
            PersonalFixture.example(mapOf("far" to 1f), vector = PersonalFixture.axis(4), seconds = 10.0 + index)
        }
        val held = PersonalFixture.example(mapOf("far" to 1f), vector = PersonalFixture.axis(0), seconds = 100.0)
        val outcome = outcome(clips + far + held)
        val withoutHeld = outcome(clips + far)
        assertEquals("the held clip's name is fourth, so it's no hit", withoutHeld.personalHits, outcome.personalHits)
    }

    /** A combo clip with both names among the three is one hit, not two. */
    @Test
    fun testAClipCountsOnceHoweverManyOfItsNamesHit() {
        val combos = (0 until 10).map { index ->
            PersonalFixture.example(
                mapOf("a" to 1f, "b" to 1f),
                vector = PersonalFixture.axis(0),
                seconds = index.toDouble(),
            )
        }
        assertEquals(10, outcome(combos).personalHits)
    }

    /**
     * A name already on the video's other clips is in tier 1 either way, so finding it again is no credit to either
     * side.
     */
    @Test
    fun testNamesTier1ListsScoreForNeitherSide() {
        val session = (0 until 10).map { index ->
            PersonalFixture.example(
                mapOf("cork" to 1f),
                vector = PersonalFixture.axis(0),
                central = listOf("cork"),
                listed = setOf("cork"),
                seconds = index.toDouble(),
            )
        }
        val outcome = outcome(session)
        assertEquals(0, outcome.personalHits)
        assertEquals(0, outcome.centralHits)
    }

    /** With a listed name out of the way, the next name moves up to third on each side. */
    @Test
    fun testBothSidesFillTheirThreeAfterListedNamesComeOut() {
        val clips = (0 until 10).map { index ->
            PersonalFixture.example(
                mapOf("hit" to 1f),
                vector = PersonalFixture.axis(0),
                central = listOf("listed", "a", "b", "hit"),
                listed = setOf("listed"),
                seconds = index.toDouble(),
            )
        }
        assertEquals(10, outcome(clips).centralHits)
    }
}
