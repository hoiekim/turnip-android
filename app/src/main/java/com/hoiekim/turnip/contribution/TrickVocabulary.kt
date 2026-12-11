package com.hoiekim.turnip.contribution

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.hoiekim.turnip.foundation.AppDirectories
import com.hoiekim.turnip.foundation.TimeInterval
import com.hoiekim.turnip.foundation.TurnipJson
import com.hoiekim.turnip.profile.Trick
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import java.io.File
import java.time.Instant

/**
 * Two names the user marked as one trick (`docs/PROFILE_DESIGN.md` §4.5): [name]'s trick goes under [sameAs]'s, whose
 * name it keeps. The same shape as a pair in the farm's `POST /api/labels/synonyms`.
 */
@Serializable
data class TrickSynonym(
    val name: String,
    @SerialName("same_as") val sameAs: String,
)

/**
 * The trick names the naming step suggests (`docs/PROFILE_DESIGN.md` §4.2): one entry per canonical name with every
 * raw spelling the farm maps to it, at a [taxonomyVersion]. The same shape as the farm's `GET /api/taxonomy/current`
 * and the model manifest's `vocabulary`, so either decodes straight into it. Suggestions only: a typed name outside
 * it is as valid as any.
 */
@Serializable
data class TrickVocabulary(
    @SerialName("taxonomy_version") val taxonomyVersion: Int,
    @SerialName("vocabulary") val entries: List<Entry>,
    /**
     * Spellings, [normalized], that only the user's own synonyms put here ([merging]): they group on this device, but
     * the farm doesn't know them, so [knows] and a pick's origin leave them out. Never encoded: a fetched vocabulary
     * is the farm's alone.
     */
    @Transient val personalSpellings: Set<String> = emptySet(),
) {
    @Serializable
    data class Entry(val canonical: String, val aliases: List<String>)

    /**
     * Whether [name] may go to the farm as a label (`BACKEND_DESIGN.md` §1.2.25): its [farmNormalized] form equals
     * that of a canonical name or of any spelling of one. The farm applies the same rule across every taxonomy
     * version, so this is the one place the app decides it.
     */
    fun knows(name: String): Boolean {
        val key = farmNormalized(name)
        if (key.isEmpty()) return false
        return entries.any { entry ->
            (listOf(entry.canonical) + entry.aliases).any { spelling ->
                farmNormalized(spelling) == key && !isPersonal(spelling)
            }
        }
    }

    /** Whether [name] is here only because of the user's own synonyms. */
    fun isPersonal(name: String): Boolean = personalSpellings.contains(normalized(name))

    /**
     * This vocabulary with the user's synonyms applied in order (`docs/PROFILE_DESIGN.md` §4.5): each moves every
     * spelling of `name`'s trick into `sameAs`'s, the way the farm's merge does, so grouping, counts and suggestions
     * treat them as one trick. A name the vocabulary lacks joins as a spelling of its own, and a `sameAs` it lacks
     * becomes a canonical name; both are [personalSpellings]. A synonym whose names are already one trick, such as
     * one the farm has since merged too, changes nothing.
     */
    fun merging(synonyms: List<TrickSynonym>): TrickVocabulary {
        if (synonyms.isEmpty()) return this
        val entries = entries.toMutableList()
        val personal = personalSpellings.toMutableSet()
        fun index(name: String): Int? {
            val key = normalized(name)
            val found = entries.indexOfFirst { entry ->
                (listOf(entry.canonical) + entry.aliases).any { normalized(it) == key }
            }
            return if (found < 0) null else found
        }
        for (synonym in synonyms) {
            val nameKey = normalized(synonym.name)
            val sameAsKey = normalized(synonym.sameAs)
            if (nameKey.isEmpty() || sameAsKey.isEmpty() || nameKey == sameAsKey) continue
            val kept: Int
            val found = index(synonym.sameAs)
            if (found != null) {
                kept = found
            } else {
                entries.add(Entry(canonical = synonym.sameAs, aliases = listOf(synonym.sameAs)))
                personal.add(normalized(synonym.sameAs))
                kept = entries.size - 1
            }
            val joining: List<String>
            val moved = index(synonym.name)
            if (moved != null) {
                if (moved == kept) continue
                joining = listOf(entries[moved].canonical) + entries[moved].aliases
                entries[kept] = Entry(canonical = entries[kept].canonical, aliases = entries[kept].aliases + joining)
                entries.removeAt(moved)
            } else {
                joining = listOf(synonym.name)
                entries[kept] = Entry(canonical = entries[kept].canonical, aliases = entries[kept].aliases + joining)
                personal.add(normalized(synonym.name))
            }
        }
        return TrickVocabulary(
            taxonomyVersion = taxonomyVersion,
            entries = entries.toList(),
            personalSpellings = personal,
        )
    }

    /** The canonical name [name] is spelled as, ignoring case and spacing; null outside the vocabulary. */
    fun canonicalName(name: String): String? {
        val key = normalized(name)
        return entries.firstOrNull { entry ->
            normalized(entry.canonical) == key || entry.aliases.any { normalized(it) == key }
        }?.canonical
    }

    /**
     * Canonical names whose name or a spelling of it contains [query], the ones that start with it first. Every
     * canonical name, in vocabulary order, for an empty query.
     */
    fun names(query: String): List<String> {
        val key = normalized(query)
        if (key.isEmpty()) return entries.map { it.canonical }
        fun spellings(entry: Entry): List<String> = (listOf(entry.canonical) + entry.aliases).map { normalized(it) }
        val prefixed = entries.filter { entry -> spellings(entry).any { it.startsWith(key) } }
        val containing = entries.filter { entry ->
            !prefixed.contains(entry) && spellings(entry).any { it.contains(key) }
        }
        return (prefixed + containing).map { it.canonical }
    }

    /**
     * The canonical name to offer in place of [typed] (`docs/PROFILE_DESIGN.md` §4.2 "Did you mean"): a known
     * spelling of it, or within a small edit distance of one — one edit for names up to seven letters, two above.
     * Null when [typed] already is a canonical name or is near none. Only a canonical name the farm knows is offered:
     * the replacement is a pick from the vocabulary, and one of the user's own synonyms isn't in the farm's.
     */
    fun suggestedCorrection(typed: String): String? {
        val key = normalized(typed)
        if (key.isEmpty() || entries.any { normalized(it.canonical) == key }) return null
        val offered = entries.filter { !isPersonal(it.canonical) }
        val entry = offered.firstOrNull { candidate -> candidate.aliases.any { normalized(it) == key } }
        if (entry != null) return entry.canonical
        val allowed = if (characters(key).size > 7) 2 else 1
        var bestCanonical: String? = null
        var bestDistance = Int.MAX_VALUE
        for (candidate in offered) {
            for (spelling in listOf(candidate.canonical) + candidate.aliases) {
                val distance = editDistance(key, normalized(spelling))
                if (distance <= allowed && distance < bestDistance) {
                    bestCanonical = candidate.canonical
                    bestDistance = distance
                }
            }
        }
        return bestCanonical
    }

    companion object {
        /**
         * Bundled with the app, so naming has suggestions before the first fetch and offline: the farm's version-1
         * seed.
         */
        val seed = TrickVocabulary(
            taxonomyVersion = 1,
            entries = listOf(
                Entry(canonical = "cartfull", aliases = listOf("cartfull")),
                Entry(canonical = "cork", aliases = listOf("cork", "corkscrew")),
                Entry(canonical = "gainer", aliases = listOf("gainer")),
                Entry(canonical = "hook", aliases = listOf("hook")),
                Entry(canonical = "scoot", aliases = listOf("scoot")),
            ),
        )

        /**
         * What the farm counts as whitespace in a name (`BACKEND_DESIGN.md` §1.2.25, `normalizeName`): ASCII space,
         * tab, line feed, vertical tab, form feed and carriage return, and nothing else. A no-break space or any
         * other Unicode space is an ordinary character to it.
         */
        val farmWhitespace: Set<Char> = setOf(' ', '\t', '\n', '\u000B', '\u000C', '\r')

        /**
         * A name as the farm compares it: trimmed of [farmWhitespace], runs of it collapsed to one space, lowercased.
         * Split by code unit, so a CR LF pair counts too (every farm whitespace character is a single UTF-16 unit).
         */
        fun farmNormalized(name: String): String = name
            .split(*farmWhitespace.toCharArray())
            .filter { it.isNotEmpty() }
            .joinToString(" ")
            .lowercase()

        /** [farmNormalized]'s trimming alone: what the farm measures a candidate name by. */
        fun farmTrimmed(name: String): String = name.trim { it in farmWhitespace }

        /**
         * Lowercased, trimmed, with runs of whitespace collapsed to one space: how names group on this device, the
         * same as turnip-ml's canonicalization, which splits on any Unicode whitespace. What the farm accepts is
         * [farmNormalized].
         */
        fun normalized(name: String): String {
            val words = mutableListOf<String>()
            val word = StringBuilder()
            for (character in characters(name.lowercase())) {
                if (isWhitespace(character)) {
                    if (word.isNotEmpty()) words.add(word.toString())
                    word.clear()
                } else {
                    word.append(character)
                }
            }
            if (word.isNotEmpty()) words.add(word.toString())
            return words.joinToString(" ")
        }

        /** Levenshtein distance over characters (Swift's `Character`, a grapheme cluster). */
        fun editDistance(lhs: String, rhs: String): Int {
            val left = characters(lhs)
            val right = characters(rhs)
            if (left.isEmpty()) return right.size
            if (right.isEmpty()) return left.size
            var previous = IntArray(right.size + 1) { it }
            for ((row, leftCharacter) in left.withIndex()) {
                val current = IntArray(right.size + 1)
                current[0] = row + 1
                for ((column, rightCharacter) in right.withIndex()) {
                    val substitution = previous[column] + (if (leftCharacter == rightCharacter) 0 else 1)
                    current[column + 1] = minOf(substitution, previous[column + 1] + 1, current[column] + 1)
                }
                previous = current
            }
            return previous[right.size]
        }

        /**
         * [text] split into what Swift counts as characters, near enough for names: a code point together with the
         * combining marks, joiners and variation selectors after it, and CR LF as one.
         */
        internal fun characters(text: String): List<String> {
            val characters = mutableListOf<String>()
            var index = 0
            while (index < text.length) {
                val start = index
                val first = text.codePointAt(index)
                index += Character.charCount(first)
                if (first == '\r'.code && index < text.length && text[index] == '\n') index += 1
                while (index < text.length) {
                    val next = text.codePointAt(index)
                    if (!extendsCharacter(next)) break
                    index += Character.charCount(next)
                    // A joiner pulls in the code point after it too, as in emoji sequences.
                    if (next == ZERO_WIDTH_JOINER && index < text.length) {
                        index += Character.charCount(text.codePointAt(index))
                    }
                }
                characters.add(text.substring(start, index))
            }
            return characters
        }

        private const val ZERO_WIDTH_JOINER = 0x200D

        private fun extendsCharacter(codePoint: Int): Boolean = when (Character.getType(codePoint).toByte()) {
            Character.NON_SPACING_MARK, Character.ENCLOSING_MARK, Character.COMBINING_SPACING_MARK -> true
            else -> codePoint == ZERO_WIDTH_JOINER || codePoint in 0xFE00..0xFE0F || codePoint in 0xE0100..0xE01EF ||
                codePoint in 0x1F3FB..0x1F3FF
        }

        /**
         * Swift's `Character.isWhitespace`: the character's first code point has the Unicode White_Space property,
         * which Kotlin's `isWhitespace` doesn't match exactly (it leaves out U+0085 and the no-break spaces).
         */
        private fun isWhitespace(character: String): Boolean = when (character.codePointAt(0)) {
            in 0x0009..0x000D, 0x0020, 0x0085, 0x00A0, 0x1680, in 0x2000..0x200A, 0x2028, 0x2029, 0x202F, 0x205F,
            0x3000,
            -> true
            else -> false
        }
    }
}

