package com.hoiekim.turnip.cliplist

import com.hoiekim.turnip.media.AVURLAsset
import android.graphics.Bitmap
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import com.hoiekim.turnip.clipeditor.AutoFollow
import com.hoiekim.turnip.clipeditor.ClipEditorResult
import com.hoiekim.turnip.clipeditor.ClipEditorSource
import com.hoiekim.turnip.clipeditor.ClipEditorViewModel
import com.hoiekim.turnip.clipeditor.FollowCrop
import com.hoiekim.turnip.clipeditor.FollowPose
import com.hoiekim.turnip.contribution.ClipName
import com.hoiekim.turnip.contribution.ContributionInvitation
import com.hoiekim.turnip.contribution.ContributionOutbox
import com.hoiekim.turnip.contribution.ContributionPlan
import com.hoiekim.turnip.contribution.FarmAccount
import com.hoiekim.turnip.contribution.LabelOrigin
import com.hoiekim.turnip.contribution.TrickVocabulary
import com.hoiekim.turnip.contribution.VideoIdentity
import com.hoiekim.turnip.designsystem.AccessibilityAnnouncing
import com.hoiekim.turnip.designsystem.postAccessibilityAnnouncement
import com.hoiekim.turnip.designsystem.postAccessibilityAnnouncementAfterScreenChange
import com.hoiekim.turnip.drafts.Draft
import com.hoiekim.turnip.drafts.DraftAnalysis
import com.hoiekim.turnip.drafts.DraftStore
import com.hoiekim.turnip.foundation.AppDirectories
import com.hoiekim.turnip.foundation.CGSize
import com.hoiekim.turnip.foundation.TimeInterval
import com.hoiekim.turnip.foundation.uuidString
import com.hoiekim.turnip.media.VideoTrackGeometry
import com.hoiekim.turnip.nameclips.addName
import com.hoiekim.turnip.nameclips.replaceName
import com.hoiekim.turnip.personalization.ClipEmbedding
import com.hoiekim.turnip.personalization.PersonalLayer
import com.hoiekim.turnip.personalization.PersonalSuggestions
import com.hoiekim.turnip.personalization.clipEmbedding
import com.hoiekim.turnip.pose.LabColor
import com.hoiekim.turnip.pose.PoseFrameResult
import com.hoiekim.turnip.pose.PoseTrack
import com.hoiekim.turnip.pose.TorsoColorReader
import com.hoiekim.turnip.pose.TorsoSample
import com.hoiekim.turnip.pose.VideoFrameSampler
import com.hoiekim.turnip.profile.ClipLibrary
import com.hoiekim.turnip.profile.DismissedWindow
import com.hoiekim.turnip.profile.EarnedAchievement
import com.hoiekim.turnip.profile.LibrarySave
import com.hoiekim.turnip.profile.ProfileAccessibility
import com.hoiekim.turnip.profile.recordInClipLibrary
import com.hoiekim.turnip.profile.storeSourcePose
import com.hoiekim.turnip.settings.TurnipSettings
import com.hoiekim.turnip.settings.TurnipSettingsStore
import com.hoiekim.turnip.trickdetection.ClipExportTransform
import com.hoiekim.turnip.trickdetection.ClipExporter
import com.hoiekim.turnip.trickdetection.ClipPhotosSaveError
import com.hoiekim.turnip.trickdetection.ClipPhotosSaver
import com.hoiekim.turnip.trickdetection.ClipSpec
import com.hoiekim.turnip.trickdetection.NormalizedRect
import com.hoiekim.turnip.trickdetection.TrickWindow
import com.hoiekim.turnip.trickmodel.ModelProposal
import com.hoiekim.turnip.trickmodel.WindowEmbeddings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import java.io.File
import java.net.URI
import java.time.Instant
import java.util.UUID
import kotlin.math.max
import kotlin.math.min

/**
 * Exports one clip: trims the source video to the window, crops to its rect, and writes an `.mp4` into `directory`.
 * Failures surface as [ClipSaveError.ExportFailed] so a save failure names the step; cancellation propagates
 * untouched.
 *
 * A function type rather than an interface so [ClipListViewModel]'s only seam is one value: the real clip exporter
 * plugs in here with a small adapter, and tests inject a fake.
 *
 * Concurrency contract: called from [ClipListViewModel.save], on the main thread, so implementations must not block
 * the calling thread. Do CPU-bound or blocking work off the main thread internally (e.g. `withContext`).
 */
typealias ExportOneClip = suspend (
    spec: ClipSpec,
    asset: URI,
    directory: File,
    progress: (Double) -> Unit,
) -> File

/**
 * Saves one exported file to the gallery and returns the new asset's identifier (`MediaAsset.localIdentifier`), which
 * the clip library keeps. `ClipPhotosSaver` plugs in here. Throws [ClipSaveError.PhotosSaveFailed] so a save failure
 * names the step. `albumTitle` is the Settings screen's "Save to an album" destination
 * (`TurnipSettings.albumDestination`), read once by `save()` and threaded through rather than read again per clip.
 *
 * Concurrency contract: same as [ExportOneClip].
 */
typealias SaveOneClipToPhotos = suspend (fileURL: File, albumTitle: String?) -> String

/**
 * Saves a draft's take itself to the gallery (`Draft.keepsOriginal`), dated when it was recorded, and returns the new
 * asset's identifier. Throws [ClipSaveError.PhotosSaveFailed]. `fileURL` is a copy of the take in the run's scratch
 * directory, never the draft's own file (`saveOriginalIfKept`).
 *
 * Concurrency contract: same as [ExportOneClip].
 */
typealias SaveOriginalToPhotos = suspend (fileURL: File, recordedAt: Instant) -> String

/**
 * Writes a save into the on-device clip library and returns the achievements it earned. `recordInClipLibrary` plugs in
 * here.
 */
typealias RecordSavedClips = (LibrarySave) -> List<EarnedAchievement>

/**
 * Keeps one pose for the clip library and returns the ID its clips name, or `null` when there is nothing to keep or
 * it couldn't be written, which costs the clips their pose and not their save. `storeSourcePose` plugs in here.
 *
 * Concurrency contract: same as [ExportOneClip].
 */
typealias StoreSourcePose = suspend (frames: List<PoseFrameResult>, duration: TimeInterval) -> String?

/**
 * Reads the colour of the top a clip's person wears in the frames of `samples` (`TorsoColorReader`), for Clip List's
 * shirt colour filter; `null` when no frame reads.
 *
 * Concurrency contract: same as [ExportOneClip].
 */
typealias ReadTorsoColor = suspend (samples: List<TorsoSample>, asset: URI) -> LabColor?

/** Orders a clip's suggestions (`docs/PERSONALIZATION_DESIGN.md` §4.2). `PersonalLayer` plugs in here. */
typealias RankClipNames = (
    embedding: ClipEmbedding?,
    proposal: ModelProposal?,
    used: List<String>,
    given: List<ClipName>,
) -> PersonalSuggestions

/** Whether a save offers contributing, recording the offer when it does (`ContributionInvitation.offerOnce`). */
typealias OfferContributing = suspend () -> Boolean

/**
 * Names which of a clip's two independently-failable steps broke: export and the gallery write fail independently
 * (e.g. gallery permission revoked mid-save), and the fix differs, so the failure message names the step.
 */
