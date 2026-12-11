package com.hoiekim.turnip.profile

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.hoiekim.turnip.contribution.ClipName
import com.hoiekim.turnip.contribution.ContributionPose
import com.hoiekim.turnip.contribution.LabelOrigin
import com.hoiekim.turnip.contribution.TrickVocabulary
import com.hoiekim.turnip.contribution.VocabularyStore
import com.hoiekim.turnip.designsystem.AccessibilityAnnouncing
import com.hoiekim.turnip.designsystem.postAccessibilityAnnouncement
import com.hoiekim.turnip.foundation.AppDirectories
import com.hoiekim.turnip.foundation.TimeInterval
import com.hoiekim.turnip.foundation.TurnipJson
import com.hoiekim.turnip.foundation.TurnipLog
import com.hoiekim.turnip.foundation.uuidString
import com.hoiekim.turnip.nameclips.addName
import com.hoiekim.turnip.nameclips.replaceName
import com.hoiekim.turnip.personalization.ClipEmbedding
import com.hoiekim.turnip.personalization.PersonalLayer
import com.hoiekim.turnip.pose.PoseFrameResult
import com.hoiekim.turnip.trickdetection.TrickWindow
import com.hoiekim.turnip.trickmodel.ModelProposal
import com.hoiekim.turnip.trickmodel.WindowEmbeddings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.UUID
import kotlin.math.floor
import kotlin.math.roundToLong

/** One video that produced at least one saved clip (`docs/PROFILE_DESIGN.md` §2.1). */
@Serializable
data class LibrarySource(
    /**
     * The original's `MediaAsset.localIdentifier` on this device. Never leaves the device. A record read on another
     * device holds the old device's, which `cloudID` or the match by date and duration relinks.
     */
    val assetID: String,
    /**
     * The original's cloud identifier, which names it on every device sharing the user's cloud library. Android's
     * media library has none, so the production lookup never finds one; kept for the file format and the relink
     * logic. Never leaves the device.
     */
    val cloudID: String? = null,
    /**
     * The `DeviceMark` of the device that first saved a clip of it; `null` for records written before the library
     * stamped them, and where the mark couldn't be read.
     */
    val savedOn: String? = null,
    /** When the original was recorded (`MediaAsset.creationDate`); `null` when the gallery had no date. */
    @Serializable(with = LibraryDateSerializer::class)
    val recordedAt: Instant? = null,
    val duration: TimeInterval,
)

/** One clip saved to the gallery (`docs/PROFILE_DESIGN.md` §2.1). */
@Serializable
data class LibraryClip(
    /** The clip's `clip_id`, minted when the clip was created on Name Clips: the ID a contribution sends. */
    @Serializable(with = LibraryUuidSerializer::class)
    val id: UUID,
    val sourceAssetID: String,
    /** The window, in source seconds. */
    val startTime: TimeInterval,
    val endTime: TimeInterval,
    /**
     * The saved clip's `MediaAsset.localIdentifier` on this device. Never leaves the device. A record read on
     * another device holds the old device's, which `exportCloudID` or the match by date and duration relinks.
     */
    val exportAssetID: String,
    /** The saved clip's cloud identifier, as [LibrarySource.cloudID]. Never leaves the device. */
    val exportCloudID: String? = null,
    /** The `DeviceMark` of the device that saved [exportAssetID], as [LibrarySource.savedOn]. */
    val savedOn: String? = null,
    val names: List<ClipName>,
    val isMe: Boolean,
    val isAutoDetected: Boolean,
    /**
     * How the trick model proposed the clip; `null` for a clip the heuristic proposed or the user added, and for
     * every clip saved before the app had a trick model.
     */
    val proposal: ModelProposal? = null,
    /**
     * The stored pose this clip was cut from ([SourcePoseStore]). A clip names its own, rather than its source
     * holding one, because following everyone gives a video a pose per person, and a person's ID only means
     * something inside one analysis. `null` when the save had no pose to keep, and for every clip saved before the
     * library kept pose.
     */
    val poseID: String? = null,
    /**
     * When the trick happened: the source's recording date plus the clip's offset into it, or the save's date when
     * the gallery had no recording date. Sessions and the gallery's order read it.
     */
    @Serializable(with = LibraryDateSerializer::class)
    val recordedAt: Instant,
    @Serializable(with = LibraryDateSerializer::class)
    val savedAt: Instant,
    /**
     * When a name was last given to the clip, by its save or on the Profile's screens: what orders the user's recent
     * names ([ClipLibrary.recentNames]). `null` for a clip saved before the library kept it, which counts from
     * [savedAt].
     */
    @Serializable(with = LibraryDateSerializer::class)
    val namedAt: Instant? = null,
) {
    val duration: TimeInterval get() = endTime - startTime
}

