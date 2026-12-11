package com.hoiekim.turnip.personalization

import com.hoiekim.turnip.foundation.uuidString

/**
 * Whether name ranking beats the central model on the user's own newest clips (`docs/PERSONALIZATION_DESIGN.md` §5).
 * Each clip is held out in turn and scored against the prototypes built without it.
 *
 * Both sides are what the naming screen would add beyond tier 1, which is the same with or without the layer. So a
 * held-out clip's listed keys, the ones named on its video's other clips, come out of both before each is cut at
 * three, and a repeat within a session scores for neither side.
 */
object NameRankingGate {
    /** How many of the newest clips are held out, and how few are too few to say anything. */
    const val heldOutClips = 50
    const val minimumClips = 10

    data class Outcome(
        val clips: Int,
        val personalHits: Int,
        val centralHits: Int,
    ) {
        /** A tie would add nothing, so it leaves ranking off. */
        val passes: Boolean get() = personalHits > centralHits
    }

    /** `null` with too few clips to measure. */
    fun outcome(examples: List<PersonalExample>): Outcome? {
        val newest = examples
            .sortedWith { lhs, rhs ->
                if (lhs.recordedAt != rhs.recordedAt) {
                    rhs.recordedAt.compareTo(lhs.recordedAt)
                } else {
                    lhs.id.uuidString.compareTo(rhs.id.uuidString)
                }
            }
            .take(heldOutClips)
        if (newest.size < minimumClips) return null
        val prototypes = NamePrototypes(examples)
        val count = PersonalNameRanking.suggestionCount
        var personalHits = 0
        var centralHits = 0
        for (clip in newest) {
            val names = clip.weights.keys
            val personal = prototypes.all(clip)
                .nearest(clip.vector, count, clip.listedKeys)
                .map { it.key }
            val central = clip.centralKeys.filter { it !in clip.listedKeys }.take(count)
            if (personal.any { it in names }) personalHits += 1
            if (central.any { it in names }) centralHits += 1
        }
        return Outcome(clips = newest.size, personalHits = personalHits, centralHits = centralHits)
    }
}
