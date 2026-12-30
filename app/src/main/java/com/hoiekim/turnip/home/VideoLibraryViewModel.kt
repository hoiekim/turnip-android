package com.hoiekim.turnip.home

import androidx.annotation.CheckResult
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.hoiekim.turnip.drafts.Draft
import com.hoiekim.turnip.drafts.DraftAnalysis
import com.hoiekim.turnip.drafts.DraftStore
import com.hoiekim.turnip.foundation.CGSize
import com.hoiekim.turnip.media.AVURLAsset
import com.hoiekim.turnip.media.SelectedVideo
import com.hoiekim.turnip.photos.MediaAsset
import com.hoiekim.turnip.photos.MediaAssetCollection
import com.hoiekim.turnip.photos.MediaFetchOptions
import com.hoiekim.turnip.photos.MediaFetchResult
import com.hoiekim.turnip.photos.MediaSortDescriptor
import com.hoiekim.turnip.photos.PhotoAssetDeleter
import com.hoiekim.turnip.photos.PhotoLibrary
import com.hoiekim.turnip.photos.PhotoLibraryAccessLevel
import com.hoiekim.turnip.photos.PhotoLibraryAuthorization
import com.hoiekim.turnip.photos.PhotoLibraryChange
import com.hoiekim.turnip.photos.PhotoLibraryError
import com.hoiekim.turnip.processing.BrowseSwipe
import com.hoiekim.turnip.processing.DetectedClips
import com.hoiekim.turnip.processing.PartialPoseFrames
import com.hoiekim.turnip.processing.VideoTrashOutcome
import com.hoiekim.turnip.spinach.SpinachResolutionProgress
import com.hoiekim.turnip.spinach.SpinachSession
import com.hoiekim.turnip.spinach.SpinachSourceClip
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.Collator

/**
 * Backs Home: media-library authorization, the video list, and turning a tapped tile into a [SelectedVideo]
 * pushed onto the navigation path. Main thread only; [close] does what the iOS `deinit` does.
 *
 * `authorization` overrides the real library read when non-nil — the screenshot harness's denied-state screen
 * needs a filter button wired to a real `VideoLibraryViewModel`, but reading the device's actual, un-prompted
 * permission state would make that harness non-deterministic. Same seam shape as [library] and [resolver].
 * `drafts` defaults to `DraftStore.shared`, read on first use rather than at construction, so a model built
 * without one never touches app storage until a draft is involved.
 */