/**
 * A trick-model proposal shown on Name Clips and trashed there, on a pose the library keeps
 * (`docs/PERSONALIZATION_DESIGN.md` §3): the source, the pose of the person it was proposed for, and the canonical
 * 10 Hz frames it was proposed over, end exclusive. Nothing else: not a clip, an export or a name. The personal keep
 * layer reads it as a segment the user didn't keep.
 */
@Serializable
data class DismissedWindow(
    val sourceAssetID: String,
    val poseID: String,
    val startFrame: Int,
    val endFrame: Int,
)

/** What one save, Clip List's or Name Clips', hands the library: the video and each of its clips now in the gallery. */
data class LibrarySave(
    val sourceAssetID: String,
    val sourceDuration: TimeInterval,
    val clips: List<Clip>,
    /** The proposals trashed on the video, each on a pose this save stores. Empty while Learn from my clips is off. */
    val dismissedWindows: List<DismissedWindow> = emptyList(),
    /**
     * The trick model's run over each stored pose, by pose ID, for the personal layer's cache; the library doesn't
     * keep it, for the same reason as [Clip.embedding].
     */
    val runs: Map<String, WindowEmbeddings> = emptyMap(),
    /**
     * When the source was recorded, for a draft's take, whose original the gallery may not have (`Draft.recordedAt`);
     * a video in the gallery is dated by the gallery.
     */
    val sourceRecordedAt: Instant? = null,
) {
    data class Clip(
        val id: UUID,
        val window: TrickWindow,
        val exportAssetID: String,
        val names: List<ClipName>,
        val isMe: Boolean,
        val isAutoDetected: Boolean,
        val proposal: ModelProposal?,
        val poseID: String? = null,
        /**
         * The clip's embedding under the model that analyzed it. For the personal layer, whose cache keeps it; the
         * library doesn't, since it would grow the library's file with every save.
         */
        val embedding: ClipEmbedding? = null,
    )
}

/**
 * The on-device clip library (`docs/PROFILE_DESIGN.md` §2): every clip Clip List or Name Clips saved, its names and
 * whether it shows the user, and the achievements earned from them. The Profile is computed from it on the device.
 * All that ever leaves is what a contribution sends: a saved clip's id and names, read here so a waiting upload sends
 * the clip as it stands.
 *
 * Records point at their videos by `MediaAsset.localIdentifier`, the MediaStore id, which belongs to this device's
 * media library, and keep a cloud identifier beside it where one exists, so records that no longer name a video find
 * it again ([relinkAssets]).
 *
 * Kept as one JSON file in [AppDirectories.applicationSupport] (outside backups on Android, never evicted),
 * rewritten whole and atomically on every change, with the iOS file's keys. The file carries a schema version: a file
 * this build can't read — corrupt, or written by a newer build — is moved aside under a dated name rather than
 * overwritten, and the library starts empty. A failed write is logged and leaves the change in memory for this run;
 * the next change writes the whole library again.
 *
 * Main-thread state, as the iOS class is `@MainActor`: Compose reads the published lists as snapshot state.
 * Calendar days are counted in [zone], iOS's injected `Calendar`.
 */