/**
 * The newest vocabulary the app holds (`docs/PROFILE_DESIGN.md` §4.2): the bundled seed, or the farm's current one
 * once fetched, whichever has the greater `taxonomyVersion`. The fetched one is kept in app support storage so it
 * survives a relaunch offline.
 *
 * Over it, the user's own synonyms (§4.5): two tricks marked as one group as one on this device at once, and are sent
 * to the farm as a suggestion while the user contributes. The farm applies a suggestion only when its maintainer
 * merges the two, and then every app gets it with the vocabulary.
 *
 * Main-thread state, as on iOS (`@MainActor`): call it from the main thread.
 */
class VocabularyStore(
    private val client: FarmClient?,
    private val cacheURL: File?,
    private val synonymsURL: File? = null,
) {
    /** The farm's vocabulary with the user's synonyms applied: what naming, grouping and the Profile read. */
    var current: TrickVocabulary by mutableStateOf(TrickVocabulary.seed)
        private set

    /** The user's synonyms, oldest first. */
    var synonyms: List<TrickSynonym> by mutableStateOf(emptyList())
        private set

    /**
     * The farm's vocabulary alone: what a contribution's names are checked against, and what a fetch is compared
     * with.
     */
    var farm: TrickVocabulary
        get() = farmValue
        private set(value) {
            farmValue = value
            current = value.merging(synonyms)
        }
    private var farmValue: TrickVocabulary

    /** Synonyms made while contributing that the farm hasn't been sent yet. */
    private var unsent: List<TrickSynonym>
    private var lastRefresh: Instant? = null
    private var isSending = false

    /** What the synonyms file holds. */
    @Serializable
    private data class SynonymsFile(val synonyms: List<TrickSynonym>, val unsent: List<TrickSynonym>)

    init {
        val cached = cacheURL
            ?.let { runCatching { it.readBytes() }.getOrNull() }
            ?.let { runCatching { TurnipJson.decodeFromString<TrickVocabulary>(it.decodeToString()) }.getOrNull() }
        val farm = listOfNotNull(TrickVocabulary.seed, cached).maxBy { it.taxonomyVersion }
        val file = synonymsURL
            ?.let { runCatching { it.readBytes() }.getOrNull() }
            ?.let { runCatching { TurnipJson.decodeFromString<SynonymsFile>(it.decodeToString()) }.getOrNull() }
        farmValue = farm
        synonyms = file?.synonyms ?: emptyList()
        unsent = file?.unsent ?: emptyList()
        current = farm.merging(file?.synonyms ?: emptyList())
    }

    /**
     * Fetches the farm's vocabulary when the last fetch is more than [refreshInterval] old, and adopts it only when
     * it is newer. A failed fetch keeps what is held; naming never waits on it.
     */
    suspend fun refreshIfStale(now: Instant = Instant.now()) {
        val client = client ?: return
        val lastRefresh = lastRefresh
        if (lastRefresh != null && now.timeIntervalSince(lastRefresh) < refreshInterval) return
        this.lastRefresh = now
        val fetched = try {
            client.currentTaxonomy()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        if (fetched == null || fetched.taxonomyVersion <= farm.taxonomyVersion) return
        farm = fetched
        val cacheURL = cacheURL ?: return
        runCatching { cacheURL.writeBytesAtomically(TurnipJson.encodeToString(fetched).encodeToByteArray()) }
    }

    // The user's synonyms

    /**
     * Marks `name`'s trick as `sameAs`'s, keeping `sameAs`'s name. [suggest] queues the pair for the farm: true while
     * the user contributes. Two names already one trick change nothing.
     */
    fun addSynonym(synonym: TrickSynonym, suggest: Boolean) {
        if (current.merging(listOf(synonym)) == current) return
        synonyms = synonyms + synonym
        if (suggest) unsent = unsent + synonym
        current = farm.merging(synonyms)
        persistSynonyms()
    }

    /**
     * Undoes one of the user's synonyms: its names group as the farm's vocabulary and the user's other synonyms have
     * them. A suggestion already sent stays with the farm, where it expires.
     */
    fun removeSynonym(synonym: TrickSynonym) {
        synonyms = synonyms.filter { it != synonym }
        unsent = unsent.filter { it != synonym }
        current = farm.merging(synonyms)
        persistSynonyms()
    }

    /** The user's synonyms that put a name in [trick]'s group, each one's `name` being a name it merged in. */
    fun synonyms(trick: Trick): List<TrickSynonym> = synonyms.filter { synonym ->
        current.canonicalName(synonym.sameAs)?.let { TrickVocabulary.normalized(it) } == trick.key
    }

    /**
     * Sends the queued synonyms to the farm while [contributes], with the account's session
     * (`POST /api/labels/synonyms`). With contributing off, the queue is dropped, as the outbox's is. A failure keeps
     * the queue for the next launch or foreground; a dead session signs out.
     */
    suspend fun sendSynonyms(account: FarmAccount, contributes: Boolean) {
        if (isSending || unsent.isEmpty()) return
        if (!contributes) {
            unsent = emptyList()
            persistSynonyms()
            return
        }
        val client = client ?: return
        if (!account.isSignedIn || !account.credentials.hasConsented) return
        val session = account.credentials.sessionToken ?: return
        val batch = unsent.take(SynonymCandidates.maximumCount)
        val pairs = SynonymCandidates.batch(batch)
        isSending = true
        try {
            if (pairs.isNotEmpty()) client.suggestSynonyms(pairs, session)
        } catch (_: FarmError.Unauthenticated) {
            account.sessionEnded()
            return
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Kept for the next try unless the farm refused them for good; a suggestion is never worth holding
            // anything up.
            if (!refusesForGood(e)) return
        } finally {
            isSending = false
        }
        unsent = unsent.filter { !batch.contains(it) }
        persistSynonyms()
    }

    private fun persistSynonyms() {
        val synonymsURL = synonymsURL ?: return
        val data = runCatching {
            TurnipJson.encodeToString(SynonymsFile(synonyms = synonyms, unsent = unsent)).encodeToByteArray()
        }.getOrNull() ?: return
        runCatching { synonymsURL.writeBytesAtomically(data) }
    }

    companion object {
        val shared: VocabularyStore by lazy {
            VocabularyStore(
                client = FarmConfiguration.endpoint?.let { FarmClient.live(it) },
                cacheURL = defaultCacheURL,
                synonymsURL = defaultSynonymsURL,
            )
        }

        /** The farm's vocabulary changes when its curators remap names, not by the minute. */
        private const val refreshInterval: TimeInterval = 6.0 * 60 * 60

        /**
         * A refusal another try would get again: the farm answered, and not with a rate limit or a failure of its
         * own. A `404` is a farm without `POST /api/labels/synonyms` yet, one deployed before it, so the pair waits
         * for the farm that has it; `408` and `429` pass with time.
         */
        fun refusesForGood(error: Throwable): Boolean = when (error) {
            is FarmError.Rejected -> error.code != "NOT_FOUND"
            is FarmError.AccountBlocked -> true
            is FarmError.Http -> error.status in 400 until 500 && error.status !in listOf(404, 408, 429)
            else -> false
        }

        val defaultCacheURL: File?
            get() = File(AppDirectories.applicationSupport, "turnip-vocabulary.json")

        val defaultSynonymsURL: File?
            get() = File(AppDirectories.applicationSupport, "turnip-synonyms.json")
    }
}

/** Seconds from [other] to this instant, as Foundation's `Date.timeIntervalSince(_:)`. */
internal fun Instant.timeIntervalSince(other: Instant): TimeInterval =
    (epochSecond - other.epochSecond).toDouble() + (nano - other.nano) / 1_000_000_000.0

/**
 * Writes [bytes] to this file the way Foundation's `.atomic` option does: into a temporary file beside it, then
 * renamed over it, so a reader sees the old contents or the new, never part of either. Creates the parent directory.
 */
internal fun File.writeBytesAtomically(bytes: ByteArray) {
    val directory = absoluteFile.parentFile
    directory?.mkdirs()
    val temporary = File.createTempFile(".$name.", ".tmp", directory)
    try {
        temporary.writeBytes(bytes)
        if (!temporary.renameTo(this)) {
            java.nio.file.Files.move(
                temporary.toPath(),
                toPath(),
                java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                java.nio.file.StandardCopyOption.ATOMIC_MOVE,
            )
        }
    } finally {
        temporary.delete()
    }
}
