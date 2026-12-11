package com.hoiekim.turnip.personalization

import com.hoiekim.turnip.contribution.*
import com.hoiekim.turnip.foundation.uuidString
import com.hoiekim.turnip.profile.*
import java.time.Instant
import java.util.UUID

/**
 * One named clip with an embedding, as the personal layer learns from it (`docs/PERSONALIZATION_DESIGN.md` §3,
 * §4.2).
 */
data class PersonalExample(
    val id: UUID,
    val vector: List<Float>,
    /**
     * The keys its names resolve to, each with its name's weight: a combo counts toward each of its names, and a key
     * two names share takes the greater weight, so a clip counts once.
     */
    val weights: Map<String, Float>,
    /** How the clip spells each key, for showing a name the vocabulary doesn't map. */
    val spellings: Map<String, String>,
    /** The central model's names for the clip as keys, surest first. */
    val centralKeys: List<String>,
    /** The keys named on the video's other clips: what tier 1 already lists when this one is named. */
    val listedKeys: Set<String>,
    val recordedAt: Instant,
) {
    companion object {
        /**
         * A kept pre-fill is the weakest evidence there is, since keeping one costs nothing
         * (`TRAINING_DESIGN.md` §6.4).
         */
        fun weight(origin: LabelOrigin): Float = if (origin == LabelOrigin.model) 0.5f else 1f

        /** The clips the layer can learn from: named, and embedded under the active model. */
        fun examples(
            clips: List<LibraryClip>,
            embeddings: Map<String, ClipEmbedding>,
            vocabulary: TrickVocabulary,
        ): List<PersonalExample> {
            val keysByClip = HashMap<UUID, Set<String>>()
            for (clip in clips) {
                keysByClip[clip.id] = TrickNaming.tricks(clip.names, vocabulary).map { it.key }.toSet()
            }
            val clipsBySource = clips.groupBy { it.sourceAssetID }
            return clips.mapNotNull { clip ->
                val embedding = embeddings[clip.id.uuidString] ?: return@mapNotNull null
                if (clip.names.isEmpty()) return@mapNotNull null
                val others = (clipsBySource[clip.sourceAssetID] ?: emptyList()).filter { it.id != clip.id }
                val seen = HashSet<String>()
                PersonalExample(
                    id = clip.id,
                    vector = embedding.vector,
                    weights = weights(clip.names, vocabulary),
                    spellings = spellings(clip.names, vocabulary),
                    centralKeys = embedding.centralNames
                        .flatMap { name -> TrickNaming.tricks(name, vocabulary).map { it.key } }
                        .filter { seen.add(it) },
                    listedKeys = others.flatMapTo(HashSet()) { keysByClip[it.id] ?: emptySet() },
                    recordedAt = clip.recordedAt,
                )
            }
        }

        private fun weights(names: List<ClipName>, vocabulary: TrickVocabulary): Map<String, Float> {
            val weights = LinkedHashMap<String, Float>()
            for (name in names) {
                for (trick in TrickNaming.tricks(name.name, vocabulary)) {
                    weights[trick.key] = maxOf(weights[trick.key] ?: 0f, weight(name.origin))
                }
            }
            return weights
        }

        /**
         * The vocabulary's spelling of a name it maps. The user's own for one it doesn't, unless the name was a combo
         * written out, whose parts only exist as their normalized text.
         */
        private fun spellings(names: List<ClipName>, vocabulary: TrickVocabulary): Map<String, String> {
            val spellings = LinkedHashMap<String, String>()
            for (name in names) {
                val tricks = TrickNaming.tricks(name.name, vocabulary)
                for (trick in tricks) {
                    val isMapped = vocabulary.canonicalName(trick.key) != null
                    spellings[trick.key] = if (isMapped || tricks.size > 1) trick.name else name.name
                }
            }
            return spellings
        }
    }
}

/**
 * A name's place among the user's clips: the origin-weighted mean of their embeddings
 * (`docs/PERSONALIZATION_DESIGN.md` §4.2).
 */
data class NamePrototype(
    val key: String,
    /** The canonical name, or the user's most recent spelling of one that maps to none. */
    val name: String,
    /** Unit length. */
    val vector: List<Float>,
)

/**
 * Every key's running sums. Sums rather than means, so leaving a clip out is a subtraction
 * (`docs/PERSONALIZATION_DESIGN.md` §5).
 */
class NamePrototypes(examples: List<PersonalExample>) {
    private class Sum(
        val vector: FloatArray,
        var clips: Int,
        var name: String,
        var namedAt: Instant,
    )

    private val sums = LinkedHashMap<String, Sum>()

