package com.hoiekim.turnip.trickmodel

import com.hoiekim.turnip.contribution.*
import com.hoiekim.turnip.foundation.*
import com.hoiekim.turnip.personalization.*
import com.hoiekim.turnip.pose.*
import com.hoiekim.turnip.trickdetection.*
import kotlinx.serialization.Serializable
import kotlin.random.Random

/**
 * How the trick model proposed a clip (`MODEL_CONTRACT.md` §3.3 steps 5–6): the model, the names it pre-filled, or on
 * a blind clip would have, the names that scored below the pre-fill bar, and whether the clip is in the blind sample.
 * The clip keeps it whatever the user does with the names or the window, and sends it with the clip if it is
 * contributed, so training can tell which names were kept from the model.
 */
@Serializable
data class ModelProposal(
    val modelVersion: String,
    val suggestedNames: List<String>,
    /**
     * The model's names for the clip that scored below the pre-fill bar, surest first
     * (`docs/PERSONALIZATION_DESIGN.md` §4.2 tier 3): never pre-filled, shown as suggestions instead. `[]` for clips
     * saved before this was recorded, which carry no `belowBarNames` key and decode to it rather than failing the
     * whole library load.
     */
    val belowBarNames: List<String> = emptyList(),
    val suggestionsWithheld: Boolean,
) {
    /** The names a clip starts with on Name Clips, as chips the user can keep or remove: none on a blind clip. */
    val prefilledNames: List<ClipName>
        get() = if (suggestionsWithheld) emptyList() else suggestedNames.map { ClipName(name = it, origin = LabelOrigin.model) }
}

/**
 * The trick model's per-window embeddings over one person's pose (`MODEL_CONTRACT.md` §3.2.2), kept in memory with the
 * analysis for on-device personalization (`docs/PERSONALIZATION_DESIGN.md` §4.1), which reads them at save. Comparable
 * only with embeddings of the same [modelVersion].
 */
@Serializable
data class WindowEmbeddings(
    /** Whose pose they were computed over: a `PoseTrack.id` when the run followed everyone, `null` for one person. */
    val personID: Int?,
    val modelVersion: String,
    /** The grid the rows sit on, and the classes [probabilities]' columns are. */
    val descriptor: TrickModelDescriptor,
    /** Row `i` covers canonical frames `[i × windowStride, i × windowStride + windowFrames)`. */
    val rows: List<List<Float>>,
    /**
     * `window_probs` on the same grid: what the central model makes of each window, which the personal layer's gate
     * measures itself against (`docs/PERSONALIZATION_DESIGN.md` §5).
     */
    val probabilities: List<List<Float>>,
)

/** The client's postprocessing of the model's segments (`MODEL_CONTRACT.md` §3.3, normative). */
data class TrickProposalRules(
    /** Step 1: a segment scoring below this is dropped. */
    val scoreThreshold: Float = 0.5f,
    /**
     * Step 2: of two segments overlapping by more than this (temporal IoU), the lower-scoring one is dropped, whatever
     * their names.
     */
    val suppressionOverlap: Float = 0.5f,
    /** Step 3: segments with the same names fewer than this many canonical frames apart are one. */
    val mergeGapFrames: Int = 5,
    /** Step 4: a name scoring at least this is pre-filled. */
    val prefillThreshold: Float = 0.5f,
    /** Step 5: the share of model-proposed clips drawn into the blind sample. */
    val blindSampleRate: Double = 0.1,
) {
    /**
     * Steps 1–3, in video order. A merged segment spans both parts and takes the higher score of the two, and of each
     * name's two scores: the merge bridges flicker inside one trick, so the trick is as sure as its surest part.
     *
     * [keep] is the personal keep layer's decision for a segment in [personalBand], `null` where it can't decide one;
     * without it, and for every segment outside the band, step 1 is the threshold.
     */
    fun segments(decoded: List<TrickSegment>, keep: ((TrickSegment) -> Boolean?)? = null): List<TrickSegment> =
        merged(suppressed(decoded.filter { passesStepOne(it, keep) }))

    /** Step 1 for one segment. */
    fun passesStepOne(segment: TrickSegment, keep: ((TrickSegment) -> Boolean?)?): Boolean {
        val decided = if (segment.score in personalBand) keep?.invoke(segment) else null
        return decided ?: (segment.score >= scoreThreshold)
    }

    /**
     * Steps 4–6 for one surviving segment, made once, when its clip is created: the names that clear the pre-fill
     * bar, the names below it kept in score order for tier 3, and the blind draw.
     */
    fun proposal(segment: TrickSegment, modelVersion: String, generator: Random): ModelProposal {
        val scored = segment.trickNames.zip(segment.nameScores)
        val confident = scored.filter { it.second >= prefillThreshold }.map { it.first }
        val belowBar = scored.filter { it.second < prefillThreshold }
            .sortedWith { a, b -> if (a.second > b.second) -1 else if (b.second > a.second) 1 else 0 }
            .map { it.first }
        return ModelProposal(
            modelVersion = modelVersion, suggestedNames = confident, belowBarNames = belowBar,
            suggestionsWithheld = generator.nextUnitDouble() < blindSampleRate,
        )
    }

    private fun suppressed(segments: List<TrickSegment>): List<TrickSegment> {
        val kept = mutableListOf<TrickSegment>()
        // Surest first, and of equally sure ones the earlier.
        fun ranksBefore(a: TrickSegment, b: TrickSegment) =
            b.score < a.score || (b.score == a.score && a.startFrame < b.startFrame)
        val ranked = segments.sortedWith { a, b -> if (ranksBefore(a, b)) -1 else if (ranksBefore(b, a)) 1 else 0 }
        for (segment in ranked) {
            if (kept.all { overlap(it, segment) <= suppressionOverlap }) kept += segment
        }
        return kept
    }

    private fun merged(segments: List<TrickSegment>): List<TrickSegment> {
        val result = mutableListOf<TrickSegment>()
        for (segment in segments.sortedWith(compareBy({ it.startFrame }, { it.endFrame }))) {
            val index = result.indexOfLast { it.trickNames == segment.trickNames }
            if (index < 0 || segment.startFrame - result[index].endFrame >= mergeGapFrames) {
                result += segment
                continue
            }
            val union = result[index]
            result[index] = union.copy(
                endFrame = maxOf(union.endFrame, segment.endFrame),
                score = maxOf(union.score, segment.score),
                nameScores = union.nameScores.zip(segment.nameScores) { a, b -> maxOf(a, b) },
            )
        }
        return result
    }

    companion object {
        /**
         * Step 1's band: a personal keep layer that has passed its gate decides the segments scoring inside it, and
         * only those (`MODEL_CONTRACT.md` §3.5).
         */
        val personalBand: OpenEndRange<Float> = 0.3f..<0.7f

        /** Temporal intersection over union of two segments' frame ranges. */
        fun overlap(lhs: TrickSegment, rhs: TrickSegment): Float {
            val intersection = maxOf(0, minOf(lhs.endFrame, rhs.endFrame) - maxOf(lhs.startFrame, rhs.startFrame))
            val union = (lhs.endFrame - lhs.startFrame) + (rhs.endFrame - rhs.startFrame) - intersection
            return if (union > 0) intersection.toFloat() / union.toFloat() else 0f
        }
    }
}

