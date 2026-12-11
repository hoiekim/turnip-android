package com.hoiekim.turnip.personalization

import com.hoiekim.turnip.foundation.TimeInterval
import com.hoiekim.turnip.profile.*
import com.hoiekim.turnip.trickmodel.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.util.UUID
import kotlin.math.abs
import kotlin.math.exp

/** Builds band segments and the runs they come from, for the keep layer's tests. */
object KeepFixture {
    /** One labeled band segment along [axis] (`PersonalFixture.axis`). */
    fun example(
        score: Float,
        axis: Int,
        kept: Boolean,
        seconds: TimeInterval = 0.0,
        poseID: String = "pose",
        startFrame: Int = 0,
    ): KeepExample = KeepExample(
        score = score,
        vector = PersonalFixture.axis(axis),
        isKept = kept,
        recordedAt = PersonalFixture.date(seconds),
        poseID = poseID,
        startFrame = startFrame,
    )

    /**
     * [count] examples of a user who keeps tricks along axis 0 and trashes those along axis 1, whatever the central
     * score, oldest first.
     */
    fun pickyExamples(count: Int, start: TimeInterval = 0.0): List<KeepExample> = (0 until count).map { index ->
        val kept = index % 2 == 0
        example(
            if (kept) 0.45f else 0.6f,
            axis = if (kept) 0 else 1,
            kept = kept,
            seconds = start + index.toDouble(),
            startFrame = index,
        )
    }

    /**
     * A run whose `window_probs` decode into one segment per entry of [scores], each a single window of 10 canonical
     * frames along its own [axes] entry, with a background window between each two: segment `k` covers frames
     * `[20k, 20k + 10)`.
     */
    fun run(scores: List<Float>, axes: List<Int>, version: String = "v1", personID: Int? = null): WindowEmbeddings {
        val rows = mutableListOf<List<Float>>()
        val probabilities = mutableListOf<List<Float>>()
        for ((score, axis) in scores.zip(axes)) {
            rows.add(PersonalFixture.axis(axis))
            probabilities.add(winning(score))
            rows.add(PersonalFixture.axis(7))
            probabilities.add(listOf(0.97f, 0.01f, 0.01f, 0.01f))
        }
        return WindowEmbeddings(
            personID = personID,
            modelVersion = version,
            descriptor = TrickModelDescriptor(
                classes = listOf("background", "cork", "gainer", "hook"),
                windowFrames = 10,
                windowStride = 10,
            ),
            rows = rows,
            probabilities = probabilities,
        )
    }

    /** A row that "cork" wins with probability [score], the rest shared so it still wins. */
    private fun winning(score: Float): List<Float> {
        val rest = (1 - score) / 3
        return listOf(rest - 0.001f, score, rest, rest + 0.001f)
    }
}

class PersonalKeepLayerTests {
    private fun layer(parameters: KeepLayerParameters, version: String = "v1"): PersonalKeepLayer =
        PersonalKeepLayer(modelVersion = version, parameters = parameters)

    private fun segment(start: Int, end: Int, score: Float, names: List<String> = listOf("cork")): TrickSegment =
        TrickSegment(
            startFrame = start,
            endFrame = end,
            score = score,
            trickNames = names,
            nameScores = names.map { score },
        )

    // The model (§4.3)

    /**
     * The prior is the central model: a band segment is proposed at 0.5 and above, exactly as `MODEL_CONTRACT.md`
     * §3.3 step 1 has it.
     */
    @Test
    fun testThePriorIsTheCentralThreshold() {
        val prior = layer(KeepLayerParameters.prior(width = 8))
        for (score in listOf(0.5f, 0.55f, 0.69f)) {
            assertEquals("$score", true, prior.keeps(score, PersonalFixture.axis(0)))
        }
        for (score in listOf(0.3f, 0.45f, 0.49f)) {
            assertEquals("$score", false, prior.keeps(score, PersonalFixture.axis(0)))
        }
    }

