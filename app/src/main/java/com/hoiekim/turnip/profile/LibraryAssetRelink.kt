package com.hoiekim.turnip.profile

import com.hoiekim.turnip.contribution.KeychainSecretStore
import com.hoiekim.turnip.contribution.SecretStore
import com.hoiekim.turnip.drafts.Draft
import com.hoiekim.turnip.foundation.TimeInterval
import com.hoiekim.turnip.foundation.uuidString
import java.time.Instant
import java.util.UUID
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToLong

/** A video in this device's gallery, as the legacy relink compares it with a saved record. */
data class LibraryAssetCandidate(
    val localID: String,
    val duration: TimeInterval,
)

/**
 * What the library asks the media library to keep its records pointing at the right videos
 * (`docs/PROFILE_DESIGN.md` §3.2). Injected so tests can stand in for the gallery.
 *
 * A local identifier (iOS's `PHAsset.localIdentifier`, the MediaStore id here) is minted per device: a library read
 * on a new device holds identifiers that name nothing in that device's gallery. iOS keeps a cloud identifier beside
 * each local one, which names the same asset on every device sharing the user's cloud library, and maps it back to
 * the local one when that no longer resolves. Android's MediaStore has no such identifier, so [photos] finds none and
 * the match by date and duration does that work.
 */
class LibraryAssetLookup(
    /**
     * Whether the app can read the whole library. The match by date and duration waits for it: under partial access
     * a video outside the selection looks gone, and the match could pick the wrong one among the few the selection
     * holds. The map by cloud identifier is exact, so it runs under any access and finds what the selection holds.
     */
    val canReadWholeLibrary: () -> Boolean,
    /** Which of these local identifiers name an asset in this device's gallery. */
    val existing: (localIDs: List<String>) -> Set<String>,
    /**
     * Each local identifier's cloud identifier, for those the gallery has one for. A video not yet uploaded, or a
     * device without a cloud library, has none yet; the next pass asks again.
     */
    val cloudIDs: (localIDs: List<String>) -> Map<String, String>,
    /**
     * Each cloud identifier's local identifier on this device, for those the gallery can find. A video the cloud
     * library hasn't brought down to a new device yet isn't found until it has.
     */
    val localIDs: (cloudIDs: List<String>) -> Map<String, String>,
    /** The library's videos created within the range, for records with no cloud identifier saved on another device. */
    val videos: (createdIn: ClosedRange<Instant>) -> List<LibraryAssetCandidate>,
) {
    companion object {
        /** The production lookup, reading this device's MediaStore under the app's existing grant. */
        val photos: LibraryAssetLookup by lazy {
            LibraryAssetLookup(
                canReadWholeLibrary = { LibraryMediaStore.canReadWholeLibrary() },
                existing = { localIDs -> LibraryMediaStore.existing(localIDs) },
                // MediaStore has no cloud identifier: no record ever gets one, and none maps back.
                cloudIDs = { emptyMap() },
                localIDs = { emptyMap() },
                videos = { range -> LibraryMediaStore.videos(range) },
            )
        }
    }
}

/**
 * This device, as the relink pass tells the device that saved a record from one the library was moved onto
 * ([DeviceMark]).
 */
data class LibraryDevice(
    val mark: String,
    /**
     * Whether the records saved before the library stamped them were saved on this device, once a pass on this device
     * has decided it; `null` until then.
     */
    val legacySavedHere: Boolean? = null,
)

/**
 * What one relink pass changes in the library: worked out off the main thread from a copy of its records, then
 * applied only where a record still holds what the pass read.
 */
