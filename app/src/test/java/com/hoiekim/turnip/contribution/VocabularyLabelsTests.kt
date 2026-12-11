package com.hoiekim.turnip.contribution

import com.hoiekim.turnip.trickdetection.TrickWindow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

/**
 * `SourceContribution.splitByVocabulary` and `LabelCandidates.batch` pin (`BACKEND_DESIGN.md` §1.2.25,
 * `docs/CONTRIBUTION_DESIGN.md` §4): only vocabulary names are contributed, a clip left with none isn't, and the rest
 * are suggested within the farm's limits.
 */
class VocabularyLabelsTests {
    private val videoID = "ab".repeat(32)

    private fun clip(names: List<ClipName>): ClipContribution = ClipContribution(
        clipID = UUID.randomUUID(),
        window = TrickWindow(startTime = 1.0, endTime = 2.0),
        autoDetected = true,
        names = names,
    )

    private fun source(clips: List<ClipContribution>): SourceContribution = SourceContribution(
        videoID = videoID,
        pose = ContributionPose(sampleRate = 10f, slots = List(30) { List(51) { 0.5f } }),
        clips = clips,
    )

    @Test
    fun onlyVocabularyNamesStayAndEachNewNameIsListedOnce() {
        val first = clip(listOf(ClipName("Corkscrew", LabelOrigin.typed), ClipName("raiz", LabelOrigin.typed)))
        val second = clip(listOf(ClipName("RAIZ", LabelOrigin.typed), ClipName("b twist", LabelOrigin.typed)))
        val third = clip(listOf(ClipName("hook", LabelOrigin.vocabulary)))

        val split = source(listOf(first, second, third)).splitByVocabulary(TrickVocabulary.seed)

        assertEquals(listOf("raiz", "b twist"), split.unknown)
        val known = unwrap(split.known)
        assertEquals(
            "the second clip has no known name",
            listOf(first.clipID, third.clipID),
            known.clips.map { it.clipID },
        )
        val names = known.clips.map { clip -> clip.names.map { it.name } }
        assertEquals(listOf(listOf("Corkscrew"), listOf("hook")), names)
        assertEquals(videoID, known.videoID)
    }

    @Test
    fun noClipWithAKnownNameLeavesNothingToContribute() {
        val source = source(listOf(clip(listOf(ClipName("raiz", LabelOrigin.typed)))))
        val split = source.splitByVocabulary(TrickVocabulary.seed)
        assertNull(split.known)
        assertEquals(listOf("raiz"), split.unknown)
    }

    @Test
    fun allKnownNamesSuggestNothing() {
        val source = source(listOf(clip(listOf(ClipName("cork", LabelOrigin.model)))))
        val split = source.splitByVocabulary(TrickVocabulary.seed)
        assertEquals(source, split.known)
        assertEquals(emptyList<String>(), split.unknown)
    }

    @Test
    fun droppingNamesIgnoresCaseAndSpacing() {
        val source = source(
            listOf(clip(listOf(ClipName("cork", LabelOrigin.typed), ClipName("Hook", LabelOrigin.typed)))),
        )
        val dropped = unwrap(source.droppingNames(listOf("  hook ")))
        assertEquals(listOf("cork"), dropped.clips.first().names.map { it.name })
        assertNull(source.droppingNames(listOf("cork", "HOOK")))
    }

    /**
     * The farm's rule, pinned (`BACKEND_DESIGN.md` §1.2.25): a name is known when its trimmed, whitespace-collapsed,
     * lowercased form equals that of any spelling or canonical name.
     */
    @Test
    fun aNameIsKnownByItsNormalizedForm() {
        val vocabulary = TrickVocabulary(
            taxonomyVersion = 4,
            entries = listOf(
                TrickVocabulary.Entry(canonical = "butterfly twist", aliases = emptyList()),
                TrickVocabulary.Entry(canonical = "cork", aliases = listOf("corkscrew")),
            ),
        )
        assertTrue("a canonical name with no spelling of its own", vocabulary.knows("butterfly twist"))
        assertTrue("case, a double space and padding", vocabulary.knows("  Butterfly   TWIST "))
        assertTrue("any run of whitespace", vocabulary.knows("butterfly\ttwist"))
        assertTrue(vocabulary.knows("CorkScrew"))
        assertTrue(vocabulary.knows("cork"))
        assertFalse(vocabulary.knows("butterfly-twist"))
        assertFalse("a near miss is a suggestion, not a match", vocabulary.knows("corks"))
        assertFalse(vocabulary.knows(""))
        assertTrue("a CR LF pair", vocabulary.knows("butterfly\r\ntwist"))
        assertTrue("vertical tab and form feed", vocabulary.knows("butterfly\u000B\u000Ctwist"))
    }

    /**
     * The farm's whitespace is ASCII only: a no-break space is an ordinary character, so a name spelled with one isn't
     * the name spelled with a space.
     */
    @Test
    fun aNoBreakSpaceIsNotWhitespace() {
        val vocabulary = TrickVocabulary(
            taxonomyVersion = 4,
            entries = listOf(TrickVocabulary.Entry(canonical = "butterfly twist", aliases = emptyList())),
        )
        assertFalse(vocabulary.knows("butterfly twist"))
        assertFalse("nor is it trimmed", vocabulary.knows(" butterfly twist"))
        assertEquals("a b", TrickVocabulary.farmNormalized("A B"))
        assertEquals("a b", TrickVocabulary.farmNormalized(" \tA \n B\r "))
        assertEquals(" raiz", TrickVocabulary.farmTrimmed(" raiz "))
        assertEquals(listOf("raiz "), LabelCandidates.batch(listOf(" raiz ")))
    }

    @Test
    fun aNameCountCountsEveryNameOnEveryClip() {
        val source = source(
            listOf(
                clip(listOf(ClipName("cork", LabelOrigin.typed), ClipName("hook", LabelOrigin.typed))),
                clip(listOf(ClipName("cork", LabelOrigin.typed))),
            ),
        )
        assertEquals(3, source.nameCount)
    }

    /** The farm counts a name's length in UTF-16 code units, so an emoji counts two. */
    @Test
    fun candidateLengthCountsUTF16() {
        val fits = "🤸".repeat(LabelCandidates.maximumLength / 2)
        val over = fits + "a"
        assertEquals(listOf(fits), LabelCandidates.batch(listOf(fits, over)))
    }

    @Test
    fun candidateBatchesStayWithinTheFarmsLimits() {
        val long = "x".repeat(LabelCandidates.maximumLength + 1)
        val edge = "y".repeat(LabelCandidates.maximumLength)
        assertEquals(listOf("raiz", edge), LabelCandidates.batch(listOf(" raiz ", "", "   ", "RAIZ", long, edge)))

        val many = (0 until 30).map { "name $it" }
        assertEquals(many.take(LabelCandidates.maximumCount), LabelCandidates.batch(many))
    }
}