    @Test
    fun testScoresAreClampedSoTheLogitStaysFinite() {
        assertEquals(KeepLayerParameters.logit(0.01f), KeepLayerParameters.logit(0f), 0.0)
        assertEquals(KeepLayerParameters.logit(0.99f), KeepLayerParameters.logit(1f), 0.0)
        assertTrue(KeepLayerParameters.logit(1f).isFinite())
    }

    @Test
    fun testAnEmbeddingOfAnotherWidthIsLeftToTheCentralRule() {
        assertNull(layer(KeepLayerParameters.prior(width = 8)).keeps(0.6f, listOf(1f, 0f)))
    }

    // The fit

    @Test
    fun testWithNoExamplesTheFitIsThePrior() {
        assertEquals(KeepLayerParameters.prior(width = 8), KeepLayerFit.fit(emptyList(), width = 8))
    }

    /** At the fit's answer the objective's gradient, `Xᵀ(p − y) + 2λ(θ − θ₀)`, is zero. */
    @Test
    fun testTheFitIsTheObjectivesMinimum() {
        val examples = KeepFixture.pickyExamples(30) + listOf(
            KeepFixture.example(0.65f, axis = 0, kept = false),
            KeepFixture.example(0.35f, axis = 1, kept = true),
            KeepFixture.example(0.5f, axis = 2, kept = true),
            KeepFixture.example(0.5f, axis = 2, kept = false),
        )
        val fitted = KeepLayerFit.fit(examples, width = 8, penalty = 1.0)
        val theta = listOf(fitted.scale, fitted.offset) + fitted.weights
        val prior = listOf(1.0, 0.0) + List(8) { 0.0 }
        val gradient = theta.zip(prior).map { (value, start) -> 2 * (value - start) }.toMutableList()
        for (example in examples) {
            val features = listOf(KeepLayerParameters.logit(example.score), 1.0) + example.vector.map { it.toDouble() }
            val margin = theta.zip(features).fold(0.0) { total, (value, feature) -> total + value * feature }
            val residual = 1 / (1 + exp(-margin)) - (if (example.isKept) 1 else 0)
            for (index in gradient.indices) {
                gradient[index] += residual * features[index]
            }
        }
        assertTrue((gradient.maxOfOrNull { abs(it) } ?: 1.0) < 1e-6)
    }

    /** A penalty large enough leaves the layer the central model, whatever the user did. */
    @Test
    fun testAHeavyPenaltyKeepsTheCentralModel() {
        val fitted = KeepLayerFit.fit(KeepFixture.pickyExamples(40), width = 8, penalty = 1e9)
        assertEquals(1.0, fitted.scale, 1e-6)
        assertEquals(0.0, fitted.offset, 1e-6)
        assertTrue((fitted.weights.maxOfOrNull { abs(it) } ?: 1.0) < 1e-6)
    }

    /**
     * The `w` term learns what the user is picky about: here they keep one kind of trick and trash another, whatever
     * the central model makes of either.
     */
    @Test
    fun testTheLayerLearnsWhatTheUserKeeps() {
        val fitted = layer(KeepLayerFit.fit(KeepFixture.pickyExamples(40), width = 8))
        assertEquals(true, fitted.keeps(0.4f, PersonalFixture.axis(0)))
        assertEquals(false, fitted.keeps(0.65f, PersonalFixture.axis(1)))
    }

    /**
     * The `a, b` terms learn how picky the user is: one who trashes everything the central model is lukewarm about
     * raises the bar.
     */
    @Test
    fun testTheLayerLearnsHowPickyTheUserIs() {
        val examples = (0 until 40).map { index ->
            val kept = index % 2 == 0
            KeepFixture.example(if (kept) 0.68f else 0.52f, axis = 0, kept = kept, seconds = index.toDouble())
        }
        val fitted = layer(KeepLayerFit.fit(examples, width = 8))
        assertEquals(false, fitted.keeps(0.52f, PersonalFixture.axis(0)))
        assertEquals(true, fitted.keeps(0.68f, PersonalFixture.axis(0)))
    }