class ClipLibrary(
    private val fileURL: File?,
    private val vocabulary: () -> TrickVocabulary,
    private val zone: () -> ZoneId = { ZoneId.systemDefault() },
    private val now: () -> Instant = { Instant.now() },
    /**
     * Speaks an achievement earned by a name given on the Profile's own screens. One earned by a save on Clip List
     * or Name Clips is spoken by that save's own announcement instead.
     */
    private val announce: AccessibilityAnnouncing = { postAccessibilityAnnouncement(it) },
    /** This device's `DeviceMark`, read when it's needed. */
    private val deviceMark: () -> String? = { null },
) {
    private var clipsState by mutableStateOf(emptyList<LibraryClip>())

    var clips: List<LibraryClip>
        get() = clipsState
        private set(value) {
            clipsState = value
            recentNamesByTime = null
        }

    var sources by mutableStateOf(emptyList<LibrarySource>())
        private set

    var earned by mutableStateOf(emptyList<EarnedAchievement>())
        private set

    /**
     * Trashed proposals on the poses the library keeps, for the personal layer. Each goes with its pose, and all of
     * them when Learn from my clips is turned off.
     */
    var dismissedWindows by mutableStateOf(emptyList<DismissedWindow>())
        private set

    /** Whether a relink pass is under way, so the Profile appearing again doesn't start another. */
    private var isRelinking = false

    /** When the Profile last started a relink pass ([relinkAssetsIfDue]). */
    private var lastRelinkStart: Instant? = null

    /**
     * Which device decided whether the records saved before the library stamped them were saved there, and what it
     * decided ([LibraryDevice.legacySavedHere]).
     */
    private var legacyOrigin: LegacyOrigin? = null

    /**
     * Every name on a clip, each spelling once, the most recently given first: [recentNames] before it groups by
     * trick, worked out again only once the clips change.
     */
    private var recentNamesByTime: List<String>? = null

    val poseStore: SourcePoseStore = SourcePoseStore.besideLibraryFile(fileURL)

    @Serializable
    private data class Snapshot(
        val schemaVersion: Int,
        val sources: List<LibrarySource>,
        val clips: List<LibraryClip>,
        val earned: List<EarnedAchievement>,
        /** Optional so a file written before the library kept them still reads. */
        val dismissedWindows: List<DismissedWindow>? = null,
        val legacyOrigin: LegacyOrigin? = null,
    )

    @Serializable
    private data class LegacyOrigin(
        val deviceMark: String,
        val savedHere: Boolean,
    )

    @Serializable
    private data class SchemaHeader(
        val schemaVersion: Int,
    )

    init {
        load()
    }

    // region Reading

    fun clip(id: UUID): LibraryClip? = clips.firstOrNull { it.id == id }

    /**
     * Saved clips with no name yet, for "Needs a name": the most recent video first, each video's clips in the order
     * they happen.
     */
    val unnamedClips: List<LibraryClip>
        get() = clips.filter { it.names.isEmpty() }.sortedWith { lhs, rhs ->
            val lhsSource = lhs.recordedAt.addingTimeInterval(-lhs.startTime)
            val rhsSource = rhs.recordedAt.addingTimeInterval(-rhs.startTime)
            if (lhs.sourceAssetID != rhs.sourceAssetID) {
                rhsSource.compareTo(lhsSource)
            } else {
                lhs.startTime.compareTo(rhs.startTime)
            }
        }

    /**
     * The names given to clips of [clip]'s video, each once, in the order the clips happen: the first suggestions
     * when naming it, since a session is mostly repeats of a few tricks.
     */
    fun namesUsed(clip: LibraryClip): List<String> {
        val seen = HashSet<String>()
        return clips
            .filter { it.sourceAssetID == clip.sourceAssetID }
            .sortedBy { it.startTime }
            .flatMap { it.names }
            .map { it.name }
            .filter { seen.add(TrickVocabulary.normalized(it)) }
    }

    /**
     * The names the user has given saved clips, the most recently given first, one per trick: the naming suggestions
     * offer them after the names on the clip's own video, so a name used on an earlier video is a tap away
     * (`docs/PROFILE_DESIGN.md` §4.2). A name resolves to its trick as the gallery groups it, under today's
     * vocabulary, so `cork` and `corkscrew` take one place, spelled as it was given last. A combo stays one name.
     * Only names still on a clip count, so a name removed from every clip drops out.
     */
    val recentNames: List<String>
        get() {
            val vocabulary = vocabulary()
            val seen = HashSet<String>()
            return namesByTime.filter { name ->
                val key = vocabulary.canonicalName(name)?.let { TrickVocabulary.normalized(it) }
                    ?: TrickVocabulary.normalized(name)
                seen.add(key)
            }
        }

    private val namesByTime: List<String>
        get() {
            recentNamesByTime?.let { return it }
            val seen = HashSet<String>()
            val names = clips
                .sortedWith { lhs, rhs ->
                    val lhsAt = lhs.namedAt ?: lhs.savedAt
                    val rhsAt = rhs.namedAt ?: rhs.savedAt
                    if (lhsAt != rhsAt) rhsAt.compareTo(lhsAt) else lhs.id.uuidString.compareTo(rhs.id.uuidString)
                }
                // A clip's later names were given after its earlier ones.
                .flatMap { it.names.asReversed() }
                .map { it.name }
                .filter { seen.add(TrickVocabulary.normalized(it)) }
            recentNamesByTime = names
            return names
        }

    // endregion

    // region Writing

    /**
     * Records a save: the video, and each clip with the asset the gallery gave it and the names it had. A clip
     * already in the library is updated in place, keeping the date it was first saved — a retry after a partial
     * failure, or a clip edited and saved again. Returns the achievements the save earned, for the save's own
     * announcement to speak.
     */
    fun record(save: LibrarySave, sourceRecordedAt: Instant?): List<EarnedAchievement> {
        if (save.clips.isEmpty()) return emptyList()
        val savedAt = now()
        val mark = deviceMark()
        val sources = sources.toMutableList()
        val source: LibrarySource
        val sourceIndex = sources.indexOfFirst { it.assetID == save.sourceAssetID }
        if (sourceIndex >= 0) {
            source = sources[sourceIndex].let {
                it.copy(recordedAt = it.recordedAt ?: sourceRecordedAt, duration = save.sourceDuration)
            }
            sources[sourceIndex] = source
        } else {
            source = LibrarySource(
                assetID = save.sourceAssetID,
                savedOn = mark,
                recordedAt = sourceRecordedAt,
                duration = save.sourceDuration,
            )
            sources.add(source)
        }
        this.sources = sources
        val clips = clips.toMutableList()
        for (saved in save.clips) {
            val existing = clips.firstOrNull { it.id == saved.id }
            val sameExport = existing?.exportAssetID == saved.exportAssetID
            val clip = LibraryClip(
                id = saved.id,
                sourceAssetID = save.sourceAssetID,
                startTime = saved.window.startTime,
                endTime = saved.window.endTime,
                exportAssetID = saved.exportAssetID,
                exportCloudID = if (sameExport) existing?.exportCloudID else null,
                savedOn = if (sameExport) existing?.savedOn else mark,
                names = saved.names,
                isMe = saved.isMe,
                isAutoDetected = saved.isAutoDetected,
                proposal = saved.proposal,
                poseID = saved.poseID ?: existing?.poseID,
                recordedAt = source.recordedAt?.addingTimeInterval(saved.window.startTime) ?: existing?.recordedAt
                    ?: savedAt,
                savedAt = existing?.savedAt ?: savedAt,
                // A save again with the same names gives none.
                namedAt = if (existing != null && existing.names == saved.names) existing.namedAt else savedAt,
            )
            val index = clips.indexOfFirst { it.id == saved.id }
            if (index >= 0) clips[index] = clip else clips.add(clip)
        }
        this.clips = clips
        val storedPoses = clips.mapNotNull { it.poseID }.toSet()
        val dismissed = dismissedWindows.toMutableList()
        for (window in save.dismissedWindows) {
            if (window.poseID in storedPoses && window !in dismissed) dismissed.add(window)
        }
        dismissedWindows = dismissed
        val newlyEarned = recordEarned()
        persist()
        return newlyEarned
    }

    /** Adds a trick name to a saved clip, by the same rules as naming on Name Clips. */
    fun addName(name: String, origin: LabelOrigin, id: UUID) {
        val namedAt = now()
        update(id) { clip ->
            val names = clip.names.toMutableList()
            if (!names.addName(name, origin)) return@update null
            clip.copy(names = names.toList(), namedAt = namedAt)
        }
    }

    fun removeName(name: ClipName, id: UUID) {
        update(id) { clip ->
            val names = clip.names.filter { it != name }
            if (names.size == clip.names.size) null else clip.copy(names = names)
        }
    }

    /** "Did you mean": the vocabulary's spelling in place of a typed name. */
    fun replaceName(name: ClipName, canonical: String, id: UUID) {
        val namedAt = now()
        update(id) { clip ->
            val names = clip.names.toMutableList()
            if (!names.replaceName(name, canonical)) return@update null
            clip.copy(names = names.toList(), namedAt = namedAt)
        }
    }

    fun setIsMe(isMe: Boolean, id: UUID) {
        update(id) { clip -> if (clip.isMe == isMe) null else clip.copy(isMe = isMe) }
    }

    /**
     * Removes a clip from the library; its video in the gallery is the caller's to delete or keep. A video with no
     * clip left goes too, and so does a pose no clip names any more, with the trashed proposals on it. What the clip
     * earned stays earned.
     */
    fun delete(id: UUID) {
        delete(setOf(id))
    }

    /** Removes several clips at once, each as `delete(id)` removes one, in one write. IDs no clip has are skipped. */
    fun delete(ids: Set<UUID>) {
        val removed = clips.filter { it.id in ids }
        if (removed.isEmpty()) return
        clips = clips.filter { it.id !in ids }
        val releasedSources = removed.map { it.sourceAssetID }.toSet() - clips.map { it.sourceAssetID }.toSet()
        sources = sources.filter { it.assetID !in releasedSources }
        val releasedPoses = removed.mapNotNull { it.poseID }.toSet() - clips.mapNotNull { it.poseID }.toSet()
        dismissedWindows = dismissedWindows.filter { it.poseID !in releasedPoses }
        persist()
        for (poseID in releasedPoses) {
            poseStore.remove(poseID)
        }
    }

    /**
     * [relinkAssets] against the gallery, as the Profile runs it whenever it appears and whenever the app becomes
     * active: at most once per [relinkInterval], since it asks the gallery about every record still without a video
     * or a cloud identifier.
     */
    suspend fun relinkAssetsIfDue(lookup: LibraryAssetLookup = LibraryAssetLookup.photos) {
        val lastRelinkStart = lastRelinkStart
        if (lastRelinkStart != null && now().timeIntervalSince(lastRelinkStart) < relinkInterval) return
        this.lastRelinkStart = now()
        relinkAssets(lookup)
    }

    /**
     * Points every record at its video on this device, and keeps each video's cloud identifier where the gallery has
     * one ([LibraryAssetRelink]): a library whose records no longer name their videos finds them as they arrive. The
     * lookups run off the main thread; a record changed meanwhile keeps its change.
     */
    suspend fun relinkAssets(lookup: LibraryAssetLookup = LibraryAssetLookup.photos) {
        if (isRelinking || (clips.isEmpty() && sources.isEmpty())) return
        isRelinking = true
        try {
            val clips = clips
            val sources = sources
            val device = deviceMark()?.let { mark ->
                LibraryDevice(
                    mark = mark,
                    legacySavedHere = if (legacyOrigin?.deviceMark == mark) legacyOrigin?.savedHere else null,
                )
            }
            val relink = withContext(Dispatchers.Default) {
                LibraryAssetRelink.make(clips = clips, sources = sources, device = device, lookup = lookup)
            }
            if (relink.isEmpty) return
            var changed = false
            val savedHere = relink.legacySavedHere
            if (device != null && savedHere != null && legacyOrigin?.deviceMark != device.mark) {
                legacyOrigin = LegacyOrigin(deviceMark = device.mark, savedHere = savedHere)
                changed = true
            }
            changed = apply(relink) || changed
            if (changed) persist()
        } finally {
            isRelinking = false
        }
    }

    /** Applies a pass where each record still holds what the pass read; returns whether anything changed. */
    private fun apply(relink: LibraryAssetRelink): Boolean {
        var changed = false
        val clips = clips.toMutableList()
        for ((id, change) in relink.exports) {
            val index = clips.indexOfFirst { it.id == id }
            if (index < 0 || clips[index].exportAssetID != change.before) continue
            clips[index] = clips[index].copy(exportAssetID = change.after)
            changed = true
        }
        if (changed) this.clips = clips
        changed = applyCloudIDs(relink) || changed
        for ((heldID, localID) in relink.sources) {
            changed = moveSource(heldID, localID) || changed
        }
        return changed
    }

    private fun applyCloudIDs(relink: LibraryAssetRelink): Boolean {
        var changed = false
        val clips = clips.toMutableList()
        var clipsChanged = false
        for ((id, change) in relink.exportCloudIDs) {
            val index = clips.indexOfFirst { it.id == id }
            if (index < 0 || clips[index].exportAssetID != change.before || clips[index].exportCloudID != null) continue
            clips[index] = clips[index].copy(exportCloudID = change.after)
            clipsChanged = true
        }
        if (clipsChanged) {
            this.clips = clips
            changed = true
        }
        val sources = sources.toMutableList()
        var sourcesChanged = false
        for ((heldID, cloudID) in relink.sourceCloudIDs) {
            val index = sources.indexOfFirst { it.assetID == heldID }
            if (index < 0 || sources[index].cloudID != null) continue
            sources[index] = sources[index].copy(cloudID = cloudID)
            sourcesChanged = true
        }
        if (sourcesChanged) {
            this.sources = sources
            changed = true
        }
        return changed
    }

    /**
     * Moves a source, its clips and the proposals trashed on it to the identifier its video has on this device. A
     * save of the same video made here meanwhile already has a record under that identifier: the two become one.
     */
    private fun moveSource(heldID: String, localID: String): Boolean {
        val sources = sources.toMutableList()
        val index = sources.indexOfFirst { it.assetID == heldID }
        if (index < 0) return false
        val existing = sources.indexOfFirst { it.assetID == localID }
        if (existing >= 0) {
            val moved = sources[index]
            sources[existing] = sources[existing].let {
                it.copy(
                    recordedAt = it.recordedAt ?: moved.recordedAt,
                    cloudID = it.cloudID ?: moved.cloudID,
                    savedOn = it.savedOn ?: moved.savedOn,
                )
            }
            sources.removeAt(index)
        } else {
            sources[index] = sources[index].copy(assetID = localID)
        }
        this.sources = sources
        clips = clips.map { if (it.sourceAssetID == heldID) it.copy(sourceAssetID = localID) else it }
        val seen = HashSet<DismissedWindow>()
        dismissedWindows = dismissedWindows
            .map { if (it.sourceAssetID == heldID) it.copy(sourceAssetID = localID) else it }
            .filter { seen.add(it) }
        return true
    }

    /** Forgets every trashed proposal: Learn from my clips turned off (`docs/PERSONALIZATION_DESIGN.md` §8). */
    fun removeDismissedWindows() {
        if (dismissedWindows.isEmpty()) return
        dismissedWindows = emptyList()
        persist()
    }

    /**
     * Records and announces what the library earns under today's vocabulary: a newer one can merge two names'
     * counts without the library changing, so the Profile calls this as it appears and when the vocabulary changes.
     */
    fun refreshEarned() {
        val newlyEarned = recordEarned()
        if (newlyEarned.isEmpty()) return
        persist()
        announce(ProfileAccessibility.earnedAnnouncement(newlyEarned))
    }

    /** Writes an earned record for each level and milestone the library now reaches that none records yet. */
    private fun recordEarned(): List<EarnedAchievement> {
        val counts = Achievements.counts(clips, vocabulary(), zone())
        val newlyEarned =
            Achievements.newlyEarned(counts = counts, earned = earned, vocabulary = vocabulary(), date = now())
        if (newlyEarned.isEmpty()) return emptyList()
        earned = earned + newlyEarned
        return newlyEarned
    }

    /**
     * Applies [change] to one clip; [change] returns the changed clip, or `null` when it changed nothing. A change
     * that earns something is announced here, since the screens that name saved clips have no save of their own to
     * announce it with.
     */
    private fun update(id: UUID, change: (LibraryClip) -> LibraryClip?) {
        val index = clips.indexOfFirst { it.id == id }
        if (index < 0) return
        val clip = change(clips[index]) ?: return
        clips = clips.toMutableList().also { it[index] = clip }
        val newlyEarned = recordEarned()
        persist()
        if (newlyEarned.isNotEmpty()) {
            announce(ProfileAccessibility.earnedAnnouncement(newlyEarned))
        }
    }

    // endregion

    // region Persistence

    private fun load() {
        val fileURL = fileURL ?: return
        if (!fileURL.exists()) return
        try {
            val text = fileURL.readText()
            val header = TurnipJson.decodeFromString(SchemaHeader.serializer(), text)
            if (header.schemaVersion != schemaVersion) {
                logger.error("Library schema ${header.schemaVersion} is not $schemaVersion")
                setAside(fileURL)
                return
            }
            val snapshot = TurnipJson.decodeFromString(Snapshot.serializer(), text)
            sources = snapshot.sources
            clips = snapshot.clips
            earned = snapshot.earned
            dismissedWindows = snapshot.dismissedWindows ?: emptyList()
            legacyOrigin = snapshot.legacyOrigin
        } catch (error: Exception) {
            logger.error("Library unreadable: ${error.message}", error)
            setAside(fileURL)
        }
    }

    /**
     * Moves an unreadable library file out of the way, so the next write can't destroy what a newer build, or a
     * later fix, could still read.
     */
    private fun setAside(fileURL: File) {
        val stamp = DateTimeFormatter.ISO_INSTANT.format(now().truncatedTo(ChronoUnit.SECONDS)).replace(":", "-")
        val destination = File(fileURL.absoluteFile.parentFile, "library-unreadable-$stamp.json")
        try {
            Files.move(fileURL.toPath(), destination.toPath())
        } catch (error: IOException) {
            logger.error("Couldn't set the library aside: ${error.message}", error)
        }
    }

    private fun persist() {
        val fileURL = fileURL ?: return
        val snapshot = Snapshot(
            schemaVersion = schemaVersion,
            sources = sources,
            clips = clips,
            earned = earned,
            dismissedWindows = dismissedWindows,
            legacyOrigin = legacyOrigin,
        )
        try {
            // JSONEncoder's `.sortedKeys`, so the file reads the same as the iOS library's.
            val element = sortedKeys(TurnipJson.encodeToJsonElement(Snapshot.serializer(), snapshot))
            val data = TurnipJson.encodeToString(JsonElement.serializer(), element).toByteArray(Charsets.UTF_8)
            val directory = fileURL.absoluteFile.parentFile
            Files.createDirectories(directory.toPath())
            val temporary = File(directory, ".${fileURL.name}.${System.nanoTime()}.tmp")
            try {
                temporary.writeBytes(data)
                Files.move(
                    temporary.toPath(),
                    fileURL.toPath(),
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING,
                )
            } finally {
                temporary.delete()
            }
        } catch (error: Exception) {
            logger.error("Library write failed: ${error.message}", error)
        }
    }

    // endregion

    companion object {
        const val schemaVersion = 1

        /**
         * The least time between two relink passes the Profile starts: each one asks the gallery about every record
         * still without a video or a cloud identifier.
         */
        const val relinkInterval: TimeInterval = 5.0 * 60

        private val logger = TurnipLog("ClipLibrary")

        val shared: ClipLibrary by lazy {
            ClipLibrary(
                fileURL = defaultFileURL,
                vocabulary = { VocabularyStore.shared.current },
                deviceMark = { DeviceMark.current() },
            )
        }

        /** `ClipLibrary/library.json` in [AppDirectories.applicationSupport]. */
        val defaultFileURL: File?
            get() = AppDirectories.applicationSupport.resolve("ClipLibrary").resolve("library.json")

        private fun sortedKeys(element: JsonElement): JsonElement = when (element) {
            is JsonObject ->
                JsonObject(element.entries.sortedBy { it.key }.associate { it.key to sortedKeys(it.value) })
            is JsonArray -> JsonArray(element.map { sortedKeys(it) })
            else -> element
        }
    }
}

