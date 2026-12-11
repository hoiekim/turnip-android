package com.hoiekim.turnip.trickmodel

import com.hoiekim.turnip.contribution.*
import com.hoiekim.turnip.pose.*
import com.hoiekim.turnip.trickdetection.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/**
 * The trick model's input, its decoding and the client's postprocessing (`MODEL_CONTRACT.md` §3.1–§3.4), as pure
 * functions over hand-made values.
 */
class TrickModelTests {
    private val descriptor = TrickModelDescriptor(
        classes = listOf("background", "cork", "gainer", "cork+gainer"), windowFrames = 16, windowStride = 8,
    )

    private fun row(winner: Int, probability: Float): List<Float> {
        val row = MutableList(4) { (1 - probability) / 3 }
        row[winner] = probability
        return row
    }

    private fun segment(
        start: Int,
        end: Int,
        score: Float,
        names: List<String> = listOf("cork"),
        nameScores: List<Float>? = null,
    ) = TrickSegment(
        startFrame = start, endFrame = end, score = score, trickNames = names,
        nameScores = nameScores ?: names.map { score },
    )

    // MARK: - Decoding (§3.2.1)

    @Test
    fun windowCountFollowsTheContractsFormula() {
        assertEquals(0, descriptor.windowCount(15))
        assertEquals(1, descriptor.windowCount(16))
        assertEquals(1, descriptor.windowCount(23))
        assertEquals(2, descriptor.windowCount(24))
        assertEquals(74, descriptor.windowCount(600))
    }

    /**
     * A run of windows with one class is one segment from the first window's start to the last one's end, scored by
     * the mean of the winning probability; background is never a segment.
     */
    @Test
    fun consecutiveWindowsOfOneClassBecomeOneSegment() {
        val segments = descriptor.segments(
            listOf(row(0, 0.9f), row(1, 0.9f), row(1, 0.7f), row(0, 0.8f), row(2, 0.6f)),
        )
        assertEquals(2, segments.size)
        assertEquals(8, segments[0].startFrame)
        assertEquals(32, segments[0].endFrame)
        assertEquals(0.8f, segments[0].score, 1e-6f)
        assertEquals(listOf("cork"), segments[0].trickNames)
        assertEquals(32, segments[1].startFrame)
        assertEquals(48, segments[1].endFrame)
        assertEquals(listOf("gainer"), segments[1].trickNames)
    }

    @Test
    fun twoClassesBackToBackAreTwoSegments() {
        val segments = descriptor.segments(listOf(row(1, 0.9f), row(2, 0.9f)))
        assertEquals(listOf(listOf("cork"), listOf("gainer")), segments.map { it.trickNames })
        assertEquals(listOf(16, 24), segments.map { it.endFrame })
    }

    /** A combo is one class; its names are the class split on the separator, each carrying the segment's score. */
    @Test
    fun aComboClassSplitsIntoItsNames() {
        val segment = descriptor.segments(listOf(row(3, 0.75f))).firstOrNull()
        assertEquals(listOf("cork", "gainer"), segment?.trickNames)
        assertEquals(listOf(0.75f, 0.75f), segment?.nameScores)
    }

    /** An exact tie goes to the first class, as numpy's argmax breaks it in training. */
    @Test
    fun aTieGoesToTheFirstClass() {
        assertEquals(emptyList<TrickSegment>(), descriptor.segments(listOf(listOf(0.4f, 0.4f, 0.1f, 0.1f))))
        assertEquals(
            listOf("cork"),
            descriptor.segments(listOf(listOf(0.1f, 0.4f, 0.4f, 0.1f))).firstOrNull()?.trickNames,
        )
    }

    @Test
    fun aSegmentsWindowIsItsFramesAtTenHertz() {
        assertEquals(TrickWindow(startTime = 12.0, endTime = 17.5), segment(120, 175, 0.9f).window)
    }

    // MARK: - Postprocessing (§3.3 steps 1–3)

    @Test
    fun segmentsBelowTheThresholdAreDropped() {
        val rules = TrickProposalRules()
        assertEquals(
            listOf(40),
            rules.segments(listOf(segment(0, 16, 0.49f), segment(40, 56, 0.5f))).map { it.startFrame },
        )
    }

    /** Suppression ignores names: of two segments overlapping by more than half, only the surer stays. */
    @Test
    fun suppressionKeepsTheHigherScoreWhateverTheNames() {
        val rules = TrickProposalRules()
        val kept = rules.segments(
            listOf(
                segment(2, 22, 0.6f, listOf("gainer")),
                segment(0, 20, 0.9f, listOf("cork")),
                segment(10, 30, 0.7f, listOf("gainer")),
            ),
        )
        assertEquals(listOf(0, 10), kept.map { it.startFrame })
        assertEquals(listOf(listOf("cork"), listOf("gainer")), kept.map { it.trickNames })
    }