    /**
     * Labels a line can split exactly would drive an unpenalized fit to infinity; the fit stays finite and still
     * splits them.
     */
    @Test
    fun testSeparableExamplesStayFinite() {
        val fitted = KeepLayerFit.fit(KeepFixture.pickyExamples(60), width = 8, penalty = 1e-6)
        assertTrue((listOf(fitted.scale, fitted.offset) + fitted.weights).all { it.isFinite() })
        assertEquals(true, layer(fitted).keeps(0.45f, PersonalFixture.axis(0)))
        assertEquals(false, layer(fitted).keeps(0.6f, PersonalFixture.axis(1)))
    }

    @Test
    fun testAnExampleOfAnotherWidthIsLeftOut() {
        val odd = KeepExample(
            score = 0.6f,
            vector = listOf(1f, 0f),
            isKept = true,
            recordedAt = Instant.now(),
            poseID = "pose",
            startFrame = 0,
        )
        assertEquals(KeepLayerParameters.prior(width = 8), KeepLayerFit.fit(listOf(odd), width = 8))
    }

    // The gate (§5)

    @Test
    fun testTooFewExamplesAreNotMeasured() {
        assertNull(KeepLayerGate.outcome(KeepFixture.pickyExamples(19), width = 8))
        assertNotNull(KeepLayerGate.outcome(KeepFixture.pickyExamples(20), width = 8))
    }

    @Test
    fun testTooFewOfEitherLabelAreNotMeasured() {
        val mostlyKept = (0 until 26).map {
            KeepFixture.example(0.6f, axis = 0, kept = it >= 4, seconds = it.toDouble())
        }
        assertNull(KeepLayerGate.outcome(mostlyKept, width = 8))
        val mostlyTrashed = (0 until 26).map {
            KeepFixture.example(0.6f, axis = 0, kept = it < 4, seconds = it.toDouble())
        }
        assertNull(KeepLayerGate.outcome(mostlyTrashed, width = 8))
    }

    /** The newest fifth is held out, rounded up, and never fewer than five. */
    @Test
    fun testTheNewestFifthIsHeldOut() {
        assertEquals(5, KeepLayerGate.outcome(KeepFixture.pickyExamples(20), width = 8)?.heldOut)
        assertEquals(6, KeepLayerGate.outcome(KeepFixture.pickyExamples(26), width = 8)?.heldOut)
        assertEquals(8, KeepLayerGate.outcome(KeepFixture.pickyExamples(40), width = 8)?.heldOut)
    }

    @Test
    fun testALayerThatPredictsTheNewestSegmentsPasses() {
        val outcome = KeepLayerGate.outcome(KeepFixture.pickyExamples(40), width = 8)
        assertNotNull(outcome)
        assertTrue(outcome!!.personalLoss < outcome.centralLoss)
        assertTrue(outcome.passes)
    }

    /**
     * What the user did before is no guide to the newest segments here: they changed their mind, so the layer loses
     * to the central model and stays off.
     */
    @Test
    fun testALayerThatMispredictsTheNewestSegmentsFails() {
        val older = KeepFixture.pickyExamples(32)
        val newer = (0 until 8).map { index ->
            val kept = index % 2 != 0
            KeepFixture.example(
                if (kept) 0.6f else 0.45f,
                axis = if (kept) 1 else 0,
                kept = kept,
                seconds = 100.0 + index,
            )
        }
        val outcome = KeepLayerGate.outcome(older + newer, width = 8)
        assertNotNull(outcome)
        assertEquals(8, outcome!!.heldOut)
        assertFalse(outcome.passes)
    }

    /** A layer no better than the central model adds nothing, so a tie leaves it off. */
    @Test
    fun testATieLeavesTheLayerOff() {
        assertFalse(
            KeepLayerGate.Outcome(examples = 40, heldOut = 8, personalLoss = 0.6, centralLoss = 0.6).passes,
        )
        assertTrue(
            KeepLayerGate.Outcome(examples = 40, heldOut = 8, personalLoss = 0.59, centralLoss = 0.6).passes,
        )
    }

    /** Examples recorded at the same moment keep one order, so the same library always holds out the same segments. */
    @Test
    fun testTheHoldoutIsTheSameWhateverOrderTheExamplesCome() {
        val examples = KeepFixture.pickyExamples(30).map { it.copy(recordedAt = PersonalFixture.date(0.0)) }
        assertEquals(
            KeepLayerGate.outcome(examples.reversed(), width = 8),
            KeepLayerGate.outcome(examples, width = 8),
        )
    }