sealed class ClipSaveError(message: String) : Exception(message) {
    data class ExportFailed(val reason: String) : ClipSaveError(reason)

    data class PhotosSaveFailed(val reason: String) : ClipSaveError(reason)
}

/**
 * The name prefix for every save-run scratch directory. The stale-directory sweep below removes only directories
 * carrying this prefix; anything else sharing the parent folder is left alone.
 */
const val exportDirectoryNamePrefix = "turnip-export-"

/**
 * A fresh UUID-named scratch directory under the app's temp directory for one `save()` run: the clips it exports,
 * and the copy of a kept draft take the gallery is handed. `save()` removes it once every file in it has saved (or
 * failed) — nothing needs to outlive the run, since there is no share sheet here.
 */
fun defaultExportDirectory(): File =
    AppDirectories.temporary.resolve("$exportDirectoryNamePrefix${UUID.randomUUID().uuidString}")

/**
 * Best-effort sweep of orphaned save-run scratch directories. A killed screen never finishes its run, so its scratch
 * directory is left behind; each new run removes those stale siblings before making its own. Skips [current] (this
 * run's about-to-be-created directory), touches only directories whose name carries [exportDirectoryNamePrefix], and
 * swallows every failure — leftover scratch is untidy but bounded (the OS purges caches under pressure), so a sweep
 * failure must never fail the run.
 */
fun sweepStaleExportDirectories(parentDirectory: File, current: File) {
    val candidates = parentDirectory.listFiles()?.filter { !it.name.startsWith(".") } ?: emptyList()
    for (candidate in candidates) {
        if (candidate == current || !candidate.name.startsWith(exportDirectoryNamePrefix) || !candidate.isDirectory) {
            continue
        }
        try {
            candidate.deleteRecursively()
        } catch (_: Exception) {
            // Best effort.
        }
    }
}

/** The production [ExportOneClip], wired to the real pipeline step 7 (`ClipExporter`). */
private suspend fun exportOneClip(spec: ClipSpec, asset: URI, directory: File, progress: (Double) -> Unit): File =
    try {
        ClipExporter().export(spec, asset.toString(), directory, progress = progress).fileURL
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        throw ClipSaveError.ExportFailed(reason = e.localizedDescription)
    }

/** The production [SaveOneClipToPhotos], wired to `ClipPhotosSaver`. */
private suspend fun saveOneClipToPhotos(url: File, albumTitle: String?): String =
    try {
        ClipPhotosSaver().saveVideo(url, albumTitle = albumTitle)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        throw ClipSaveError.PhotosSaveFailed(reason = e.localizedDescription)
    }

/** The production [SaveOriginalToPhotos]: never into Settings' album, which is for saved clips. */
private suspend fun saveOriginalToPhotos(url: File, recordedAt: Instant): String =
    try {
        ClipPhotosSaver().saveVideo(url, creationDate = recordedAt)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        throw ClipSaveError.PhotosSaveFailed(reason = e.localizedDescription)
    }

/** `Error.localizedDescription`: the exception's message, or its description when it has none. */
private val Throwable.localizedDescription: String get() = localizedMessage ?: toString()

/**
 * A clip list over a draft ([Draft]): the store it writes the draft's state to as the list changes it, the draft as
 * it was when the list opened, and the analysis the list's clips were just cut from, which the draft keeps, `null`
 * when the list reopens a draft whose analysis is already kept.
 */
data class ClipListDraft(
    val store: DraftStore,
    val draft: Draft,
    val analysis: DraftAnalysis? = null,
)

/**
 * Where a "Save Clips" tap leaves its screen.
 */
sealed class SaveClipsOutcome {
    /** A clip failed: the screen stays up under the failure alert, for a retry. */
    data object Failed : SaveClipsOutcome()

    /** Every clip is in the gallery and nothing is asked: back to Home. */
    data object Finished : SaveClipsOutcome()

    /** Every clip is in the gallery, and the contribution sheet asks before Home. */
    data class AsksToContribute(val value: ContributionPlan) : SaveClipsOutcome()

    /**
     * Every clip is in the gallery, and with Contribute named clips off, the contribution sheet first asks whether to
     * contribute at all, then asks as [AsksToContribute] does, before Home.
     */
    data class InvitesToContribute(val value: ContributionPlan) : SaveClipsOutcome()
}

/**
 * Backing store for Clip List and the Name Clips it pushes, which share one: the video's clips with their windows,
 * framing and save state, and the names given them. `items[0]` stands for the source video itself: never one of the
 * clips, its window carries the video's gallery duration until the asset's own has loaded.
 *
 * Prepends the original-video item to `items`: the invariant that `items[0]` always stands for the source video,
 * enforced in one place rather than left to every call site to remember. `duration` seeds its full-video window; the
 * original never opens the editor, so this never needs re-deriving.
 *
 * `items` are the detected clips (`docs/UIUX.md` § "Clip Detail / Editor"): a clip with no follow crop of its own
 * shows Auto follow's, or the whole frame held still when the video has no pose analysis to fit. A clip added later
 * with "+" does the same.
 *
 * Main-thread state, as the iOS view model is `@MainActor`. [assetReader] is what the iOS code loads off the
 * `AVAsset` (its duration, its video track), and what [loader] decodes through.
 */