class VideoLibraryViewModel(
    private val library: PhotoLibrary = PhotoLibrary.shared,
    private val resolver: PhotoVideoResolver = PhotoVideoResolver(),
    authorization: PhotoLibraryAuthorization? = null,
    drafts: DraftStore? = null,
    /**
     * Deletes the videos with these [MediaAsset.localIdentifier]s from the library, which asks first. Injected so
     * tests needn't reach the library.
     */
    private val deleteVideos: suspend (assetIdentifiers: List<String>) -> Unit = {
        PhotoAssetDeleter().delete(it)
    },
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
    /** The grid's thumbnails. Injected so the Play listing's screenshots can seed them without a media library. */
    val thumbnails: ThumbnailLoader = ThumbnailLoader(),
) {
    /**
     * A tile tap in progress. [downloadProgress] is nil until the library reports the first download progress
     * callback — local videos resolve without ever setting it — and returns to nil when the composition-export
     * phase starts, so both progress surfaces fall back to their indeterminate "Preparing video…" state for a
     * phase that isn't a download. The phase is monotonic: once [ResolutionProgress.Exporting] has landed,
     * [isExporting] stays set and later [ResolutionProgress.Downloading] events are dropped (see [apply]).
     */
    data class Resolution(
        val assetIdentifier: String,
        val downloadProgress: Double?,
        /**
         * Set once the composition-export phase starts. Guards against a downloading event arriving *after*
         * exporting: the library can report download progress for the export request itself — the same request
         * options carry their progress handler into `requestExportSession` — and the per-event hop to the main
         * thread has no ordering guarantee, so without this the banner could flip back to "Downloading…" for the
         * rest of the export.
         */
        val isExporting: Boolean = false,
    ) {
        /**
         * This resolution with one progress event applied (Swift's `mutating func apply`), keeping the phase
         * monotonic: exporting maps to nil — the determinate download bar must not linger at 100% through the
         * composition export — and wins over any downloading tick that arrives later, whichever order the hops
         * land in. Nil is the state both progress surfaces already render as indeterminate "Preparing video…".
         */
        @CheckResult
        fun apply(progress: ResolutionProgress): Resolution = when (progress) {
            ResolutionProgress.Exporting -> copy(isExporting = true, downloadProgress = null)
            is ResolutionProgress.Downloading -> if (!isExporting) copy(downloadProgress = progress.value) else this
        }

        /** Swift's static members on `Resolution` (`preparingTitle`, in `ResolutionProgressContent.kt`). */
        companion object
    }

    var authorization: PhotoLibraryAuthorization by mutableStateOf(
        authorization ?: PhotoLibraryAuthorization(library.authorizationStatus(PhotoLibraryAccessLevel.readWrite)),
    )
        private set

    /** The active gallery filter. Read by [reload] to build the fetch, and by the filter button to check a row. */
    var filter: GalleryFilter by mutableStateOf(GalleryFilter.All)
        private set

    /**
     * Albums, for the filter menu's Album submenu. Re-fetched on every [reload] (an album *list* fetch, cheap
     * relative to a video fetch) rather than once and cached, so an album created or deleted elsewhere is never
     * stuck stale for the rest of the session — no library change observer is wired to it separately
     * ([observeLibraryChanges] only watches [fetchResult]).
     */
    var albums: List<MediaAssetCollection> by mutableStateOf(emptyList())
        private set

    /**
     * Newest first. The loaded prefix of [fetchResult], grown a page at a time as the user scrolls
     * ([tileAppeared]). Assets are lightweight values; the expensive part (thumbnails) is loaded lazily per
     * visible tile and prefetched around it by [thumbnails].
     */
    var videos: List<MediaAsset> by mutableStateOf(emptyList())
        private set

    /**
     * False until the first fetch has run. Authorization resolves synchronously at construction, so an
     * already-authorized cold launch would otherwise render the "no videos" empty state for one frame before
     * [reload] has looked.
     */
    var hasLoaded: Boolean by mutableStateOf(false)
        private set

    var resolution: Resolution? by mutableStateOf(null)
        private set

    var errorMessage: String? by mutableStateOf(null)

    private var galleryModeState: GalleryMode by mutableStateOf(GalleryMode.turnip)

    /** Active mode in the Gallery tab: Turnip (single-video clip creation) or Spinach (multi-video patching). */
    val galleryMode: GalleryMode
        get() = galleryModeState

    /** Ordered asset identifiers selected in Spinach mode, preserving tap order for the patched sequence. */
    var selectedSpinachIdentifiers: List<String> by mutableStateOf(emptyList())
        private set

    /** Non-null while selected Spinach videos are resolving from the library. */
    var spinachResolution: SpinachResolutionProgress? by mutableStateOf(null)
        private set

    /** Active resolved Spinach editing session presented over Home. */
    var spinachSession: SpinachSession? by mutableStateOf(null)
        private set

    private var pathState: List<SelectedVideo> by mutableStateOf(emptyList())

    /**
     * Navigation path of picked videos. A [SelectedVideo]'s lifetime here *is* its temp export's lifetime:
     * [select] resolves the tapped tile (possibly writing a composition export into the temporary directory), and
     * when the element leaves the path the file must not linger — browsing back out without running an analysis
     * is the dominant path, not an edge case.
     */
    var path: List<SelectedVideo>
        get() = pathState
        set(value) {
            val oldValue = pathState
            pathState = value
            for (video in oldValue) {
                if (video in value) continue
                // Ordinary library videos are content URIs and this is a no-op for them
                // (`deleteTemporaryExport` discriminates on the temporary directory); exports are deleted the
                // moment nothing references them anymore.
                PhotoVideoResolver.deleteTemporaryExport(video.asset.url)
                // A draft's take stays in the app's storage: it goes once the draft is finished.
                val draftID = video.draftID
                if (draftID != null && value.none { it.draftID == draftID }) {
                    this.drafts.close(draftID)
                }
            }
            for (video in value) {
                if (video in oldValue) continue
                video.draftID?.let { this.drafts.open(it) }
            }
        }

    /**
     * Whether Home is showing (or about to show) its expanded destination — [path] non-empty once a video has
     * resolved, [resolution] non-nil from the moment a tap/browse starts resolving one, or a Spinach patch session /
     * resolution is active. `RootTabView` reads this to gate the page pager and floating tab bar.
     */
    val isPresentingDestination: Boolean
        get() = path.isNotEmpty() || resolution != null || spinachSession != null || spinachResolution != null

    /** Whether Spinach mode currently has one or more selected videos, replacing the floating tab bar. */
    val hasSpinachSelection: Boolean
        get() = galleryMode == GalleryMode.spinach && selectedSpinachIdentifiers.isNotEmpty()

    /** Spinach patching requires at least two selected videos to stitch together. */
    val canStartSpinachPatch: Boolean
        get() = selectedSpinachIdentifiers.size >= 2 && spinachResolution == null

    /**
     * Pose frames the camera scored for takes it did not cover end to end, newest last, keyed by asset. Every
     * resolution looks here, so a take backed out of Processing unanalyzed and opened again later — from its tile,
     * or swiped to — still analyzes only what live inference missed. Packed to a temporary scratch file for this
     * session only, like the thumbnails: the file goes with its partial's store, and is swept at launch
     * (docs/PRIVACY.md). Bounded, because a take whose tile is never opened again is never removed.
     */
    private val partialPoses = mutableListOf<Pair<String, PartialPoseFrames>>()

    /** The camera's takes not in the library, which open on the same cover a tapped tile does. */
    val drafts: DraftStore by lazy { drafts ?: DraftStore.shared }

    private var fetchResult: MediaFetchResult? = null
    private var changeForwarder: PhotoLibraryChangeForwarder? = null
    private var resolveTask: Job? = null
    private var spinachResolveTask: Job? = null

    /** What the iOS `deinit` does: stops observing the library, and ends this model's work. */
    fun close() {
        changeForwarder?.let { library.unregisterChangeObserver(it) }
        changeForwarder = null
        scope.cancel()
    }

    // MARK: - Authorization + loading

    /**
     * Prompts for access on first launch, then loads the grid. Safe to call again — a second call after a prompt
     * just reloads.
     *
     * Read/write rather than a read-only level, as on iOS: Home enumerates the library and deletes from it
     * (behind the system's confirmation).
     */
    suspend fun start() {
        if (authorization == PhotoLibraryAuthorization.NotDetermined) {
            val status = library.requestAuthorization(PhotoLibraryAccessLevel.readWrite)
            authorization = PhotoLibraryAuthorization(status)
        }
        reload()
    }

    fun reload() {
        try {
            if (!authorization.canReadLibrary) {
                fetchResult = null
                replaceVideos(emptyList())
                return
            }
            val filter = filter
            val options = MediaFetchOptions(
                sortDescriptors = MediaSortDescriptor.creationDate(ascending = false),
                predicate = filter.predicate,
            )
            val result = if (filter is GalleryFilter.Album) {
                library.fetchAssets(filter.value, options)
            } else {
                library.fetchAssets(options)
            }
            fetchResult = result
            replaceVideos(prefix(result, pageSize))
            observeLibraryChanges()
            loadAlbums()
        } finally {
            hasLoaded = true
        }
    }

    /**
     * Applies a new gallery filter and reloads the grid against it. A no-op if [filter] is already the requested
     * value — reselecting the current row shouldn't drop the loaded prefix and thumbnail cache for nothing.
     */
    fun selectFilter(filter: GalleryFilter) {
        if (filter == this.filter) return
        this.filter = filter
        reload()
    }

    /**
     * Albums for the filter menu's Album submenu. Not gated on `authorization.canReadLibrary` beyond [reload]'s
     * own guard — the library only ever lists what this app can already see, limited access included, the same
     * way the video fetch itself is silently scoped. Sorted here rather than by the query: the same comparison a
     * file manager uses for names, case-insensitive and numbers by value ("Clip 2" before "Clip 10").
     */
    private fun loadAlbums() {
        val collator = Collator.getInstance().apply { strength = Collator.SECONDARY }
        albums = library.fetchAssetCollections().sortedWith { left, right ->
            localizedStandardCompare(left.localizedTitle ?: "", right.localizedTitle ?: "", collator)
        }
    }

    /**
     * Limited-access affordance: the system's own picker for extending the granted subset. On Android its answer
     * can also be full access ("Allow all"), so the status is read back before the grid reloads.
     */
    fun presentLimitedLibraryPicker() {
        scope.launch {
            val status = library.presentLimitedLibraryPicker()
            // The change observer may fire too, but the picker's return is the deterministic signal.
            authorization = PhotoLibraryAuthorization(status)
            reload()
        }
    }

    /**
     * Called by the grid as each tile appears: keeps the thumbnail cache centered on the visible region and grows
     * the loaded prefix when the user nears its end.
     */
    fun tileAppeared(index: Int) {
        thumbnails.tileAppeared(index, videos)
        if (shouldLoadNextPage(index, videos.size)) {
            loadNextPage()
        }
    }

    private fun loadNextPage() {
        val fetchResult = fetchResult ?: return
        val range = pageRange(videos.size, fetchResult.count, pageSize) ?: return
        videos = videos + fetchResult.objects(range)
    }

    /**
     * Materializes exactly enough of the fetch result to reach [minimumCount] — [browseToNeighbor]'s on-demand
     * counterpart to the grid's own page-at-a-time [loadNextPage], since a browse can ask for an index the grid
     * hasn't scrolled to yet.
     */
    private fun growPrefix(minimumCount: Int) {
        val fetchResult = fetchResult ?: return
        val range = growthRange(videos.size, fetchResult.count, minimumCount) ?: return
        videos = videos + fetchResult.objects(range)
    }

    private fun observeLibraryChanges() {
        if (changeForwarder != null) return
        val forwarder = PhotoLibraryChangeForwarder { change ->
            scope.launch { apply(change) }
        }
        library.register(forwarder)
        changeForwarder = forwarder
    }

    /** What a library change means for the grid, as plain values: the part of [apply] that can be pinned. */
    data class LibraryChangeUpdate(
        /** How much of the updated fetch result to materialize. */
        val prefixCount: Int,
        /** Which thumbnails to re-request. */
        val invalidatedIdentifiers: Set<String>,
    )

    /**
     * Re-materializes the loaded prefix against the post-change fetch result. That is O(loaded prefix), not
     * O(library): the prefix is bounded by how far the user has scrolled.
     */
    private fun apply(change: PhotoLibraryChange) {
        val fetchResult = fetchResult ?: return
        val details = change.changeDetails(fetchResult) ?: return
        val updated = details.fetchResultAfterChanges
        this.fetchResult = updated
        val update = libraryChangeUpdate(
            loadedCount = videos.size,
            hasIncrementalChanges = details.hasIncrementalChanges,
            changedIdentifiers = { details.changedObjects.map { it.localIdentifier } },
        )
        videos = prefix(updated, update.prefixCount)
        // Not `replaceVideos`: dropping the whole thumbnail cache on a content-only change — a favorite toggle,
        // an edit — would leave it empty until a tile next appears, and no tile appears while the user is
        // stationary.
        thumbnails.replaceAssets(videos, update.invalidatedIdentifiers)
    }

    /** The grid's videos, the thumbnail cache dropped with them. Public so tests can load a grid without a library. */
    fun replaceVideos(assets: List<MediaAsset>) {
        videos = assets
        thumbnails.reset()
    }

    // MARK: - Selection

    fun isResolving(asset: MediaAsset): Boolean = resolution?.assetIdentifier == asset.localIdentifier

    /**
     * Download progress for [asset], or nil if it isn't the one being resolved, hasn't started downloading, or has
     * moved past the download into the composition-export phase.
     */
    fun downloadProgress(asset: MediaAsset): Double? = if (isResolving(asset)) resolution?.downloadProgress else null

    /**
     * Resolves the tapped asset to a readable URI and pushes it onto [path]. One at a time: a call while another
     * resolution is in flight is a no-op, and [cancelSelection] aborts it. A composition export written during
     * resolution lives as long as its [SelectedVideo] stays on [path] — see the property's setter.
     *
     * [detectedClips] travels with the pushed video when the caller already has them — a take the camera scored
     * while recording — and Home then lands on the clip list instead of Processing. A tapped tile has none.
     * [partialPose] is what the camera scored of a take it did not cover: it is kept in [partialPoses] and travels
     * with this and every later selection of the same asset.
     */
    fun select(asset: MediaAsset, detectedClips: DetectedClips? = null, partialPose: PartialPoseFrames? = null) {
        if (partialPose != null) {
            remember(partialPose, asset.localIdentifier)
        }
        resolveAndInsert(asset, detectedClips, replacingTop = false)
    }

    private fun remember(frames: PartialPoseFrames, assetIdentifier: String) {
        partialPoses.removeAll { it.first == assetIdentifier }
        partialPoses += assetIdentifier to frames
        if (partialPoses.size > partialPoseCapacity) {
            repeat(partialPoses.size - partialPoseCapacity) { partialPoses.removeAt(0) }
        }
    }

    /**
     * Resolves [asset] and swaps it in for the current top of [path], rather than pushing a new entry —
     * Processing's swipe-to-browse between adjacent videos, so the back chevron still returns to Home in one step
     * instead of walking back through every video swiped past. Returns whether a resolution started; `false` means
     * one was already in flight.
     */
    fun browse(asset: MediaAsset): Boolean = resolveAndInsert(asset, detectedClips = null, replacingTop = true)

    /**
     * The loaded asset with this identifier, or nil once it has left the library (or never entered the grid — a
     * take the camera just saved reaches [path] before the library change that lists it lands).
     */
    fun asset(identifier: String): MediaAsset? = videos.firstOrNull { it.localIdentifier == identifier }

    /**
     * The neighbor at [offset] from [assetIdentifier] — `-1` for the one before it in the grid ([videos] is
     * newest-first, so that's the chronologically newer video), `+1` for the one after (older) — or nil at that
     * end of the grid. Read straight from the fetch result when it sits past the loaded prefix, so this reaches the
     * whole library without growing [videos]: a pure read, safe to call from composition. [browseToNeighbor] is the
     * mutating counterpart for when the swipe actually lands.
     */
    fun neighbor(assetIdentifier: String, offset: Int): MediaAsset? {
        val currentIndex = videos.indexOfFirst { it.localIdentifier == assetIdentifier }.takeIf { it >= 0 }
            ?: return null
        val total = fetchResult?.count ?: videos.size
        val index = neighborIndex(currentIndex, offset, total) ?: return null
        return if (index < videos.size) videos[index] else fetchResult?.objectAt(index)
    }

    /**
     * Resolves the neighbor at [offset] from [assetIdentifier] and browses to it, growing the loaded prefix first
     * if it sits past what's currently materialized. Call only in response to user action (the swipe gesture),
     * never from composition: growing the prefix writes [videos]. Returns whether a resolution started, so the
     * swipe that asked can tell a landing in progress from a no-op.
     */
    fun browseToNeighbor(assetIdentifier: String, offset: Int): Boolean {
        val currentIndex = videos.indexOfFirst { it.localIdentifier == assetIdentifier }.takeIf { it >= 0 }
            ?: return false
        val candidate = currentIndex + offset
        if (candidate >= videos.size) {
            growPrefix(candidate + 1)
        }
        val index = neighborIndex(currentIndex, offset, videos.size) ?: return false
        return browse(videos[index])
    }

    fun cancelSelection() {
        resolveTask?.cancel()
    }

    // MARK: - Drafts

    /**
     * Opens a take the camera just made a draft of, as [select] opens a tapped tile's video: on the clip list when
     * live inference covered it, on Processing with what it did score otherwise. Nothing to resolve: the take is a
     * file of the app's own.
     */
    fun open(draft: Draft, detectedClips: DetectedClips?, partialPose: PartialPoseFrames?) {
        if (resolution != null) return
        val video = selection(draft, detectedClips, partialPose) ?: return
        errorMessage = null
        path = path + video
    }

    /**
     * Reopens a draft from Home's Drafts row where it was left: on the clip list with its clips and the analysis
     * they were cut from, or on Processing when it was never analyzed, where an analysis reuses what is kept in the
     * draft's own pose archive and "Clip it" picks its clips back up. Holds the cover's resolving state while the
     * analysis is read, as a tapped tile does while it resolves.
     */
    fun reopen(tapped: Draft) {
        // The store's own, which may be a moment ahead of the row's.
        val draft = drafts.draft(tapped.id) ?: tapped
        if (resolution != null) return
        errorMessage = null
        resolution = Resolution(draft.assetIdentifier, downloadProgress = null)
        // Atomic, as a Swift `Task` always runs: a cancel before it starts still reaches the `finally`.
        resolveTask = scope.launch(start = CoroutineStart.ATOMIC) {
            try {
                var analysis: DraftAnalysis? = null
                if (draft.clips != null) {
                    analysis = drafts.analysis(draft.id)
                }
                if (!isActive) return@launch
                var video = selection(draft, analysis?.detection, partialPose = null) ?: return@launch
                if (analysis != null) {
                    video = video.copy(draftClips = draft.clips)
                }
                path = path + video
            } finally {
                resolution = null
            }
        }
    }

    private fun selection(draft: Draft, detectedClips: DetectedClips?, partialPose: PartialPoseFrames?): SelectedVideo? {
        val file = drafts.videoURL(draft.id) ?: return null
        return SelectedVideo(
            assetIdentifier = draft.assetIdentifier,
            asset = AVURLAsset(file),
            duration = draft.duration,
            detectedClips = detectedClips,
            partialPose = if (detectedClips == null) partialPose else null,
            draftID = draft.id,
        )
    }

    /**
     * Processing's trash (`VideoTrash`): deletes [video] from the library, which asks first, and names the video
     * that takes its place, the next in the grid or the previous at its end. Both are read before the delete: the
     * library change that follows it takes the deleted video out of the grid they are measured in. A decline keeps
     * the video, and the screen on it.
     */
    suspend fun trash(video: SelectedVideo): VideoTrashOutcome {
        val draftID = video.draftID
        if (draftID != null) {
            // Not in the library and not in the grid: the screen asked first, and leaves.
            drafts.finish(draftID)
            return VideoTrashOutcome.Close
        }
        val identifier = video.assetIdentifier
        val following = neighbor(identifier, offset = 1)
        val preceding = if (following == null) neighbor(identifier, offset = -1) else null
        try {
            deleteVideos(listOf(identifier))
        } catch (e: CancellationException) {
            throw e
        } catch (e: PhotoLibraryError) {
            if (e.code == PhotoLibraryError.Code.userCancelled) return VideoTrashOutcome.Kept
            return VideoTrashOutcome.Failed(describe(e))
        } catch (e: Exception) {
            return VideoTrashOutcome.Failed(describe(e))
        }
        if (following != null) {
            return VideoTrashOutcome.Slide(BrowseSwipe.Direction.next) { browse(following) }
        }
        if (preceding != null) {
            return VideoTrashOutcome.Slide(BrowseSwipe.Direction.previous) { browse(preceding) }
        }
        return VideoTrashOutcome.Close
    }

    /** Returns `false` without doing anything while another resolution is in flight. */
    private fun resolveAndInsert(asset: MediaAsset, detectedClips: DetectedClips?, replacingTop: Boolean): Boolean {
        if (resolution != null) return false
        errorMessage = null
        resolution = Resolution(asset.localIdentifier, downloadProgress = null)

        // Atomic, as a Swift `Task` always runs: a cancel before it starts still reaches the `finally`.
        resolveTask = scope.launch(start = CoroutineStart.ATOMIC) {
            try {
                val identifier = asset.localIdentifier
                val resolved = resolver.resolve(asset) { progress ->
                    scope.launch {
                        // A cancelled request can still emit a tick or two; don't let a stale one paint a download
                        // ring on whatever the user tapped next.
                        if (resolution?.assetIdentifier == identifier) {
                            // The phase is monotonic by construction: once exporting has landed, a late
                            // downloading tick must not flip the banner back to a determinate download bar.
                            resolution = resolution?.apply(progress)
                        }
                    }
                }
                if (!isActive) {
                    // The export finished but the task was cancelled before it lands: no `SelectedVideo` ever
                    // enters `path`, so the setter's cleanup never sees the file. Delete it here — ordinary
                    // library videos are a no-op.
                    PhotoVideoResolver.deleteTemporaryExport(resolved)
                    return@launch
                }
                if (replacingTop && path.isEmpty()) {
                    // The screen this browse meant to replace is gone — the user backed out to Home while a
                    // neighbor was still resolving. Landing on an append here would push that screen right back,
                    // so drop the result instead, the same as an ordinary cancellation.
                    PhotoVideoResolver.deleteTemporaryExport(resolved)
                    return@launch
                }
                val video = SelectedVideo(
                    assetIdentifier = identifier,
                    asset = AVURLAsset(resolved),
                    duration = asset.duration,
                    detectedClips = detectedClips,
                    partialPose = if (detectedClips == null) {
                        partialPoses.lastOrNull { it.first == identifier }?.second
                    } else {
                        null
                    },
                )
                path = if (replacingTop) path.dropLast(1) + video else path + video
            } catch (_: CancellationException) {
                // User backed out; nothing to report.
            } catch (e: Exception) {
                errorMessage = describe(e)
            } finally {
                resolution = null
            }
        }
        return true
    }

    // MARK: - Spinach

    /** Switches between Turnip (single-video clip creation) and Spinach (multi-video patching). */
    fun toggleGalleryMode() {
        setGalleryMode(galleryMode.toggled)
    }

    /** Sets the active gallery mode, cancelling in-flight work and clearing selection when leaving Spinach. */
    fun setGalleryMode(mode: GalleryMode) {
        if (mode == galleryModeState) return
        if (mode == GalleryMode.spinach) {
            cancelSelection()
        } else {
            cancelSpinachResolution()
            selectedSpinachIdentifiers = emptyList()
        }
        galleryModeState = mode
    }

    /** Toggles selection of a video identifier in Spinach mode, preserving tap order for the patched sequence. */
    fun toggleSpinachSelection(identifier: String) {
        if (galleryMode != GalleryMode.spinach || spinachResolution != null) return
        selectedSpinachIdentifiers = if (identifier in selectedSpinachIdentifiers) {
            selectedSpinachIdentifiers.filterNot { it == identifier }
        } else {
            selectedSpinachIdentifiers + identifier
        }
    }

    /** 1-based sequence badge number for [identifier], or `null` when not selected. */
    fun spinachSelectionOrder(identifier: String): Int? {
        val index = selectedSpinachIdentifiers.indexOf(identifier)
        return if (index >= 0) index + 1 else null
    }

    /** Clears all selected videos in Spinach mode. */
    fun clearSpinachSelection() {
        cancelSpinachResolution()
        selectedSpinachIdentifiers = emptyList()
    }

    /** Cancels an in-flight multi-video Spinach resolution. */
    fun cancelSpinachResolution() {
        spinachResolveTask?.cancel()
        spinachResolveTask = null
        spinachResolution = null
    }

    /** Resolves all selected videos in order via [PhotoVideoResolver] and opens [SpinachSession]. */
    fun startSpinachPatch() {
        if (!canStartSpinachPatch) return
        val requestedIds = selectedSpinachIdentifiers
        errorMessage = null
        spinachResolution = SpinachResolutionProgress(currentIndex = 0, totalCount = requestedIds.size)
        spinachResolveTask = scope.launch {
            try {
                val orderedAssets = resolveSelectedAssets(requestedIds)
                if (orderedAssets.size < 2) {
                    errorMessage = "Select at least two available videos to patch together."
                    return@launch
                }
                val resolved = resolveSpinachAssets(orderedAssets) { progress ->
                    spinachResolution = progress
                }
                if (!isActive) {
                    for (source in resolved) PhotoVideoResolver.deleteTemporaryExport(source.asset.url)
                    return@launch
                }
                spinachSession = SpinachSession(sources = resolved)
            } catch (_: CancellationException) {
                // Cancelled by user; partial temporary exports already cleaned up.
            } catch (error: Exception) {
                errorMessage = describe(error)
            } finally {
                spinachResolution = null
                spinachResolveTask = null
            }
        }
    }

    /**
     * Resolves an arbitrary ordered list of gallery video identifiers into [SpinachSourceClip]s, reporting per-clip
     * progress via [onProgress]. Used when appending more clips inside an already-open Spinach editor session.
     */
    suspend fun resolveSpinachClips(
        identifiers: List<String>,
        onProgress: (SpinachResolutionProgress) -> Unit,
    ): List<SpinachSourceClip> {
        val orderedAssets = resolveSelectedAssets(identifiers)
        if (orderedAssets.isEmpty()) return emptyList()
        return resolveSpinachAssets(orderedAssets, onProgress)
    }

    private suspend fun resolveSpinachAssets(
        orderedAssets: List<MediaAsset>,
        onProgress: (SpinachResolutionProgress) -> Unit,
    ): List<SpinachSourceClip> = coroutineScope {
        val resolved = mutableListOf<SpinachSourceClip>()
        try {
            for ((index, asset) in orderedAssets.withIndex()) {
                if (!isActive) throw CancellationException()
                var latest = SpinachResolutionProgress(
                    currentIndex = index,
                    totalCount = orderedAssets.size,
                )
                var finished = false
                onProgress(latest)
                val uri = try {
                    resolver.resolve(asset) { progress ->
                        scope.launch {
                            if (finished) return@launch
                            if (latest.phase == ResolutionProgress.Exporting &&
                                progress is ResolutionProgress.Downloading
                            ) {
                                return@launch
                            }
                            latest = latest.copy(phase = progress)
                            onProgress(latest)
                        }
                    }
                } finally {
                    finished = true
                }
                if (!isActive) {
                    PhotoVideoResolver.deleteTemporaryExport(uri)
                    throw CancellationException()
                }
                val avAsset = AVURLAsset(uri)
                resolved += makeSpinachSourceClip(asset, avAsset)
            }
            if (!isActive) {
                throw CancellationException()
            }
            resolved.toList()
        } catch (error: CancellationException) {
            for (source in resolved) PhotoVideoResolver.deleteTemporaryExport(source.asset.url)
            throw error
        } catch (error: Exception) {
            for (source in resolved) PhotoVideoResolver.deleteTemporaryExport(source.asset.url)
            throw error
        }
    }

    /** Closes the active Spinach session and cleans up any temporary composition exports. */
    fun dismissSpinachSession(clearSelection: Boolean = false) {
        spinachSession?.sources?.forEach { source ->
            PhotoVideoResolver.deleteTemporaryExport(source.asset.url)
        }
        spinachSession = null
        if (clearSelection) {
            selectedSpinachIdentifiers = emptyList()
        }
    }

    private suspend fun resolveSelectedAssets(identifiers: List<String>): List<MediaAsset> {
        val byId = videos.associateBy { it.localIdentifier }.toMutableMap()
        val missing = identifiers.filter { it !in byId }
        if (missing.isNotEmpty()) {
            val fetched = withContext(Dispatchers.IO) { library.fetchAssets(missing) }
            for (index in 0 until fetched.count) {
                val asset = fetched.objectAt(index)
                byId[asset.localIdentifier] = asset
            }
        }
        return identifiers.mapNotNull { byId[it] }
    }

    private suspend fun makeSpinachSourceClip(asset: MediaAsset, avAsset: AVURLAsset): SpinachSourceClip {
        val fallbackDuration = asset.duration
        val loadedDuration = try {
            avAsset.loadDuration().seconds
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            fallbackDuration
        }
        val duration = if (loadedDuration.isFinite() && loadedDuration > 0.0) loadedDuration else fallbackDuration
        var displaySize = CGSize(asset.pixelWidth.toDouble(), asset.pixelHeight.toDouble())
        try {
            val videoTrack = avAsset.loadVideoTrack()
            if (videoTrack != null) {
                val computed = videoTrack.geometry.displayedSize
                if (computed.width > 0.0 && computed.height > 0.0) {
                    displaySize = computed
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Keep MediaStore dimensions.
        }
        val hasAudio = try {
            avAsset.loadTracks("audio/").isNotEmpty()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            true
        }
        return SpinachSourceClip(
            assetIdentifier = asset.localIdentifier,
            asset = avAsset,
            sourceDuration = duration,
            displaySize = displaySize,
            hasAudio = hasAudio,
        )
    }

    companion object {
        /**
         * How many assets to materialize per page. The grid only ever holds a prefix of the fetch result, so a
         * library with thousands of videos costs the same on first load as one with 60.
         */
        const val pageSize = 60

        /**
         * Start loading the next page when the user is this many tiles from the end of the loaded prefix — a bit
         * more than one screen at 3 columns, so the grid never visibly runs out.
         */
        const val loadMoreThreshold = 18

        /** The most takes `partialPoses` holds. */
        const val partialPoseCapacity = 8

        /**
         * Whether a tile appearing at [tileIndex] is close enough to the end of the loaded prefix to grow it. Split
         * out for the same reason as [libraryChangeUpdate]: the threshold arithmetic is the part worth pinning, and
         * the rest of [tileAppeared] needs a live thumbnail cache.
         */
        fun shouldLoadNextPage(tileIndex: Int, loadedCount: Int): Boolean = tileIndex >= loadedCount - loadMoreThreshold

        /**
         * The next slice of a fetch result to materialize, or nil when [loadedCount] already covers everything
         * there is. Both the first page and every later one go through here, so a fetch result is never asked for
         * zero objects and the bound lives in one place.
         */
        fun pageRange(loadedCount: Int, total: Int, pageSize: Int): IntRange? {
            val end = minOf(total, loadedCount + pageSize)
            if (end <= loadedCount) return null
            return loadedCount..<end
        }

        /**
         * The slice of a fetch result that materializing up to [minimumCount] needs, capped at the library's real
         * size — nil once the loaded prefix already reaches it. Unlike [pageRange], the target is an arbitrary count
         * rather than a fixed page size, so this covers any gap a caller asks for in one call; [browseToNeighbor],
         * the only caller today, only ever asks for one asset past the loaded prefix.
         */
        fun growthRange(loadedCount: Int, total: Int, minimumCount: Int): IntRange? {
            val end = minOf(total, minimumCount)
            if (end <= loadedCount) return null
            return loadedCount..<end
        }

        fun libraryChangeUpdate(
            loadedCount: Int,
            hasIncrementalChanges: Boolean,
            changedIdentifiers: () -> List<String>,
        ): LibraryChangeUpdate = LibraryChangeUpdate(
            // Never shrink below what the user has already scrolled past, nor below one page.
            prefixCount = maxOf(loadedCount, pageSize),
            // `changedObjects` is only meaningful for an incremental change, so it is not even evaluated otherwise.
            invalidatedIdentifiers = if (hasIncrementalChanges) changedIdentifiers().toSet() else emptySet(),
        )

        /**
         * The index arithmetic behind [neighbor] and [browseToNeighbor], split out as the reachable, testable seam —
         * [videos] itself only comes from a live fetch result.
         */
        fun neighborIndex(currentIndex: Int, offset: Int, count: Int): Int? {
            val candidate = currentIndex + offset
            if (candidate < 0 || candidate >= count) return null
            return candidate
        }

        private fun prefix(result: MediaFetchResult, count: Int): List<MediaAsset> {
            val range = pageRange(loadedCount = 0, total = result.count, pageSize = count) ?: return emptyList()
            return result.objects(range)
        }

        /** An error's own description, as `LocalizedError.errorDescription ?? localizedDescription` reads. */
        private fun describe(error: Throwable): String = error.localizedMessage ?: error.toString()

        /**
         * `localizedStandardCompare`, the ordering a file manager gives names: runs of digits compare by value,
         * everything else through [collator] (case-insensitive).
         */
        private fun localizedStandardCompare(left: String, right: String, collator: Collator): Int {
            val leftChunks = chunks(left)
            val rightChunks = chunks(right)
            for (index in 0 until minOf(leftChunks.size, rightChunks.size)) {
                val a = leftChunks[index]
                val b = rightChunks[index]
                val result = if (a.first().isDigit() && b.first().isDigit()) {
                    a.trimStart('0').length.compareTo(b.trimStart('0').length)
                        .takeIf { it != 0 } ?: a.trimStart('0').compareTo(b.trimStart('0'))
                } else {
                    collator.compare(a, b)
                }
                if (result != 0) return result
            }
            return leftChunks.size.compareTo(rightChunks.size)
        }

        private fun chunks(text: String): List<String> {
            val chunks = mutableListOf<String>()
            val current = StringBuilder()
            for (character in text) {
                if (current.isNotEmpty() && current.last().isDigit() != character.isDigit()) {
                    chunks += current.toString()
                    current.clear()
                }
                current.append(character)
            }
            if (current.isNotEmpty()) chunks += current.toString()
            return chunks
        }
    }
}