    // What it learns from (§3, §4.3)

    @Test
    fun testAMatchCoversHalfTheShorterOfTheTwo() {
        assertTrue(KeepExample.matches(0 to 10, 5 to 30))
        assertFalse(KeepExample.matches(0 to 10, 6 to 30))
        assertTrue(KeepExample.matches(10 to 20, 0 to 40))
        assertFalse(KeepExample.matches(0 to 10, 10 to 20))
    }

    private fun libraryClip(
        start: TimeInterval,
        end: TimeInterval,
        poseID: String?,
        recorded: TimeInterval = 1_000.0,
    ): LibraryClip = LibraryClip(
        id = UUID.randomUUID(),
        sourceAssetID = "source",
        startTime = start,
        endTime = end,
        exportAssetID = "export",
        names = emptyList(),
        isMe = true,
        isAutoDetected = true,
        proposal = null,
        poseID = poseID,
        recordedAt = PersonalFixture.date(recorded + start),
        savedAt = Instant.now(),
    )

    private fun band(start: Int, end: Int, axis: Int = 0): BandSegment =
        BandSegment(startFrame = start, endFrame = end, score = 0.55f, vector = PersonalFixture.axis(axis))

    private fun dismissed(start: Int, end: Int, poseID: String = "pose"): DismissedWindow =
        DismissedWindow(sourceAssetID = "source", poseID = poseID, startFrame = start, endFrame = end)

    /**
     * A band segment over a saved clip is kept, which covers kept proposals and "+" clips alike; one over a trashed
     * proposal is dismissed; one over neither has no label.
     */
    @Test
    fun testABandSegmentIsLabeledByWhatTheUserDidThere() {
        val examples = KeepExample.examples(
            bandSegments = mapOf("pose" to listOf(band(20, 30), band(60, 70), band(100, 110))),
            clips = listOf(libraryClip(2.0, 3.0, poseID = "pose")),
            dismissed = listOf(dismissed(58, 72)),
        ).sortedBy { it.startFrame }
        assertEquals(listOf(20, 60), examples.map { it.startFrame })
        assertEquals(listOf(true, false), examples.map { it.isKept })
    }

    /** A "+" clip over a trashed tile says a trick is there. */
    @Test
    fun testASegmentOverBothASavedClipAndATrashedProposalIsKept() {
        val examples = KeepExample.examples(
            bandSegments = mapOf("pose" to listOf(band(20, 30))),
            clips = listOf(libraryClip(2.0, 3.0, poseID = "pose")),
            dismissed = listOf(dismissed(20, 30)),
        )
        assertEquals(listOf(true), examples.map { it.isKept })
    }

    /**
     * Following everyone, each person's segments are labeled by their own clips and trashed proposals only, and a
     * pose no clip names any more contributes nothing.
     */
    @Test
    fun testEachPosesSegmentsAreLabeledByItsOwnClipsAndProposals() {
        val examples = KeepExample.examples(
            bandSegments = mapOf(
                "athlete" to listOf(band(20, 30)),
                "bystander" to listOf(band(20, 30), band(60, 70)),
                "gone" to listOf(band(20, 30)),
            ),
            clips = listOf(libraryClip(2.0, 3.0, poseID = "athlete"), libraryClip(6.0, 7.0, poseID = "bystander")),
            dismissed = listOf(dismissed(20, 30, poseID = "bystander"), dismissed(20, 30, poseID = "gone")),
        )
        val labels = LinkedHashMap<String, Boolean>()
        for (example in examples) {
            labels.putIfAbsent("${example.poseID}-${example.startFrame}", example.isKept)
        }
        assertEquals(mapOf("athlete-20" to true, "bystander-20" to false, "bystander-60" to true), labels)
    }