class ClipListViewModel(
    items: List<ClipListItem>,
    /**
     * Every scored frame of the source video (`DetectedClips.poseFrames`), handed to the editor so Auto follow can
     * fit the crop around the keypoints in the trimmed window, including frames a trim pulled in from outside the
     * clip's original window. Empty when nothing analyzed the video (the screenshot harness), in which case Auto crop
     * has nothing to fit.
     */
    private val poseFrames: List<PoseFrameResult> = emptyList(),
    /**
     * The people whose tricks became clips, when the video was analyzed following everyone (`DetectedClips.people`);
     * a clip with a `personID` reads its own person's frames instead of `poseFrames`.
     */
    private val people: List<PoseTrack> = emptyList(),
    /**
     * The trick model's embeddings over each pose it proposed clips from (`DetectedClips.windowEmbeddings`); empty
     * when the heuristic proposed.
     */
    private val windowEmbeddings: List<WindowEmbeddings> = emptyList(),
    private val asset: URI,
    /** The source video's `MediaAsset.localIdentifier`: the clip library's source and the contribution's video id. */
    private val assetIdentifier: String,
    duration: TimeInterval,
    /** The draft this list works on; `null` for a video already in the gallery. */
    private val draft: ClipListDraft? = null,
    private val assetReader: ClipAssetReader = MediaClipAssetReader(),
    private val loader: ClipThumbnailLoader = ClipThumbnailLoader(assetReader),
    private val exportClip: ExportOneClip = ::exportOneClip,
    private val saveToPhotos: SaveOneClipToPhotos = ::saveOneClipToPhotos,
    private val saveOriginal: SaveOriginalToPhotos = ::saveOriginalToPhotos,
    private val recordSaved: RecordSavedClips = { recordInClipLibrary(it) },
    private val storePose: StoreSourcePose = { frames, duration -> storeSourcePose(frames, duration) },
    private val rankNames: RankClipNames = { embedding, proposal, used, given ->
        PersonalLayer.shared.suggestions(embedding, proposal, used, given)
    },
    /** The names the user gave saved clips, the most recent first (`ClipLibrary.recentNames`). */
    private val recentNames: () -> List<String> = { ClipLibrary.shared.recentNames },
    private val readTorsoColor: ReadTorsoColor = { samples, asset -> TorsoColorReader().color(samples, AVURLAsset(asset)) },
    private val offerContributing: OfferContributing = { ContributionInvitation.offerOnce() },
    private val makeDirectory: () -> File = ::defaultExportDirectory,
    /**
     * Read once per `save()` run for the album destination — injected so a test can drive the album-on path without
     * touching the real `KeyValueStore.standard`-backed singleton.
     */
    private val settingsProvider: () -> TurnipSettings = { TurnipSettingsStore.shared.current },
    private val announce: AccessibilityAnnouncing = ::postAccessibilityAnnouncement,
    /**
     * For a message that lands as the screen changes: the zero-tricks notice, shown as this screen is pushed, and the
     * save's completion, posted just before the pop to Home.
     */
    private val announceAfterScreenChange: AccessibilityAnnouncing = ::postAccessibilityAnnouncementAfterScreenChange,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
) {
    private var itemsState by mutableStateOf(
        listOf(
            ClipListItem(
                window = TrickWindow(startTime = 0.0, endTime = max(duration, 0.0)),
                cropRect = NormalizedRect(minX = 0f, maxX = 1f, minY = 0f, maxY = 1f),
                isOriginal = true,
            ),
        ) + items,
    )

    /**
     * The clips, `items[0]` standing for the source video. A draft is written whenever they change, as the iOS view
     * model's sink on `$items` writes it.
     */
    var items: List<ClipListItem>
        get() = itemsState
        private set(value) {
            itemsState = value
            writeDraft(value)
        }

    /**
     * True while `save()` is exporting and saving clips — the screen shows a spinner and disables its content for this.
     */
    var isSaving: Boolean by mutableStateOf(false)
        private set

    /**
     * Set by `save()` when a clip failed and cleared once the screen's alert dismisses. `null` means no alert is
     * showing.
     */
    var saveFailureMessage: String? by mutableStateOf(null)

    /** Which clips the grid, Name Clips and Save Clips take ([clipsToName]), set on the filter sheet. */
    var filter: ClipFilter by mutableStateOf(ClipFilter())

    /**
     * What reading each clip's person's top found, by item id, for [filter]'s shirt colour. Kept through an edit,
     * since a retrim doesn't change whose clip it is. Read only while the filter sheet is up ([readTorsoColors],
     * [toggleShirtColorSource]), so the clips shown change only on that sheet and never under Name Clips.
     */
    var torsoColors: Map<UUID, TorsoColorReading> by mutableStateOf(emptyMap())
        private set

    /**
     * The Original tile's choice, for a draft (`Draft.keepsOriginal`): whether Save Clips saves the take itself to the
     * gallery too. Always false for a video already in the gallery.
     */
    var keepsOriginal: Boolean by mutableStateOf(draft?.draft?.keepsOriginal ?: false)
        private set

    /** The gallery identifier a draft's take landed as, once a Save Clips with Keep on wrote it. */
    var originalAssetID: String? by mutableStateOf(draft?.draft?.originalAssetID)
        private set

    /**
     * The item fields a decoded thumbnail actually depends on. Tagging cache entries with this, rather than clearing
     * the cache from every call site that can mutate an item, makes the cache self-invalidating: a decode started
     * before an edit and delivered after it carries the *pre-edit* key, so it can never read back as current for the
     * *post-edit* item, however the two race.
     */
    private data class ThumbnailCacheKey(
        val window: TrickWindow,
        val cropRect: NormalizedRect,
        val followCrop: FollowCrop?,
    ) {
        constructor(item: ClipListItem) : this(item.window, item.cropRect, item.followCrop)
    }

    private class CachedThumbnail(val key: ThumbnailCacheKey, val image: Bitmap)

    private class InFlightThumbnail(val key: ThumbnailCacheKey, val task: Deferred<Bitmap?>)

    /**
     * Decoded thumbnails by item id, each tagged with the key it was decoded from. Plain storage, not snapshot state:
     * a card reads it once, to seed its own thumbnail state ([cachedThumbnail]), and renders from that — so observing
     * it would recompose every card on every completed decode.
     */
    private val thumbnails = mutableMapOf<UUID, CachedThumbnail>()

    /**
     * The library source a draft's clips were first saved under (`Draft.sourceAssetID`), which every later save of
     * the take keeps.
     */
    private var lockedSourceAssetID: String? = draft?.draft?.sourceAssetID

    /**
     * One in-flight decode per id, tagged with the key it was started for — a caller only joins it when its own key
     * still matches, so a request that arrives for a freshly-edited item never gets handed the pre-edit decode
     * another caller is already waiting on.
     */
    private val inFlight = mutableMapOf<UUID, InFlightThumbnail>()

    /**
     * The pose stored for each person with a saved clip, `null` standing for a clip with no person: a retry after a
     * partial failure keeps what the first run stored.
     */
    private val storedPoseIDs = LinkedHashMap<Int?, String>()

    /**
     * The gallery asset each saved clip landed as, by item id: what the clip library records, and replaced when an
     * edited clip is saved again.
     */
    private val exportAssetIDs = LinkedHashMap<UUID, String>(draft?.draft?.exportAssetIDs ?: emptyMap())

    /**
     * The trick-model proposals trashed on this screen, by item id: whose run proposed each, and the frames it
     * proposed.
     */
    private val trashedProposals = LinkedHashMap<UUID, TrashedProposal>()

    private data class TrashedProposal(val personID: Int?, val frames: IntRange)

    private val autoFollow = AutoFollow()

    /**
     * Auto follow's crop for each window a clip without a follow crop of its own has been drawn over, so its tile,
     * poster and save fit it once.
     */
    private val autoFollowCrops = mutableMapOf<AutoFollowKey, FollowCrop>()

    /**
     * Each person's pose filled in from the take's other poses (`FollowPose`), and the frame size it was measured in:
     * a walk over the whole take, the same for every clip of theirs.
     */
    private val followPoses = mutableMapOf<Int, Pair<CGSize, List<PoseFrameResult>>>()

    private data class AutoFollowKey(val window: TrickWindow, val cropRect: NormalizedRect, val personID: Int?)

    /**
     * The asset's duration in seconds, loaded once per asset and shared by every card's range timeline, its loop's
     * window clamp, and [addClip]. `null` when the asset can't be read — the timeline then hides itself rather than
     * guessing a scale.
     */
    private var durationTask: Deferred<TimeInterval?>? = null

    /**
     * [assetDuration]'s result once it has resolved: the same duration the editor clamps a window to, which can differ
     * from the gallery duration `items[0]` carries.
     */
    private var loadedAssetDuration: TimeInterval? = null

    /** The video track and its geometry, loaded once per asset and shared by every card's live preview composition. */
    private var trackGeometryTask: Deferred<ClipVideoTrack?>? = null

    init {
        startWritingDraft()
    }

    /**
     * Where [item] sits among the clips shown ([clipsToName]), 1-based, and how many there are — the count a card's
     * TalkBack label reads off. `null` for the original video, which stands for the source already in the gallery
     * rather than a detected clip, and for a clip the filter hides.
     */
    fun clipPosition(item: ClipListItem): ClipPosition? {
        if (item.isOriginal) return null
        val clips = clipsToName
        val offset = clips.indexOfFirst { it.id == item.id }
        if (offset < 0) return null
        return ClipPosition(offset + 1, clips.size)
    }

    /** `(number: Int, count: Int)`, [clipPosition]'s tuple. */
    data class ClipPosition(val number: Int, val count: Int)

    /**
     * How many clips a Save Clips tap would write to the gallery — what the button announces before it is tapped, and
     * what the save announces on its way in and out. A clip the filter hides isn't saved.
     */
    val unsavedClipCount: Int get() = clipsToName.count { !it.isSaved }

    /** Speaks the zero-tricks notice, which otherwise fades itself out unheard. */
    fun announceNoTricksFound() {
        announceAfterScreenChange(ClipListAccessibility.noTricksFound)
    }

    /**
     * The analyzed asset, shared with the editor destination so it previews and exports from the same source the
     * list's thumbnails were decoded from.
     */
    val sourceAsset: URI get() = asset

    /**
     * Builds the editor's input for one list item: its window, crop rect, and follow crop plus the analyzed asset and
     * the video's scored frames. Never called for the original item, which never opens the editor.
     */
    fun editorSource(item: ClipListItem): ClipEditorSource = ClipEditorSource(
        window = item.window,
        cropRect = item.cropRect,
        followCrop = item.followCrop,
        asset = asset.toString(),
        poseFrames = poseFrames(item.personID),
        otherPoses = otherPoses(item.personID),
    )

    /**
     * What Auto follow fills a person's clip from where their own track has nothing (`FollowPose`): every frame's
     * surest pose, and the other people's tracks. None for a clip with no person.
     */
    private fun otherPoses(personID: Int?): List<List<PoseFrameResult>> {
        if (personID == null) return emptyList()
        return listOf(poseFrames) + people.filter { it.id != personID }.map { it.frames }
    }

    /**
     * The frames a clip's crop and follow path are fitted to: its own person's when it has one, every scored frame
     * otherwise.
     */
    private fun poseFrames(personID: Int?): List<PoseFrameResult> =
        personID?.let { id -> people.firstOrNull { it.id == id }?.frames } ?: poseFrames

    /**
     * Applies the editor's commit to the item with the given id: the window, crop rect, and follow crop the user left
     * the editor with replace the list entry's, so trim/crop edits commit on back-navigation (docs/UIUX.md § "Clip
     * Detail / Editor"). `isSaved` carries over only while the result still describes the video that landed: a clip
     * the user retrimmed or recropped is not the one in the gallery, so Save Clips has to export and save it again.
     * Names carry over; the window stays detection's only while the editor left it as it was. A no-op for unknown ids.
     */
    fun applyEditorResult(result: ClipEditorResult, id: UUID) {
        val index = items.indexOfFirst { it.id == id }
        if (index < 0) return
        val item = items[index]
        items = items.replacing(
            index,
            ClipListItem(
                id = id,
                window = result.window,
                cropRect = result.cropRect,
                followCrop = result.followCrop,
                isSaved = item.isSaved && describesTheSameVideo(result, item),
                personID = item.personID,
                names = item.names,
                isMe = item.isMe,
                isAutoDetected = item.isAutoDetected && isSameWindow(result.window, item.window),
                proposal = item.proposal,
                proposedFrames = item.proposedFrames,
                confidence = item.confidence,
            ),
        )
    }

    /**
     * Whether [result] would export the same video as [item]. The editor commits on every close, so opening a clip
     * only to watch it must not read as an edit. It also clamps a window that runs past the video's end when it loads,
     * which changes the window without changing what an export of it contains. That clamp uses the asset's own
     * duration, so the comparison does too; until the cards have loaded it, only an identical window matches.
     */
    private fun describesTheSameVideo(result: ClipEditorResult, item: ClipListItem): Boolean =
        isSameWindow(result.window, item.window) &&
            result.cropRect == item.cropRect && result.followCrop == item.followCrop

    /**
     * Whether the editor's [window] is [previous] as it was, allowing for the clamp to the video's end the editor
     * applies on load.
     */
    private fun isSameWindow(window: TrickWindow, previous: TrickWindow): Boolean {
        if (window == previous) return true
        val loadedAssetDuration = loadedAssetDuration ?: return false
        return window == ClipEditorViewModel.clamped(previous, loadedAssetDuration)
    }

    /**
     * Removes the clip with the given id entirely, with no restore: Name Clips' "Remove this clip". The original item
     * is never removed, since `items[0]` always stands for the source video. A no-op for unknown ids.
     *
     * A trick-model proposal not yet in the gallery is remembered as trashed, for the save to keep as a dismissed
     * window (`docs/PERSONALIZATION_DESIGN.md` §3). One already saved stays a saved clip in the library, whatever the
     * list does with it.
     */
    fun delete(id: UUID) {
        val item = items.firstOrNull { it.id == id && !it.isOriginal }
        val frames = item?.proposedFrames
        if (item != null && frames != null && exportAssetIDs[id] == null) {
            trashedProposals[id] = TrashedProposal(item.personID, frames)
        }
        items = items.filterNot { it.id == id && !it.isOriginal }
        // The id is gone from `items` for good, so nothing will ever look these up again — drop them rather than
        // leaking one entry per deleted clip for the life of the screen.
        thumbnails.remove(id)
        inFlight.remove(id)
    }

    /**
     * The "+" button's action: appends a new clip covering the first few seconds of the asset (or its full duration
     * if shorter), full-frame crop. The user trims it in the editor like any other clip; there's no separate creation
     * UI.
     */
    suspend fun addClip() {
        val duration = assetDuration() ?: defaultNewClipDuration
        val end = max(min(defaultNewClipDuration, duration), ClipEditorViewModel.minimumClipDuration)
        items = items + ClipListItem(
            window = TrickWindow(startTime = 0.0, endTime = end),
            cropRect = NormalizedRect(minX = 0f, maxX = 1f, minY = 0f, maxY = 1f),
        )
    }

    /**
     * Loads the asset's duration once per asset; concurrent callers share the single in-flight task. Main-thread
     * serialized, so the check-then-set is race-free (same pattern as [trackGeometry] below).
     */
    suspend fun assetDuration(): TimeInterval? {
        val task = durationTask ?: scope.async {
            assetReader.duration(asset)?.takeIf { it.isFinite() && it > 0 }
        }.also { durationTask = it }
        val duration = task.await()
        loadedAssetDuration = duration
        return duration
    }

    /**
     * Loads the source video track's natural size, preferred transform, and nominal frame rate once per asset;
     * concurrent callers share the single in-flight task, same as [assetDuration]. `null` when the asset has no video
     * track or its geometry can't be read. A track whose exact frame spacing can't be read carries `CMTime.invalid`,
     * which keeps the preview available: the grid derivation falls back to the nominal rate for it.
     */
    private suspend fun trackGeometry(): ClipVideoTrack? {
        val task = trackGeometryTask ?: scope.async { assetReader.videoTrack(asset) }.also { trackGeometryTask = it }
        return task.await()
    }

    /**
     * The live preview composition for one tile's framing, applied to the full (untrimmed) source track — the loop's
     * clipped range already bounds what actually loops, this only shapes the frame. Built from the same
     * `ClipExportTransform.make` the exported clip and the card's poster thumbnail both use, so the live-playing
     * tile, the poster underneath it, and the saved clip always agree on the framing. It renders the clip's moving
     * crop, timed in source time since the player runs over the untrimmed asset. `null` when the track geometry can't
     * be loaded or the crop rect is degenerate — the caller falls back to an uncomposed player rather than showing
     * nothing.
     *
     * Takes the tile's resolved geometry rather than a [ClipListItem]: the caller ([ClipCardPlayback]) already
     * resolves its target geometry away from the (possibly stale) item, and threading a whole [ClipListItem] through
     * here would tempt a caller into rereading `item` itself instead of passing the geometry it already resolved.
     */
    suspend fun videoComposition(geometry: ClipCardPlaybackGeometry): ClipExportTransform? {
        val track = trackGeometry() ?: return null
        val duration = assetReader.duration(asset) ?: return null
        val followCrop = followCrop(geometry.followCrop, geometry.window, geometry.cropRect, geometry.personID)
            ?: return null
        // The composition's own grid, so every frame it renders lands on a sample of the moving crop. A grid the
        // shared derivation rejects (no usable timing value) drops the composed preview the same way an unloadable
        // track does.
        val frameDuration = try {
            VideoFrameSampler.compositionFrameDuration(track.minFrameDuration, track.nominalFrameRate)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return null
        }
        return ClipExportTransform.make(
            followCrop = followCrop,
            cropRect = geometry.cropRect,
            span = 0.0..max(duration, 0.0),
            frameDuration = frameDuration,
            naturalSize = track.naturalSize,
            preferredTransform = track.preferredTransform,
        )
    }

    /**
     * The follow crop a clip draws: its own, or — for a clip that has none yet — Auto follow's for its window
     * (`AutoFollow.defaultCrop`), the same crop the editor opens it on. `null` when the track geometry can't be loaded
     * or the crop rect is degenerate.
     */
    suspend fun followCrop(item: ClipListItem): FollowCrop? =
        followCrop(item.followCrop, item.window, item.cropRect, item.personID)

    private suspend fun followCrop(
        followCrop: FollowCrop?,
        window: TrickWindow,
        cropRect: NormalizedRect,
        personID: Int?,
    ): FollowCrop? {
        if (followCrop != null) return followCrop
        val key = AutoFollowKey(window, cropRect, personID)
        autoFollowCrops[key]?.let { return it }
        val track = trackGeometry() ?: return null
        val geometry = VideoTrackGeometry(track.naturalSize, track.preferredTransform)
        val crop = geometry.displayedCropRect(cropRect) ?: return null
        val fitted = autoFollow.defaultCrop(
            poseFrames = followPose(personID, geometry.displayedSize),
            window = window,
            cropRect = crop,
            videoSize = geometry.displayedSize,
        )
        autoFollowCrops[key] = fitted
        return fitted
    }

    /**
     * The pose Auto follow fits a clip of [personID] to (`FollowPose`), filled once per person and frame size; every
     * scored frame for a clip with no person.
     */
    private fun followPose(personID: Int?, size: CGSize): List<PoseFrameResult> {
        if (personID == null) return poseFrames
        followPoses[personID]?.let { (cachedSize, frames) -> if (cachedSize == size) return frames }
        val frames = FollowPose.frames(
            own = poseFrames(personID),
            others = otherPoses(personID),
            renderedPixelSize = size,
        )
        followPoses[personID] = size to frames
        return frames
    }

    /**
     * The card thumbnail, loading lazily. Idempotent and safe to call from every card's effect: repeat calls for an
     * unchanged item return the cached image, and concurrent calls for the same item share one decode instead of
     * seeking the same frame twice. The cache is keyed by the item's id *and* the fields the decoded frame depends on,
     * so a call for the same id but a since-edited window/cropRect/followCrop always re-decodes — including when it
     * races a still-in-flight decode for the pre-edit item, which it never joins. A cancelled caller never cancels the
     * shared decode — the decode runs to completion and the result is cached, so a card that scrolls off-screen and
     * back within the decode window gets its thumbnail from the re-fired effect instead of a discarded,
     * already-paid-for decode. (Lingering decodes are intentional: the decode is not cancellable, so cancelling the
     * shared task cannot save the expensive work — it can only throw the result away from under another waiter.)
     */
    suspend fun thumbnail(item: ClipListItem): Bitmap? {
        val key = ThumbnailCacheKey(item)
        thumbnails[item.id]?.let { cached -> if (cached.key == key) return cached.image }
        inFlight[item.id]?.let { running -> if (running.key == key) return running.task.await() }
        val task = scope.async {
            val followCrop = followCrop(item)
            loader.thumbnail(item, followCrop, asset)
        }
        inFlight[item.id] = InFlightThumbnail(key, task)
        val image = task.await()
        // Only clear the slot if it's still ours: a newer request for the same id may have already raced past the
        // checks above and installed its own in-flight decode, which this stale completion must not clobber.
        if (inFlight[item.id]?.key == key) {
            inFlight.remove(item.id)
        }
        if (image != null) {
            thumbnails[item.id] = CachedThumbnail(key, image)
        }
        return image
    }

    /**
     * The thumbnail already decoded for [item] as it stands, without waiting: what a card shows from its first frame,
     * so a page pushed from its tile doesn't flash a placeholder before its own [thumbnail] returns. `null` before any
     * decode, and after an edit the cached one predates.
     */
    fun cachedThumbnail(item: ClipListItem): Bitmap? {
        val cached = thumbnails[item.id] ?: return null
        if (cached.key != ThumbnailCacheKey(item)) return null
        return cached.image
    }

    /**
     * The "Save Clips" action: exports and saves every clip shown ([clipsToName]) that has not already landed in the
     * gallery. Returns `true` when the screen should pop to Home; `false` when a clip failed, in which case
     * [saveFailureMessage] is set and the screen stays up so Save Clips can be retried.
     *
     * Each clip is marked `isSaved` the moment its gallery write returns, and the loop skips the ones already marked.
     * That is what makes the retry above safe: a clip that fails deterministically would otherwise cost the user one
     * extra copy of every healthy clip per attempt, and a gallery asset the app wrote is not something the app can
     * take back.
     */
    suspend fun save(): Boolean {
        if (isSaving) return false
        isSaving = true
        try {
            return writeToPhotosAndLibrary()
        } finally {
            isSaving = false
        }
    }

    /** `save()`'s work, for a caller that already holds [isSaving]. */
    private suspend fun writeToPhotosAndLibrary(): Boolean {
        val directory = makeDirectory()
        directory.parentFile?.let { sweepStaleExportDirectories(it, directory) }
        directory.mkdirs()
        try {
            // A draft's take, when it is kept, goes to the gallery before any clip: the clips name it as their source
            // from the first.
            if (!saveOriginalIfKept(directory)) return false

            // Read once for the whole run rather than per clip: every clip in one Save Clips tap saves to the same
            // destination, and a setting change mid-save shouldn't split a run across two albums.
            val albumTitle = settingsProvider().albumDestination
            val clipCount = unsavedClipCount
            // A run with no clip to write has no work to announce.
            if (clipCount > 0) {
                announce(ClipListAccessibility.saveStarting(clipCount))
            }
            val failures = mutableListOf<String>()
            for (item in clipsToName.filter { !it.isSaved }) {
                try {
                    val spec = ClipSpec(window = item.window, cropRect = item.cropRect, followCrop = followCrop(item))
                    val fileURL = exportClip(spec, asset, directory) { }
                    exportAssetIDs[item.id] = saveToPhotos(fileURL, albumTitle)
                    if (draft != null && lockedSourceAssetID == null) lockedSourceAssetID = sourceAssetID
                    markSaved(item.id)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // Numbered by card, not by run: a retry skips the clips already saved, and the number has to lead
                    // a listener back to the card that failed.
                    val position = clipPosition(item)
                    failures.add(
                        ClipListAccessibility.saveFailure(
                            clipNumber = position?.number ?: 0,
                            clipCount = position?.count ?: 0,
                            reason = reason(e),
                        ),
                    )
                }
            }
            // A partial failure records what did land, so a clip in the gallery is never missing from the Profile.
            storePoses()
            val earned = recordLibrary()
            if (failures.isNotEmpty()) {
                saveFailureMessage = failures.joinToString("\n")
                return false
            }
            draft?.let { it.store.finish(it.draft.id) }

            if (clipCount > 0) {
                var message = ClipListAccessibility.saveFinished(clipCount)
                if (earned.isNotEmpty()) {
                    message += ". " + ProfileAccessibility.earnedAnnouncement(earned)
                }
                announceAfterScreenChange(message)
            }
            return true
        } finally {
            directory.deleteRecursively()
        }
    }

    /**
     * Keeps the pose of each person with a clip in the gallery. Runs before the library records them, so a clip never
     * names a pose that isn't there yet.
     */
    private suspend fun storePoses() {
        val duration = assetDuration() ?: sourceDuration
        val owners = items.filter { it.isSaved && exportAssetIDs[it.id] != null }.map { it.personID }.toSet()
        for (owner in owners) {
            if (storedPoseIDs.containsKey(owner)) continue
            val poseID = storePose(framesToKeep(owner), duration)
            if (poseID != null) storedPoseIDs[owner] = poseID else storedPoseIDs.remove(owner)
        }
    }

    /**
     * The frames kept for a person's clips. Following everyone, a clip with no person, one added by hand, keeps none:
     * `poseFrames` then mixes whoever the model was surest of in each frame, and only the people who own a clip are
     * stored (`docs/MULTI_PERSON.md`).
     */
    private fun framesToKeep(personID: Int?): List<PoseFrameResult> {
        if (personID == null) return if (people.isEmpty()) poseFrames else emptyList()
        return people.firstOrNull { it.id == personID }?.frames ?: emptyList()
    }

    private val sourceDuration: TimeInterval get() = loadedAssetDuration ?: items[0].window.endTime

    /**
     * Writes every clip in the gallery into the clip library with the names it has now: a name given between a partial
     * failure and the retry reaches the library too.
     */
    private fun recordLibrary(): List<EarnedAchievement> {
        val saved = items.mapNotNull { item ->
            val exportAssetID = exportAssetIDs[item.id]
            if (item.isOriginal || !item.isSaved || exportAssetID == null) return@mapNotNull null
            LibrarySave.Clip(
                id = item.id,
                window = item.window,
                exportAssetID = exportAssetID,
                names = item.names,
                isMe = item.isMe,
                isAutoDetected = item.isAutoDetected,
                proposal = item.proposal,
                poseID = storedPoseIDs[item.personID],
                embedding = embedding(item),
            )
        }
        if (saved.isEmpty()) return emptyList()
        val runs = LinkedHashMap<String, WindowEmbeddings>()
        for ((owner, poseID) in storedPoseIDs) {
            val run = windowEmbeddings.firstOrNull { it.personID == owner }
            if (run != null) runs[poseID] = run else runs.remove(poseID)
        }
        return recordSaved(
            LibrarySave(
                sourceAssetID = sourceAssetID,
                sourceDuration = sourceDuration,
                clips = saved,
                dismissedWindows = dismissedWindows(),
                runs = runs,
                sourceRecordedAt = draft?.draft?.recordedAt,
            ),
        )
    }

    /**
     * The trashed proposals the library keeps: each on a person whose pose it stores, and none while Settings' Learn
     * from my clips is off (`docs/PERSONALIZATION_DESIGN.md` §3, §8). Backing out of the screen saves nothing, so it
     * keeps nothing either.
     */
    private fun dismissedWindows(): List<DismissedWindow> {
        if (!settingsProvider().learnsFromClips) return emptyList()
        return trashedProposals.values
            .mapNotNull { trashed ->
                storedPoseIDs[trashed.personID]?.let {
                    DismissedWindow(
                        sourceAssetID = sourceAssetID,
                        poseID = it,
                        startFrame = trashed.frames.first,
                        endFrame = trashed.frames.last + 1,
                    )
                }
            }
            .sortedWith(compareBy<DismissedWindow>({ it.poseID }, { it.startFrame }, { it.endFrame }))
    }

    /**
     * The clip library's source for this video's clips: the video's own identifier, or, for a draft, the one its
     * clips were first saved under, the kept original's gallery identifier or the draft's own
     * (`Draft.sourceAssetID`).
     */
    private val sourceAssetID: String get() = lockedSourceAssetID ?: originalAssetID ?: assetIdentifier

    /**
     * Saves a draft's take to the gallery when the Original tile is on Keep and it isn't there yet. `false` when it
     * failed, with [saveFailureMessage] set: nothing else is saved, so a retry starts from the take again.
     *
     * The gallery is handed a copy of the take in the run's scratch [directory], the temporary directory every other
     * file the app saves to the gallery comes from, never the draft's own file (on iOS, PhotoKit refused a save
     * straight from the draft's folder in Application Support). The run's cleanup removes it however the save ends.
     */
    private suspend fun saveOriginalIfKept(directory: File): Boolean {
        val draft = draft ?: return true
        if (!savesOriginal) return true
        val url = draft.store.videoURL(draft.draft.id) ?: return true
        try {
            val copy = copyOfTake(url, directory)
            val identifier = saveOriginal(copy, draft.draft.recordedAt)
            originalAssetID = identifier
            lockedSourceAssetID = identifier
            writeDraft(items)
            draft.store.archivePose(draft.draft.id, identifier)
            return true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            saveFailureMessage = ClipListAccessibility.originalSaveFailure(reason(e))
            return false
        }
    }

    /** Records that one clip's video is now in the gallery. Resolved by id rather than through the loop's own copy. */
    private fun markSaved(id: UUID) {
        val index = items.indexOfFirst { it.id == id }
        if (index < 0) return
        items = items.replacing(index, items[index].copy(isSaved = true))
    }

    // Naming

    /*
     * What Name Clips writes (`docs/UIUX.md` § "Name Clips", `docs/PROFILE_DESIGN.md` §4): names on the items
     * themselves, so an editor commit or a page change keeps every name given so far.
     */

    /**
     * The clips the grid shows, Name Clips pages through and Save Clips saves: every derived clip the filter lets
     * through ([ClipFilter.admits]), in order.
     */
    val clipsToName: List<ClipListItem>
        get() {
            val shown = filter
            return allClips.filter { shown.admits(it, torsoColors[it.id]) }
        }

    /** Every derived clip, in order, whether the filter shows it or not. */
    val allClips: List<ClipListItem> get() = items.filter { !it.isOriginal }

    /**
     * Whether the video has pose analysis to contribute. A video reached by "Clip it" has none, so its clips can be
     * named but are never contributed.
     */
    val hasPose: Boolean get() = poseFrames.isNotEmpty()

    /**
     * The names already given on this video, each once, in the order first given — the first suggestions, since a
     * session is mostly repeats of a few tricks. A clip the filter hides is still the video's, so its names count.
     */
    val namesUsedOnVideo: List<String>
        get() {
            val seen = mutableSetOf<String>()
            return allClips.flatMap { it.names }.map { it.name }.filter { seen.add(TrickVocabulary.normalized(it)) }
        }

    /**
     * A clip's embedding, from its own person's run over its window as it stands now. `null` for a clip with no such
     * run: the heuristic proposed, or following everyone it was added by hand.
     */
    fun embedding(item: ClipListItem): ClipEmbedding? =
        windowEmbeddings.firstOrNull { it.personID == item.personID }?.clipEmbedding(item.window)

    /** What a clip's suggestions lead with, and the user's recent names after. */
    fun suggestions(item: ClipListItem): PersonalSuggestions =
        rankNames(embedding(item), item.proposal, namesUsedOnVideo, item.names).withRecent(recentNames())

    /** Adds a trick name to a clip, trimmed; a blank name, or one the clip already has in any case, changes nothing. */
    fun addName(name: String, origin: LabelOrigin, id: UUID) {
        val index = items.indexOfFirst { it.id == id }
        if (index < 0) return
        val names = items[index].names.toMutableList()
        if (!names.addName(name, origin)) return
        items = items.replacing(index, items[index].copy(names = names))
    }

    /** Removes a name. */
    fun removeName(name: ClipName, id: UUID) {
        val index = items.indexOfFirst { it.id == id }
        if (index < 0) return
        items = items.replacing(index, items[index].copy(names = items[index].names.filter { it != name }))
    }

    /** "Did you mean": puts the vocabulary's spelling in the typed name's place, as a pick. */
    fun replaceName(name: ClipName, canonical: String, id: UUID) {
        val index = items.indexOfFirst { it.id == id }
        if (index < 0) return
        val names = items[index].names.toMutableList()
        if (!names.replaceName(name, canonical)) return
        items = items.replacing(index, items[index].copy(names = names))
    }

    /**
     * Who is in a clip. A change on a person's first clip carries to that person's later clips that still read the way
     * the first one did, so one choice covers a take while any clip set apart keeps its own. Shown or hidden by the
     * filter alike: a hidden clip comes back when the filter is cleared and is saved with the rest.
     */
    fun setIsMe(isMe: Boolean, id: UUID) {
        val index = items.indexOfFirst { it.id == id }
        if (index < 0) return
        val item = items[index]
        val samePerson = allClips.filter { it.personID == item.personID }
        if (samePerson.firstOrNull()?.id == id) {
            for (other in samePerson.drop(1)) {
                if (other.isMe != item.isMe) continue
                val otherIndex = items.indexOfFirst { it.id == other.id }
                if (otherIndex >= 0) items = items.replacing(otherIndex, items[otherIndex].copy(isMe = isMe))
            }
        }
        items = items.replacing(index, items[index].copy(isMe = isMe))
    }

    /**
     * The contribution the saved, named clips make — none while Settings' Contribute named clips is off, or for a
     * video with no pose analysis.
     */
    fun contributionPlan(): ContributionPlan = contributionPlan(settingsProvider().contributesClips)

    /**
     * The contribution the saved, named clips would make with Contribute named clips [contributing]: what the save
     * that offers contributing shows before the switch is on.
     */
    private fun contributionPlan(contributing: Boolean): ContributionPlan {
        val contributes = contributing && hasPose
        return ContributionPlan(
            items = if (contributes) {
                items.filter { !it.isOriginal && it.isSaved && it.names.isNotEmpty() }
            } else {
                emptyList()
            },
            videoID = VideoIdentity.videoID(sourceAssetID),
            duration = loadedAssetDuration ?: items.firstOrNull()?.window?.endTime ?: 0.0,
            poseFrames = { poseFrames(it) },
        )
    }

    // Filters

    /*
     * Clip List's filters (`docs/UIUX.md` § "Clip List", [ClipFilter]): the confidence [filter] holds, and the shirt
     * colour, read from clips the user picks or picked by hand.
     */

    /** The clips the filters can hide: the ones detection proposed. A clip added by hand is always shown. */
    val filterableClips: List<ClipListItem> get() = allClips.filter { it.confidence != null }

    /** How many of [filterableClips] have had their person's top read. */
    val readTorsoColorCount: Int get() = filterableClips.count { torsoColors[it.id] != null }

    /**
     * Reads the top of every clip the filters can hide that hasn't been read, one at a time, the clips the confidence
     * filter shows first, until none is left or the calling coroutine is cancelled. The filter sheet runs it for as
     * long as it is up; a reading that lands after the coroutine was cancelled is dropped, so none lands once the sheet
     * has gone.
     */
    suspend fun readTorsoColors() {
        while (currentCoroutineContext().isActive) {
            val item = nextClipToRead() ?: return
            val reading = torsoColorReading(item)
            if (!currentCoroutineContext().isActive) return
            record(reading, item.id)
        }
    }

    /** The next clip [readTorsoColors] reads. */
    private fun nextClipToRead(): ClipListItem? {
        val unread = filterableClips.filter { torsoColors[it.id] == null }
        return unread.firstOrNull { (it.confidence ?: 0f) >= filter.minimumConfidence } ?: unread.firstOrNull()
    }

    /**
     * Reads one clip's top: over its window, in its own person's frames — every scored frame for a clip with no person
     * — from the moments `TorsoSample.picks` chooses.
     */
    private suspend fun torsoColorReading(item: ClipListItem): TorsoColorReading {
        val samples = TorsoSample.picks(poseFrames(item.personID), item.window)
        if (samples.isEmpty()) return TorsoColorReading(color = null)
        return TorsoColorReading(color = readTorsoColor(samples, sourceAsset))
    }

    /** Keeps a reading, unless its clip was removed while it was read. */
    private fun record(reading: TorsoColorReading, id: UUID) {
        if (items.none { it.id == id }) return
        torsoColors = torsoColors + (id to reading)
    }

    /** Whether the shirt colour was read from the clip with the given id. */
    fun isShirtColorSource(id: UUID): Boolean = filter.shirtColor?.sourceClipIDs?.contains(id) ?: false

    /**
     * Picks a clip as one of the user's, or takes it back: the shirt colour becomes the one read from every clip
     * picked (`ShirtColorMatch.readFrom`), and none once the last is taken back. A clip not read yet is read first;
     * one whose top can't be read changes nothing, and nothing changes if the calling coroutine is cancelled while it
     * is read. A colour picked by hand gives way to the first clip picked.
     */
    suspend fun toggleShirtColorSource(item: ClipListItem) {
        if (isShirtColorSource(item.id)) {
            setShirtColorSources((filter.shirtColor?.sourceClipIDs ?: emptySet()) - item.id)
            return
        }
        if (torsoColors[item.id] == null) {
            val reading = torsoColorReading(item)
            if (!currentCoroutineContext().isActive) return
            record(reading, item.id)
        }
        if (torsoColors[item.id]?.color == null) return
        setShirtColorSources((filter.shirtColor?.sourceClipIDs ?: emptySet()) + item.id)
    }

    private fun setShirtColorSources(ids: Set<UUID>) {
        val colors = LinkedHashMap<UUID, LabColor>()
        for (id in ids) torsoColors[id]?.color?.let { colors[id] = it }
        filter = filter.copy(shirtColor = ShirtColorMatch.readFrom(colors))
    }

    /**
     * The shirt colour picked by hand in the colour picker, which was showing [shown]. A colour within a round trip
     * through the picker of [shown] is that colour coming back rather than a new pick: it leaves the shirt colour, and
     * the clips it was read from, as they are.
     */
    fun pickShirtColor(color: Color, shown: Color) {
        val picked = LabColor(color) ?: return
        val shownColor = LabColor(shown)
        if (shownColor != null && shownColor.distance(picked) < pickerRoundTrip) return
        filter = filter.copy(shirtColor = ShirtColorMatch.picked(picked))
    }

    fun clearShirtColor() {
        filter = filter.copy(shirtColor = null)
    }

    fun clearFilter() {
        filter = ClipFilter()
    }

    // Save Clips

    /**
     * Clip List's and Name Clips' "Save Clips": the save, then whether the contribution sheet comes before Home. When
     * Settings' Contribute named clips is on, a saved clip of the user has a name and the farm can take it, the sheet
     * asks if this account hasn't agreed yet; once it has, the clips go to the outbox and Home doesn't wait for their
     * upload. A save with only clips of someone else has nothing to send, so it asks nothing.
     *
     * With the switch off, the first save whose clips could be sent, by an account that hasn't agreed, offers
     * contributing (`ContributionInvitation`): the sheet opens on "Help improve Turnip?". Offered once, so every later
     * save goes straight to Home.
     */
    suspend fun saveClips(account: FarmAccount, outbox: ContributionOutbox): SaveClipsOutcome {
        // Held until the outcome is known, not only while clips are written: the offer reads the storefront
        // afterwards, and a tap or Back landing then could use the offer up unshown.
        if (isSaving) return SaveClipsOutcome.Failed
        isSaving = true
        try {
            if (!writeToPhotosAndLibrary()) return SaveClipsOutcome.Failed
            if (!account.isAvailable) return SaveClipsOutcome.Finished
            if (!settingsProvider().contributesClips) return offerOutcome(account)
            val plan = contributionPlan()
            if (!plan.hasReadyClips) return SaveClipsOutcome.Finished
            if (!account.credentials.hasConsented) return SaveClipsOutcome.AsksToContribute(plan)
            plan.source?.let { outbox.enqueue(it) }
            return SaveClipsOutcome.Finished
        } finally {
            isSaving = false
        }
    }

    /**
     * A save with Contribute named clips off: the offer, when its clips could be sent, the account hasn't agreed, and
     * contributing hasn't been offered before.
     */
    private suspend fun offerOutcome(account: FarmAccount): SaveClipsOutcome {
        val plan = contributionPlan(contributing = true)
        if (plan.source == null || account.credentials.hasConsented || !offerContributing()) {
            return SaveClipsOutcome.Finished
        }
        return SaveClipsOutcome.InvitesToContribute(plan)
    }

    // Drafts

    /*
     * A clip list over a draft ([ClipListDraft], `docs/UIUX.md` § "Drafts"): the Original tile's Keep/Discard, and the
     * draft written as the list changes it.
     */

    /** Whether the list works on a draft, and shows the Original tile. */
    val isDraft: Boolean get() = draft != null

    /**
     * Whether Keep/Discard can still change: not once Save Clips has saved the original or any clip, since that named
     * the take's source in the clip library.
     */
    val canChangeKeepsOriginal: Boolean get() = isDraft && originalAssetID == null && lockedSourceAssetID == null

    /**
     * Whether Save Clips saves a draft's take too: the Original tile is on Keep and the take isn't in the gallery yet.
     */
    val savesOriginal: Boolean get() = keepsOriginal && originalAssetID == null

    /** The Original tile's tap. */
    fun toggleKeepsOriginal() {
        if (!canChangeKeepsOriginal) return
        keepsOriginal = !keepsOriginal
        writeDraft(items)
    }

    /**
     * Writes the draft as the list changes it, starting with the clips it opened on and the analysis they were cut
     * from, so a kill at any point reopens the draft as it was left. Every later change of [items] writes it from the
     * property's setter.
     */
    private fun startWritingDraft() {
        val draft = draft ?: return
        draft.analysis?.let { draft.store.saveAnalysis(it, draft.draft.id) }
        writeDraft(items)
    }

    private fun writeDraft(items: List<ClipListItem>) {
        val draft = draft ?: return
        draft.store.update(draft.draft.id) { stored ->
            stored.copy(
                clips = items.filter { !it.isOriginal },
                keepsOriginal = keepsOriginal,
                originalAssetID = originalAssetID,
                sourceAssetID = lockedSourceAssetID,
                exportAssetIDs = exportAssetIDs.toMap(),
            )
        }
    }

    companion object {
        private const val defaultNewClipDuration: TimeInterval = 3.0

        /**
         * How far a colour can move on its way through the colour picker and back, in `LabColor.distance`: the picker
         * holds 8-bit sRGB.
         */
        private const val pickerRoundTrip: Float = 1f

        /**
         * The take copied into [directory] under its own name, which the gallery keeps as the asset's original
         * filename. A take no longer on disk fails as `ClipPhotosSaver` reports one.
         */
        private fun copyOfTake(url: File, directory: File): File {
            if (!url.exists()) {
                throw ClipSaveError.PhotosSaveFailed(
                    reason = ClipPhotosSaveError.MissingInputFile(url).localizedDescription,
                )
            }
            val copy = directory.resolve(url.name)
            try {
                url.copyTo(copy)
            } catch (e: Exception) {
                throw ClipSaveError.PhotosSaveFailed(reason = e.localizedDescription)
            }
            return copy
        }

        /**
         * The failure message for one clip. Adapters throw [ClipSaveError] to get the failed step named; anything else
         * falls back to its localized description.
         */
        private fun reason(error: Throwable): String = when (error) {
            is ClipSaveError.ExportFailed -> "Export failed — ${error.reason}"
            is ClipSaveError.PhotosSaveFailed -> "Couldn't save to your gallery — ${error.reason}"
            else -> error.localizedDescription
        }
    }
}

/** The list with the element at [index] replaced: Swift's `items[index] = …` on a value array. */
private fun <T> List<T>.replacing(index: Int, element: T): List<T> = toMutableList().also { it[index] = element }