/**
 * The production pose writer for `ClipListViewModel`: lays the frames on their grid and writes them off the main
 * thread, since a long take is megabytes to compress.
 */
suspend fun storeSourcePose(frames: List<PoseFrameResult>, duration: TimeInterval): String? =
    withContext(Dispatchers.Default) {
        ContributionPose.frames(frames, duration)?.let {
            SourcePoseStore.besideLibraryFile(ClipLibrary.defaultFileURL).store(it)
        }
    }

/**
 * The production library writer for `ClipListViewModel`: reads the video's recording date from the gallery, or from
 * the save for a draft's take that went unkept. Main thread, as the library is.
 */
fun recordInClipLibrary(save: LibrarySave): List<EarnedAchievement> {
    val recordedAt = LibraryMediaStore.asset(save.sourceAssetID)?.creationDate ?: save.sourceRecordedAt
    val earned = ClipLibrary.shared.record(save, sourceRecordedAt = recordedAt)
    PersonalLayer.shared.record(save)
    return earned
}

/**
 * Dates as Foundation's `JSONEncoder` writes them by default: seconds since 2001-01-01 00:00:00 UTC, as a number.
 */
internal object LibraryDateSerializer : KSerializer<Instant> {
    /** 2001-01-01 00:00:00 UTC in Unix seconds: Foundation's reference date. */
    private const val REFERENCE_DATE = 978_307_200L