data class LibraryAssetRelink(
    /** Per clip, its video's local identifier on this device, where the one it held names nothing. */
    val exports: Map<UUID, Change> = emptyMap(),
    /** Per clip, the cloud identifier of its video, keyed to the local identifier it was read for. */
    val exportCloudIDs: Map<UUID, Change> = emptyMap(),
    /** Per source, keyed by the local identifier the library holds: its identifier on this device. */
    val sources: Map<String, String> = emptyMap(),
    /** Per source, keyed by the local identifier the library holds: its video's cloud identifier. */
    val sourceCloudIDs: Map<String, String> = emptyMap(),
    /**
     * This pass's decision on whether the unstamped records were saved on this device, when the device had none yet.
     */
    val legacySavedHere: Boolean? = null,
) {
    data class Change(
        val before: String,
        val after: String,
    )

    val isEmpty: Boolean
        get() = exports.isEmpty() && exportCloudIDs.isEmpty() && sources.isEmpty() && sourceCloudIDs.isEmpty() &&
            legacySavedHere == null

    /** The pass as it is worked out: Swift's `mutating` steps over one value. */
    private class Pass {
        val exports = LinkedHashMap<UUID, Change>()
        val exportCloudIDs = LinkedHashMap<UUID, Change>()
        val sources = LinkedHashMap<String, String>()
        val sourceCloudIDs = LinkedHashMap<String, String>()
        var legacySavedHere: Boolean? = null

        fun build() = LibraryAssetRelink(
            exports = exports.toMap(),
            exportCloudIDs = exportCloudIDs.toMap(),
            sources = sources.toMap(),
            sourceCloudIDs = sourceCloudIDs.toMap(),
            legacySavedHere = legacySavedHere,
        )

        /**
         * Whether the records saved before the library stamped them were saved on this device; `null` when there are
         * none, or when this pass can't tell yet.
         * - One of them relinked by cloud identifier in this pass held a local identifier this device doesn't know,
         *   though the gallery knows its video: it was saved elsewhere, under any access.
         * - Otherwise, with full access, they were saved here if any of their videos is found by the local identifier
         *   it holds, which no other device mints. Under partial access a video outside the selection looks gone, so
         *   the decision waits.
         * Decided before any relink of theirs makes their identifiers this device's own.
         */
        fun decideLegacySavedHere(
            clips: List<LibraryClip>,
            sources: List<LibrarySource>,
            present: Set<String>,
            wholeLibrary: Boolean,
        ): Boolean? {
            val unstampedClips = clips.filter { it.savedOn == null }
            val unstampedSources = sources.filter { it.savedOn == null }
            if (unstampedClips.isEmpty() && unstampedSources.isEmpty()) return null
            if (unstampedClips.any { exports[it.id] != null } ||
                unstampedSources.any { this.sources[it.assetID] != null }
            ) {
                return false
            }
            if (!wholeLibrary) return null
            val held = unstampedClips.map { it.exportAssetID } + unstampedSources.map { it.assetID }
            return held.any { it in present }
        }

        /** Step 2 of [make], over the records with no cloud identifier that were saved on another device. */
        fun relinkSavedElsewhere(
            clips: List<LibraryClip>,
            sources: List<LibrarySource>,
            device: LibraryDevice,
            legacySavedHere: Boolean?,
            matcher: LegacyMatcher,
        ) {
            fun savedElsewhere(savedOn: String?): Boolean =
                savedOn?.let { it != device.mark } ?: (legacySavedHere == false)
            relinkLegacy(
                clips.filter { it.exportCloudID == null && savedElsewhere(it.savedOn) },
                sources.filter { it.cloudID == null && savedElsewhere(it.savedOn) },
                matcher,
            )
        }

        fun relinkByCloudID(clips: List<LibraryClip>, sources: List<LibrarySource>, lookup: LibraryAssetLookup) {
            val cloudIDs = LinkedHashSet(clips.mapNotNull { it.exportCloudID } + sources.mapNotNull { it.cloudID })
            if (cloudIDs.isEmpty()) return
            val found = lookup.localIDs(cloudIDs.toList())
            for (clip in clips) {
                val localID = clip.exportCloudID?.let { found[it] } ?: continue
                if (localID == clip.exportAssetID) continue
                exports[clip.id] = Change(before = clip.exportAssetID, after = localID)
            }
            for (source in sources) {
                val localID = source.cloudID?.let { found[it] } ?: continue
                if (localID == source.assetID) continue
                this.sources[source.assetID] = localID
            }
        }

        /**
         * Pairs each record with the one video that fits it and no other record still unlinked, sources and clips
         * alike: a record whose own video hasn't arrived yet still fits the videos it could be mistaken for, so it
         * keeps another record from taking one. A record left with two fits, or with one another record shares, stays
         * unlinked: a clip shown with another clip's video is worse than one shown as missing. Taking a video that
         * fits no other record changes no other record's fits, so one round is all there is.
         */
        private fun relinkLegacy(clips: List<LibraryClip>, sources: List<LibrarySource>, matcher: LegacyMatcher) {
            val fits = mutableListOf<Pair<LegacyMatcher.Record, List<String>>>()
            for (source in sources) fits.add(LegacyMatcher.Record.Source(source.assetID) to matcher.fits(source))
            for (clip in clips) fits.add(LegacyMatcher.Record.Clip(clip.id) to matcher.fits(clip))
            val heldExports = LinkedHashMap<UUID, String>()
            for (clip in clips) heldExports.putIfAbsent(clip.id, clip.exportAssetID)
            for ((record, localID) in LegacyMatcher.uniquePairs(fits)) {
                when (record) {
                    is LegacyMatcher.Record.Source -> this.sources[record.value] = localID
                    is LegacyMatcher.Record.Clip -> {
                        val held = heldExports[record.value] ?: continue
                        exports[record.value] = Change(before = held, after = localID)
                    }
                }
            }
        }

        fun addCloudIDs(
            clips: List<LibraryClip>,
            sources: List<LibrarySource>,
            present: Set<String>,
            lookup: LibraryAssetLookup,
        ) {
            fun here(held: String, relinked: String?): String? = relinked ?: (if (held in present) held else null)
            val clipsAsking = clips.filter { it.exportCloudID == null }.mapNotNull { clip ->
                here(clip.exportAssetID, exports[clip.id]?.after)?.let { clip.id to it }
            }
            val sourcesAsking = sources.filter { it.cloudID == null }.mapNotNull { source ->
                here(source.assetID, this.sources[source.assetID])?.let { source.assetID to it }
            }
            val asked = LinkedHashSet(clipsAsking.map { it.second } + sourcesAsking.map { it.second })
            if (asked.isEmpty()) return
            val cloudIDs = lookup.cloudIDs(asked.toList())
            for ((clipID, localID) in clipsAsking) {
                cloudIDs[localID]?.let { exportCloudIDs[clipID] = Change(before = localID, after = it) }
            }
            for ((heldID, localID) in sourcesAsking) {
                cloudIDs[localID]?.let { sourceCloudIDs[heldID] = it }
            }
        }
    }

    companion object {
        /**
         * Works out the pass. In order:
         * 1. A record whose local identifier names nothing here, and which holds a cloud identifier, takes the local
         *    identifier the gallery maps that cloud identifier to.
         * 2. With full access, a record with no cloud identifier that was saved on another device takes the one video
         *    that fits it and no other such record ([LegacyMatcher]). A record saved on this device whose video names
         *    nothing was deleted in the gallery, and stays so.
         * 3. Every record that now names a video here and holds no cloud identifier gets one.
         */
        fun make(
            clips: List<LibraryClip>,
            sources: List<LibrarySource>,
            device: LibraryDevice?,
            lookup: LibraryAssetLookup,
        ): LibraryAssetRelink {
            // A discarded draft's take never reached the gallery: its source names no video for any pass to find, and
            // a video recorded at the same moment must not be matched to it.
            val photosSources = sources.filter { !it.assetID.startsWith(Draft.assetIdentifierPrefix) }
            val relink = Pass()
            val held = LinkedHashSet(clips.map { it.exportAssetID } + photosSources.map { it.assetID }).toList()
            if (held.isEmpty()) return relink.build()
            val present = lookup.existing(held)
            val missingClips = clips.filter { it.exportAssetID !in present }
            val missingSources = photosSources.filter { it.assetID !in present }
            relink.relinkByCloudID(missingClips, missingSources, lookup)
            if (device != null) {
                val wholeLibrary = lookup.canReadWholeLibrary()
                val legacySavedHere = device.legacySavedHere
                    ?: relink.decideLegacySavedHere(clips, photosSources, present, wholeLibrary)
                if (device.legacySavedHere == null) relink.legacySavedHere = legacySavedHere
                if (wholeLibrary) {
                    val sourceDurations = LinkedHashMap<String, TimeInterval>()
                    for (source in photosSources) sourceDurations.putIfAbsent(source.assetID, source.duration)
                    val matcher = LegacyMatcher(
                        lookup = lookup,
                        claimed = present + relink.exports.values.map { it.after } + relink.sources.values,
                        sourceDurations = sourceDurations,
                    )
                    relink.relinkSavedElsewhere(missingClips, missingSources, device, legacySavedHere, matcher)
                }
            }
            relink.addCloudIDs(clips, photosSources, present, lookup)
            return relink.build()
        }
    }
}