    @Test
    fun anOverlapOfExactlyHalfIsNotSuppressed() {
        val rules = TrickProposalRules()
        assertEquals(0.5f, TrickProposalRules.overlap(segment(0, 30, 0.9f), segment(10, 40, 0.6f)), 0f)
        assertEquals(
            2,
            rules.segments(listOf(segment(0, 30, 0.9f, listOf("cork")), segment(10, 40, 0.6f, listOf("gainer")))).size,
        )
    }

    /**
     * Fewer than five frames apart, segments with the same names are one, spanning both and as sure as the surer part;
     * five apart, or with other names, they stay two.
     */
    @Test
    fun sameNamesFewerThanFiveFramesApartMerge() {
        val rules = TrickProposalRules()
        val merged = rules.segments(listOf(segment(0, 16, 0.6f), segment(20, 36, 0.8f)))
        assertEquals(listOf(segment(0, 36, 0.8f)), merged)

        assertEquals(2, rules.segments(listOf(segment(0, 16, 0.6f), segment(21, 37, 0.8f))).size)
        assertEquals(
            2,
            rules.segments(listOf(segment(0, 16, 0.6f, listOf("cork")), segment(16, 32, 0.8f, listOf("gainer")))).size,
        )
    }

    @Test
    fun aMergeReachesPastASegmentWithOtherNames() {
        val rules = TrickProposalRules()
        val result = rules.segments(
            listOf(segment(0, 16, 0.6f), segment(12, 22, 0.7f, listOf("gainer")), segment(18, 34, 0.8f)),
        )
        assertEquals(listOf(segment(0, 34, 0.8f), segment(12, 22, 0.7f, listOf("gainer"))), result)
    }

    @Test
    fun aMergedSegmentKeepsEachNamesHigherScore() {
        val rules = TrickProposalRules()
        val names = listOf("cork", "gainer")
        val merged = rules.segments(
            listOf(
                segment(0, 16, 0.6f, names, nameScores = listOf(0.6f, 0.3f)),
                segment(18, 34, 0.7f, names, nameScores = listOf(0.4f, 0.7f)),
            ),
        )
        assertEquals(listOf(0.6f, 0.7f), merged.firstOrNull()?.nameScores)
    }

    // MARK: - Pre-fill, blind sample, provenance (§3.3 steps 4–6)

    @Test
    fun onlyNamesAtOrAboveTheBarArePrefilled() {
        val rules = TrickProposalRules(blindSampleRate = 0.0)
        val generator = SplitMix64(seed = 1u)
        val proposal = rules.proposal(
            segment(0, 16, 0.9f, listOf("cork", "gainer"), nameScores = listOf(0.5f, 0.49f)),
            modelVersion = "trick-v1.3", generator = generator,
        )
        assertEquals(
            ModelProposal(
                modelVersion = "trick-v1.3", suggestedNames = listOf("cork"), belowBarNames = listOf("gainer"),
                suggestionsWithheld = false,
            ),
            proposal,
        )
        assertEquals(listOf(ClipName(name = "cork", origin = LabelOrigin.model)), proposal.prefilledNames)
    }

    /** A segment none of whose names clears the bar is still a proposal, just a window with no names. */
    @Test
    fun aSegmentWithNoConfidentNameIsStillProposed() {
        val rules = TrickProposalRules(blindSampleRate = 0.0)
        val generator = SplitMix64(seed = 1u)
        val proposal = rules.proposal(
            segment(0, 16, 0.6f, listOf("cork"), nameScores = listOf(0.3f)), modelVersion = "v", generator = generator,
        )
        assertEquals(emptyList<String>(), proposal.suggestedNames)
        assertEquals(listOf("cork"), proposal.belowBarNames)
        assertEquals(emptyList<ClipName>(), proposal.prefilledNames)
    }

    /** Below-bar names keep their score order. */
    @Test
    fun belowBarNamesAreKeptInScoreOrder() {
        val rules = TrickProposalRules(blindSampleRate = 0.0)
        val generator = SplitMix64(seed = 1u)
        val proposal = rules.proposal(
            segment(0, 16, 0.9f, listOf("cork", "gainer", "hook"), nameScores = listOf(0.1f, 0.49f, 0.3f)),
            modelVersion = "v", generator = generator,
        )
        assertEquals(emptyList<String>(), proposal.suggestedNames)
        assertEquals(listOf("gainer", "hook", "cork"), proposal.belowBarNames)
        assertEquals(emptyList<ClipName>(), proposal.prefilledNames)
    }

    /** A blind clip records its below-bar names like its confident ones; the chips drop them. */
    @Test
    fun aBlindClipRecordsItsBelowBarNames() {
        val rules = TrickProposalRules(blindSampleRate = 1.0)
        val generator = SplitMix64(seed = 1u)
        val proposal = rules.proposal(
            segment(0, 16, 0.6f, listOf("cork"), nameScores = listOf(0.3f)), modelVersion = "v", generator = generator,
        )
        assertTrue(proposal.suggestionsWithheld)
        assertEquals(listOf("cork"), proposal.belowBarNames)
        assertEquals(emptyList<ClipName>(), proposal.prefilledNames)
    }