    init {
        for (example in examples) {
            for ((key, weight) in example.weights) {
                val sum = sums.getOrPut(key) {
                    Sum(vector = FloatArray(example.vector.size), clips = 0, name = key, namedAt = Instant.MIN)
                }
                for ((column, value) in example.vector.withIndex()) {
                    sum.vector[column] += weight * value
                }
                sum.clips += 1
                if (example.recordedAt >= sum.namedAt) {
                    sum.namedAt = example.recordedAt
                    sum.name = example.spellings[key] ?: key
                }
            }
        }
    }

    /**
     * The prototypes, as they would be had [example] never been named: a key it brings under [minimumClips] has
     * none.
     */
    fun all(example: PersonalExample? = null): List<NamePrototype> = sums.mapNotNull { (key, sum) ->
        val vector = sum.vector.copyOf()
        var clips = sum.clips
        val weight = example?.weights?.get(key)
        if (example != null && weight != null) {
            for ((column, value) in example.vector.withIndex()) {
                vector[column] -= weight * value
            }
            clips -= 1
        }
        if (clips < minimumClips) return@mapNotNull null
        val unit = vector.asList().unitLength ?: return@mapNotNull null
        NamePrototype(key = key, name = sum.name, vector = unit)
    }

    companion object {
        /** Fewer clips than this say too little about a name for it to have a prototype. */
        const val minimumClips = 3
    }
}

/** The [count] prototypes closest to [vector], closest first, leaving out [keys]. */
fun List<NamePrototype>.nearest(vector: List<Float>, count: Int, keys: Set<String>): List<NamePrototype> {
    val candidates = filter { it.key !in keys }.map { it to it.vector.dot(vector) }
    val ranked = candidates.sortedWith { lhs, rhs ->
        val lhsSimilarity: Float = lhs.second
        val rhsSimilarity: Float = rhs.second
        when {
            lhsSimilarity != rhsSimilarity -> if (lhsSimilarity > rhsSimilarity) -1 else 1
            else -> lhs.first.key.compareTo(rhs.first.key)
        }
    }
    return ranked.take(count).map { it.first }
}

/**
 * What the personal layer adds to a clip's suggestions: the names used on its video, in the order they should show,
 * the names to show after them, and the model's below-bar names after those (`docs/PERSONALIZATION_DESIGN.md` §4.2's
 * tiers 1–3), then the user's recent names.
 */
data class PersonalSuggestions(
    val used: List<String>,
    val nearest: List<String> = emptyList(),
    /**
     * Tier 3: the model's below-bar names for the clip, surest first. `[]` on a blind clip or one the model proposed
     * nothing below the bar for; clips saved before this was recorded carry none.
     */
    val belowBar: List<String> = emptyList(),
    /**
     * The names the user gave saved clips, the most recent first (`ClipLibrary.recentNames`). The user's own history
     * rather than anything the model says, so a blind clip keeps them, as it keeps tier 1.
     */
    val recent: List<String> = emptyList(),
) {
    /** These suggestions with the user's recent names after them. */
    fun withRecent(names: List<String>): PersonalSuggestions = copy(recent = names)
}

/**
 * Name ranking as it stands: the user's prototypes under one model, built only once the gate has passed (§5).
 */
data class PersonalNameRanking(
    val modelVersion: String,
    val prototypes: List<NamePrototype>,
    val vocabulary: TrickVocabulary,
) {
    /**
     * [used] ordered by how close each name's prototype is to [vector], those without one after them as they came,
     * and the nearest prototypes not already listed or given.
     */
    fun suggestions(vector: List<Float>, used: List<String>, given: List<ClipName>): PersonalSuggestions {
        val similarity = prototypes.associate { it.key to it.vector.dot(vector) }

        fun closeness(name: String): Float? = keys(name).mapNotNull { similarity[it] }.maxOrNull()

        val ordered = used.withIndex()
            .sortedWith { lhs, rhs ->
                val lhsCloseness = closeness(lhs.value)
                val rhsCloseness = closeness(rhs.value)
                when {
                    lhsCloseness != null && rhsCloseness != null && !lhsCloseness.sameAs(rhsCloseness) ->
                        if (lhsCloseness > rhsCloseness) -1 else 1
                    lhsCloseness != null && rhsCloseness == null -> -1
                    lhsCloseness == null && rhsCloseness != null -> 1
                    else -> lhs.index.compareTo(rhs.index)
                }
            }
            .map { it.value }
        val listed = (used + given.map { it.name }).flatMap { keys(it) }.toSet()
        val nearest = prototypes.nearest(vector, suggestionCount, listed)
        return PersonalSuggestions(used = ordered, nearest = nearest.map { it.name })
    }

    private fun keys(name: String): List<String> = TrickNaming.tricks(name, vocabulary).map { it.key }

    companion object {
        /** How many names tier 2 shows, and so what the gate measures it at. */
        const val suggestionCount = 3
    }
}

/** Float `==` as Swift compares two similarities: by value, so `-0.0` and `0.0` are the same. */
private fun Float.sameAs(other: Float): Boolean = this == other
