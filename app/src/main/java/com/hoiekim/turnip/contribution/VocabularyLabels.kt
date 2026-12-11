package com.hoiekim.turnip.contribution

// Labels come only from the vocabulary (`BACKEND_DESIGN.md` §1.2.25): a name the vocabulary lacks is whatever the
// user typed, so it goes to the farm on its own, as a suggestion for the vocabulary, and never with a clip's pose
// (`docs/CONTRIBUTION_DESIGN.md` §4).

/** What [splitByVocabulary] returns (a tuple on iOS). */
data class VocabularySplit(val known: SourceContribution?, val unknown: List<String>)

/**
 * The contribution with only the names [vocabulary] knows, and the names it doesn't, each once in the order first
 * met. A clip left with no known name isn't contributed; `known` is null when no clip is left.
 */
fun SourceContribution.splitByVocabulary(vocabulary: TrickVocabulary): VocabularySplit {
    val seen = mutableSetOf<String>()
    val unknown = clips.flatMap { it.names }.map { it.name }.filter { name ->
        !vocabulary.knows(name) && seen.add(TrickVocabulary.farmNormalized(name))
    }
    return VocabularySplit(droppingNames(unknown), unknown)
}

/**
 * The contribution without [names], compared as the farm compares them (`farmNormalized`). A clip left with no name
 * isn't contributed; null when no clip is left.
 */
fun SourceContribution.droppingNames(names: List<String>): SourceContribution? {
    val dropped = names.map { TrickVocabulary.farmNormalized(it) }.toSet()
    val kept = clips.mapNotNull { clip ->
        val remaining = clip.names.filterNot { dropped.contains(TrickVocabulary.farmNormalized(it.name)) }
        if (remaining.isEmpty()) null else clip.copy(names = remaining)
    }
    if (kept.isEmpty()) return null
    return SourceContribution(videoID = videoID, pose = pose, clips = kept)
}

/** Every name on every clip, counted once per clip it is on. */
val SourceContribution.nameCount: Int
    get() = clips.sumOf { it.names.size }

/**
 * What `POST /api/labels/candidates` accepts (`BACKEND_DESIGN.md` §7.3): 1 to 20 names, each 1 to 64 characters
 * after trimming, counted as the farm counts them, in UTF-16 code units.
 */
object LabelCandidates {
    const val maximumCount = 20
    const val maximumLength = 64

    /**
     * [names] trimmed, without blanks, overlong ones or repeats (ignoring case and spacing), and at most
     * [maximumCount] of them.
     */
    fun batch(names: List<String>): List<String> {
        val seen = mutableSetOf<String>()
        val usable = names
            .map { TrickVocabulary.farmTrimmed(it) }
            .filter { name ->
                name.isNotEmpty() && name.length <= maximumLength && seen.add(TrickVocabulary.farmNormalized(name))
            }
        return usable.take(maximumCount)
    }
}

/**
 * What `POST /api/labels/synonyms` accepts (`BACKEND_DESIGN.md` §7.3): 1 to 20 pairs, each name 1 to 64 characters
 * after trimming, counted as the farm counts them, and the two names different as the farm compares them.
 */
object SynonymCandidates {
    const val maximumCount = 20

    /**
     * [pairs] with each name trimmed, without a pair the farm would refuse or one already here (ignoring case and
     * spacing), and at most [maximumCount] of them.
     */
    fun batch(pairs: List<TrickSynonym>): List<TrickSynonym> {
        val seen = mutableSetOf<List<String>>()
        val usable = pairs.mapNotNull { pair ->
            val name = TrickVocabulary.farmTrimmed(pair.name)
            val sameAs = TrickVocabulary.farmTrimmed(pair.sameAs)
            val key = listOf(TrickVocabulary.farmNormalized(name), TrickVocabulary.farmNormalized(sameAs))
            val usable = name.isNotEmpty() && sameAs.isNotEmpty() && key[0] != key[1] &&
                name.length <= LabelCandidates.maximumLength &&
                sameAs.length <= LabelCandidates.maximumLength &&
                seen.add(key)
            if (usable) TrickSynonym(name = name, sameAs = sameAs) else null
        }
        return usable.take(maximumCount)
    }
}