    override val descriptor: SerialDescriptor =
        PrimitiveSerialDescriptor("com.hoiekim.turnip.profile.LibraryDate", PrimitiveKind.DOUBLE)

    override fun serialize(encoder: Encoder, value: Instant) {
        encoder.encodeDouble((value.epochSecond - REFERENCE_DATE) + value.nano / 1e9)
    }

    override fun deserialize(decoder: Decoder): Instant {
        val interval = decoder.decodeDouble()
        val seconds = floor(interval)
        val nanos = ((interval - seconds) * 1e9).roundToLong()
        return Instant.ofEpochSecond(seconds.toLong() + REFERENCE_DATE, nanos)
    }
}

/** UUIDs as Foundation writes them: `uuidString`, upper-case. */
internal object LibraryUuidSerializer : KSerializer<UUID> {
    override val descriptor: SerialDescriptor =
        PrimitiveSerialDescriptor("com.hoiekim.turnip.profile.LibraryUuid", PrimitiveKind.STRING)

    override fun serialize(encoder: Encoder, value: UUID) {
        encoder.encodeString(value.uuidString)
    }

    override fun deserialize(decoder: Decoder): UUID = UUID.fromString(decoder.decodeString())
}

/** `Date.addingTimeInterval`: [seconds] later, to the nanosecond. */
private fun Instant.addingTimeInterval(seconds: TimeInterval): Instant = plusNanos((seconds * 1e9).roundToLong())

/** `Date.timeIntervalSince`: seconds from [other] to this. */
private fun Instant.timeIntervalSince(other: Instant): TimeInterval = Duration.between(other, this).toNanos() / 1e9