    /**
     * A segment happened at its source's recording date plus its offset, the clock the gate holds the newest out
     * by.
     */
    @Test
    fun testASegmentIsDatedByItsSourcePlusItsOffset() {
        val examples = KeepExample.examples(
            bandSegments = mapOf("pose" to listOf(band(20, 30), band(60, 70))),
            clips = listOf(
                libraryClip(2.0, 3.0, poseID = "pose", recorded = 5_000.0),
                libraryClip(6.0, 7.0, poseID = "pose", recorded = 5_000.0),
            ),
            dismissed = emptyList(),
        ).sortedBy { it.startFrame }
        assertEquals(
            listOf(PersonalFixture.date(5_002.0), PersonalFixture.date(5_006.0)),
            examples.map { it.recordedAt },
        )
    }

    // Band segments

    /**
     * Only segments scoring inside `[0.3, 0.7)` are the layer's, each with its embedding by §4.1's rule over its own
     * frames.
     */
    @Test
    fun testARunsBandSegmentsAreTheOnesInsideTheBand() {
        val run = KeepFixture.run(
            scores = listOf(0.29f, 0.3f, 0.55f, 0.69f, 0.7f, 0.95f),
            axes = listOf(0, 1, 2, 3, 4, 5),
        )
        val segments = run.bandSegments
        assertEquals(listOf(20, 40, 60), segments.map { it.startFrame })
        assertEquals(listOf(30, 50, 70), segments.map { it.endFrame })
        assertEquals(listOf(0.3f, 0.55f, 0.69f), segments.map { it.score })
        assertEquals(
            listOf(PersonalFixture.axis(1), PersonalFixture.axis(2), PersonalFixture.axis(3)),
            segments.map { it.vector },
        )
    }

    // Step 1 (MODEL_CONTRACT.md §3.3)

    /**
     * The layer decides the band and nothing else: a sure segment passes and a weak one never does, whatever it
     * says.
     */
    @Test
    fun testTheLayerDecidesTheBandOnly() {
        val rules = TrickProposalRules()
        val decoded = listOf(
            segment(0, 10, 0.29f),
            segment(20, 30, 0.3f),
            segment(40, 50, 0.49f),
            segment(60, 70, 0.5f),
            segment(80, 90, 0.69f),
            segment(100, 110, 0.7f),
        )
        assertEquals(listOf(60, 80, 100), rules.segments(decoded).map { it.startFrame })
        assertEquals(listOf(20, 40, 60, 80, 100), rules.segments(decoded) { true }.map { it.startFrame })
        assertEquals(listOf(100), rules.segments(decoded) { false }.map { it.startFrame })
    }

    /** Where the layer can't decide a segment, the threshold does. */
    @Test
    fun testASegmentTheLayerCantDecideFallsToTheThreshold() {
        val decoded = listOf(segment(20, 30, 0.4f), segment(60, 70, 0.6f))
        assertEquals(listOf(60), TrickProposalRules().segments(decoded) { null }.map { it.startFrame })
    }

    /**
     * NMS and merging run after the layer as written: a band segment it keeps is still suppressed by a surer one it
     * overlaps.
     */
    @Test
    fun testNMSAndMergingStillRunAfterTheLayer() {
        val decoded = listOf(segment(0, 30, 0.9f, listOf("cork")), segment(5, 30, 0.4f, listOf("gainer")))
        assertEquals(
            listOf(listOf("cork")),
            TrickProposalRules().segments(decoded) { true }.map { it.trickNames },
        )
    }

    /**
     * A run decides with a layer fit under its own model version, reading each segment's embedding; a layer from
     * another version decides nothing.
     */
    @Test
    fun testARunDecidesWithALayerFitUnderItsOwnVersion() {
        val run = KeepFixture.run(scores = listOf(0.4f, 0.6f), axes = listOf(0, 1))
        val picky = layer(
            KeepLayerParameters(scale = 1.0, offset = 0.0, weights = listOf(3.0, -3.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0)),
        )
        val keep = run.keepDecision(picky)
        assertNotNull(keep)
        assertEquals(true, keep!!(segment(0, 10, 0.4f)))
        assertEquals(false, keep(segment(20, 30, 0.6f)))

        assertNull(run.keepDecision(null))
        assertNull(run.keepDecision(layer(picky.parameters, version = "v2")))
    }
}