    /** A blind clip starts with no names but records the ones it would have had. */
    @Test
    fun aBlindClipRecordsItsNamesButStartsWithoutThem() {
        val rules = TrickProposalRules(blindSampleRate = 1.0)
        val generator = SplitMix64(seed = 1u)
        val proposal = rules.proposal(segment(0, 16, 0.9f), modelVersion = "v", generator = generator)
        assertTrue(proposal.suggestionsWithheld)
        assertEquals(listOf("cork"), proposal.suggestedNames)
        assertEquals(emptyList<ClipName>(), proposal.prefilledNames)
    }

    @Test
    fun aboutATenthOfClipsAreDrawnBlind() {
        val rules = TrickProposalRules()
        val generator = SplitMix64(seed = 7u)
        val blind = (0 until 10_000).count {
            rules.proposal(segment(0, 16, 0.9f), modelVersion = "v", generator = generator).suggestionsWithheld
        }
        assertTrue("$blind of 10,000 drawn blind", blind in 900..1_100)
    }

    // MARK: - Input (§3.1, §3.4)

    private fun slot(value: Float): List<Float> = List(51) { value }

    @Test
    fun aTenHertzGridPassesThrough() {
        awaitingPortOf("contribution") {
            val slots = listOf(slot(0.1f), null, slot(0.3f))
            assertEquals(slots, ContributionPose(sampleRate = 10f, slots = slots).canonicalSlots)
        }
    }

    /** 20 Hz down to 10: every canonical time lands on a grid slot, which is copied as it is. */
    @Test
    fun downsamplingCopiesTheSlotsTheCanonicalTimesLandOn() {
        awaitingPortOf("contribution") {
            val pose = ContributionPose(sampleRate = 20f, slots = listOf(slot(0f), slot(1f), null, slot(3f), slot(4f)))
            assertEquals(listOf(slot(0f), null, slot(4f)), pose.canonicalSlots)
        }
    }

    /**
     * 4 Hz up to 10: in between grid slots the values are interpolated, and a canonical frame touching a gap is a gap.
     */
    @Test
    fun upsamplingInterpolatesAndGapsBreakIt() {
        awaitingPortOf("contribution") {
            val pose = ContributionPose(sampleRate = 4f, slots = listOf(slot(0f), slot(1f), slot(2f)))
            val canonical = pose.canonicalSlots
            assertEquals(6, canonical.size)
            val firsts = canonical.map { assertNotNull(it); it!!.first() }
            for ((value, expected) in firsts.zip(listOf(0f, 0.4f, 0.8f, 1.2f, 1.6f, 2f))) {
                assertEquals(expected, value, 1e-6f)
            }

            val gapped = ContributionPose(sampleRate = 4f, slots = listOf(slot(0f), null, slot(2f))).canonicalSlots
            assertEquals(listOf(false, true, true, true, true, false), gapped.map { it == null })
        }
    }

    /** Each row is the slot's 51 values and a 0, or 51 zeros and the gap indicator's 1. */
    @Test
    fun inputRowsCarryTheGapIndicator() {
        val input = TrickModelInput(canonicalSlots = listOf(slot(0.5f), null))
        assertEquals(2, input.frameCount)
        assertEquals(slot(0.5f) + listOf(0f) + slot(0f) + listOf(1f), input.values)
    }

    /** A frame with no keypoint over the pose model's confidence floor is a gap, as contribution encodes it. */
    @Test
    fun aFrameWithNoConfidentKeypointIsAGap() {
        awaitingPortOf("contribution, pose") {
            fun frame(index: Int, confidence: Float) = PoseFrameResult(
                frameIndex = index, timestamp = index / 10.0,
                keypoints = PoseKeypoint.names.map {
                    PoseKeypoint(name = it, y = 0.25f, x = 0.75f, confidence = confidence)
                },
            )
            val input = TrickModelInput.frames(
                listOf(frame(0, confidence = 0.9f), frame(1, confidence = 0.1f), frame(2, confidence = 0.9f)),
                duration = null,
            )
            assertNotNull(input)
            input!!
            assertEquals(3, input.frameCount)
            assertEquals(listOf(0.75f, 0.25f, 0.9f), input.values.subList(0, 3))
            assertEquals(0f, input.values[51], 0f)
            assertEquals(1f, input.values[52 + 51], 0f)
            assertEquals(slot(0f), input.values.subList(52, 52 + 51))
        }
    }
}

/** A seeded generator, so a draw a test makes is the same on every run, and the same one the iOS tests make. */
class SplitMix64(seed: ULong) : Random() {
    private var state = seed

    fun next(): ULong {
        state += 0x9E37_79B9_7F4A_7C15uL
        var mixed = state
        mixed = (mixed xor (mixed shr 30)) * 0xBF58_476D_1CE4_E5B9uL
        mixed = (mixed xor (mixed shr 27)) * 0x94D0_49BB_1331_11EBuL
        return mixed xor (mixed shr 31)
    }

    override fun nextLong(): Long = next().toLong()

    override fun nextBits(bitCount: Int): Int = if (bitCount == 0) 0 else (next() shr (64 - bitCount)).toInt()
}