/**
 * Swift's `Double.random(in: 0..<1, using:)`: the low 53 bits of one 64-bit draw, scaled by 2⁻⁵³, so a seeded
 * generator draws on Android what it draws on iOS.
 */
internal fun Random.nextUnitDouble(): Double = (nextLong() and ((1L shl 53) - 1)).toDouble() * UNIT_DOUBLE_SCALE

private val UNIT_DOUBLE_SCALE = Math.scalb(1.0, -53)

/**
 * One clip the trick model proposes: its window, the canonical frames it was proposed over (end exclusive), and how
 * it was proposed.
 */
data class ProposedClip(
    val window: TrickWindow,
    val frames: IntRange,
    val proposal: ModelProposal,
    /** The segment's score ([TrickSegment.score]): how sure the model is that a trick is there. */
    val confidence: Float,
)

/** What the trick model proposes over one person's pose: its clips, in video order, and the run's embeddings. */
data class TrickModelProposals(val clips: List<ProposedClip>, val embeddings: WindowEmbeddings?)

/**
 * The trick model an analysis proposes with, and the personal keep layer that decides its band
 * (`docs/PERSONALIZATION_DESIGN.md` §4.3), `null` when the layer is off. One value, so no caller can hand detection the
 * model and leave the layer behind.
 */
data class TrickProposer(val model: TrickModel, val keepLayer: PersonalKeepLayer?) {
    /**
     * Runs the model once over [frames], one person's scored frames, and turns what it finds into proposals: §3.3's
     * rules, then each surviving segment's names and blind draw. Frames too few to lay on a grid, or shorter than one
     * window, propose nothing.
     *
     * A keep layer fit under this model decides step 1's band, from each segment's embedding. Everything after step 1
     * is the same either way: the blind draw is made on every proposal however it passed, and its names are the
     * central ones.
     */
    fun proposals(
        frames: List<PoseFrameResult>,
        duration: TimeInterval?,
        personID: Int?,
        rules: TrickProposalRules,
        generator: Random,
    ): TrickModelProposals {
        val input = TrickModelInput.frames(frames, duration) ?: return TrickModelProposals(emptyList(), null)
        val output = model.run(input) ?: return TrickModelProposals(emptyList(), null)
        val embeddings = model.windowEmbeddings(output, personID)
        val keep = embeddings?.keepDecision(keepLayer)
        if (keep != null) {
            val band = output.segments.filter { it.score in TrickProposalRules.personalBand }
            val kept = band.count { rules.passesStepOne(it, keep) }
            logger.notice("Keep layer decided ${band.size} band segments, kept $kept")
        }
        val clips = rules.segments(output.segments, keep).map {
            ProposedClip(
                window = it.window, frames = it.startFrame..<it.endFrame,
                proposal = rules.proposal(it, model.version, generator),
                confidence = it.score,
            )
        }
        return TrickModelProposals(clips, embeddings)
    }

    private companion object {
        val logger = TurnipLog("Personalization")
    }
}

/** A run's embeddings as the personal layer reads them; `null` for a model without them. */
fun TrickModel.windowEmbeddings(output: TrickModelOutput, personID: Int?): WindowEmbeddings? =
    output.embeddings?.let {
        WindowEmbeddings(
            personID = personID, modelVersion = version, descriptor = descriptor, rows = it,
            probabilities = output.windowProbabilities,
        )
    }