/**
 * The videos that could be a record's, for a record with no cloud identifier saved on another device. A source fits
 * by the creation date and duration the library read from its video. A clip fits by its window's duration and a
 * creation date during its save: the exporter writes no date of its own, so the gallery dates the clip by when it was
 * saved. A video another record holds or has taken fits nothing.
 */
data class LegacyMatcher(
    val lookup: LibraryAssetLookup,
    /** Every video a record holds or has been relinked to by cloud identifier. */
    val claimed: Set<String>,
    val sourceDurations: Map<String, TimeInterval>,
) {
    sealed class Record {
        data class Source(val value: String) : Record()

        data class Clip(val value: UUID) : Record()
    }

    fun fits(source: LibrarySource): List<String> {
        val recordedAt = source.recordedAt ?: return emptyList()
        val range = recordedAt.addingTimeInterval(-sourceDateTolerance)..recordedAt.addingTimeInterval(
            sourceDateTolerance,
        )
        return unclaimed(range)
            .filter { abs(it.duration - source.duration) <= sourceDurationTolerance }
            .map { it.localID }
    }

    fun fits(clip: LibraryClip): List<String> {
        val range = clip.savedAt.addingTimeInterval(-exportLead)..clip.savedAt.addingTimeInterval(exportLag)
        val expected = exportedDuration(clip)
        return unclaimed(range)
            .filter { abs(it.duration - expected) <= exportDurationTolerance }
            .map { it.localID }
    }

    /** The duration the exporter gave a clip: its window, trimmed to its source. */
    private fun exportedDuration(clip: LibraryClip): TimeInterval {
        val end = sourceDurations[clip.sourceAssetID]?.let { min(clip.endTime, it) } ?: clip.endTime
        return max(0.0, end - max(0.0, clip.startTime))
    }

    /** The videos created within [range] no record holds. */
    private fun unclaimed(range: ClosedRange<Instant>): List<LibraryAssetCandidate> =
        lookup.videos(range).filter { it.localID !in claimed }

    companion object {
        /** How far a source's video's creation date may sit from the one the library read from it. */
        const val sourceDateTolerance: TimeInterval = 1.0

        /** How far a source's video's duration may sit from the one the library read from it. */
        const val sourceDurationTolerance: TimeInterval = 0.5

        /**
         * An exported clip is created in the gallery while its save runs, before the library records the save's date,
         * and a save of many long clips can take minutes. A little after allows for a clock corrected meanwhile.
         */
        const val exportLead: TimeInterval = 60.0 * 60
        const val exportLag: TimeInterval = 5.0 * 60

        /**
         * How far an exported clip's duration may sit from its window's: about a frame of video and one of audio.
         * Wide enough that a clip's own video fits it, since a video that fits only a neighbor could be given to that
         * neighbor; clips of one save closer than twice this can fit each other's videos, and are then left alone.
         */
        const val exportDurationTolerance: TimeInterval = 0.1

        /** Each record that fits exactly one video which fits no other record, with that video. */
        fun uniquePairs(fits: List<Pair<Record, List<String>>>): List<Pair<Record, String>> {
            val fitting = HashMap<String, Int>()
            for ((_, localIDs) in fits) {
                for (localID in localIDs.toSet()) fitting[localID] = (fitting[localID] ?: 0) + 1
            }
            return fits.mapNotNull { (record, localIDs) ->
                val localID = localIDs.singleOrNull() ?: return@mapNotNull null
                if (fitting[localID] != 1) null else record to localID
            }
        }
    }
}

/**
 * A random mark minted once per device and kept in secure storage that never migrates to another device, so the clip
 * library can tell a record saved on this device from one moved onto it from another. `null` when the store can't be
 * read or written.
 */
object DeviceMark {
    private const val NAME = "device-mark"

    fun current(store: SecretStore = KeychainSecretStore(service = "com.hoiekim.turnip.device")): String? {
        store.value(NAME)?.let { return it }
        store.setValue(UUID.randomUUID().uuidString, NAME)
        return store.value(NAME)
    }
}

/** `Date.addingTimeInterval`: [seconds] later, to the nanosecond. */
private fun Instant.addingTimeInterval(seconds: TimeInterval): Instant = plusNanos((seconds * 1e9).roundToLong())
