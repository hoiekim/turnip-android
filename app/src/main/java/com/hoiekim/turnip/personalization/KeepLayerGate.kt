package com.hoiekim.turnip.personalization

import com.hoiekim.turnip.contribution.*
import com.hoiekim.turnip.foundation.TimeInterval
import com.hoiekim.turnip.profile.*
import com.hoiekim.turnip.trickdetection.*
import java.time.Instant
import kotlin.math.ceil

/**
 * One labeled band segment, as the keep layer learns from it (`docs/PERSONALIZATION_DESIGN.md` §4.3): kept when it
 * matches a saved clip, dismissed when it matches a trashed proposal.
 */
data class KeepExample(
    val score: Float,
    /** Unit length. */
    val vector: List<Float>,
    val isKept: Boolean,
    /**
     * When it happened: its source's recording date plus its offset into the source, what the gate's newest-first
     * holdout reads (§5).
     */
    val recordedAt: Instant,
    /** The pose it was found on and where, so examples recorded at the same moment keep one order. */
    val poseID: String,
    val startFrame: Int,
) {
    companion object {
        /**
         * Every labeled band segment of the library's stored poses. A segment matching a saved clip is kept even
         * where it matches a trashed proposal too: a "+" clip over a trashed tile says a trick is there. One matching
         * neither has no label and is left out. A pose no clip names isn't stored, and contributes nothing.
         */
        fun examples(
            bandSegments: Map<String, List<BandSegment>>,
            clips: List<LibraryClip>,
            dismissed: List<DismissedWindow>,
        ): List<KeepExample> {
            val clipsByPose = LinkedHashMap<String, MutableList<LibraryClip>>()
            for (clip in clips) {
                val poseID = clip.poseID ?: continue
                clipsByPose.getOrPut(poseID) { mutableListOf() }.add(clip)
            }
            val dismissedByPose = dismissed.groupBy { it.poseID }
            val examples = mutableListOf<KeepExample>()
            for ((poseID, segments) in bandSegments) {
                val poseClips = clipsByPose[poseID] ?: continue
                val sourceStart = poseClips.minOfOrNull { it.recordedAt.addingTimeInterval(-it.startTime) } ?: continue
                val saved = poseClips.map { clip ->
                    val (start, end) = ContributionPose.canonicalFrames(
                        TrickWindow(startTime = clip.startTime, endTime = clip.endTime),
                        Int.MAX_VALUE,
                    )
                    start to end
                }
                val trashed = (dismissedByPose[poseID] ?: emptyList()).map { it.startFrame to it.endFrame }
                for (segment in segments) {
                    val frames = segment.startFrame to segment.endFrame
                    val isKept = when {
                        saved.any { matches(it, frames) } -> true
                        trashed.any { matches(it, frames) } -> false
                        else -> continue
                    }
                    examples.add(
                        KeepExample(
                            score = segment.score,
                            vector = segment.vector,
                            isKept = isKept,
                            recordedAt = sourceStart.addingTimeInterval(
                                segment.startFrame.toDouble() / ContributionPose.canonicalRate.toDouble(),
                            ),
                            poseID = poseID,
                            startFrame = segment.startFrame,
                        ),
                    )
                }
            }
            return examples
        }

        /**
         * Whether two frame ranges, `(start, end)` with the end exclusive, are the same trick: their overlap covers at
         * least half of the shorter of the two. *(Judgment call, §4.3.)*
         */
        fun matches(lhs: Pair<Int, Int>, rhs: Pair<Int, Int>): Boolean {
            val (lhsStart, lhsEnd) = lhs
            val (rhsStart, rhsEnd) = rhs
            val shorter = minOf(lhsEnd - lhsStart, rhsEnd - rhsStart)
            val overlap = minOf(lhsEnd, rhsEnd) - maxOf(lhsStart, rhsStart)
            return shorter > 0 && 2 * overlap >= shorter
        }
    }
}

/**
 * Whether the keep layer beats the central model on the user's own newest band segments
 * (`docs/PERSONALIZATION_DESIGN.md` §5): it is fit without the newest fifth of them, and passes when its log loss on
 * those is lower than the central model's, `p = s`.
 */
object KeepLayerGate {
    /** Too few labeled band segments, or too few of either label, to say anything (§4.3). */
    const val minimumExamples = 20
    const val minimumPerLabel = 5

    /** The newest share held out, and the fewest. */
    const val heldOutShare = 0.2
    const val minimumHeldOut = 5

    data class Outcome(
        val examples: Int,
        val heldOut: Int,
        val personalLoss: Double,
        val centralLoss: Double,
    ) {
        /** A tie leaves the layer off: it would only add a refit. */
        val passes: Boolean get() = personalLoss < centralLoss
    }

    /** `null` with too few examples to measure. */
    fun outcome(
        examples: List<KeepExample>,
        width: Int,
        penalty: Double = PersonalKeepLayer.penalty,
    ): Outcome? {
        val kept = examples.count { it.isKept }
        if (examples.size < minimumExamples || kept < minimumPerLabel || examples.size - kept < minimumPerLabel) {
            return null
        }
        val newestFirst = examples.sortedWith { lhs, rhs ->
            when {
                lhs.recordedAt != rhs.recordedAt -> rhs.recordedAt.compareTo(lhs.recordedAt)
                lhs.poseID != rhs.poseID -> lhs.poseID.compareTo(rhs.poseID)
                else -> rhs.startFrame.compareTo(lhs.startFrame)
            }
        }
        val heldOutCount = maxOf(minimumHeldOut, ceil(examples.size.toDouble() * heldOutShare).toInt())
        val heldOut = newestFirst.take(heldOutCount)
        val fitted = KeepLayerFit.fit(newestFirst.drop(heldOutCount), width, penalty)
        return Outcome(
            examples = examples.size,
            heldOut = heldOut.size,
            personalLoss = KeepLayerFit.logLoss(fitted, heldOut),
            centralLoss = KeepLayerFit.logLoss(KeepLayerParameters.prior(width), heldOut),
        )
    }
}

/** `Date.addingTimeInterval`: [interval] seconds later, to the nanosecond. */
private fun Instant.addingTimeInterval(interval: TimeInterval): Instant = plusNanos(Math.round(interval * 1e9))
