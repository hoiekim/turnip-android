package com.hoiekim.turnip.spinach

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.net.toUri
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import com.hoiekim.turnip.foundation.AppDirectories
import com.hoiekim.turnip.foundation.AppEnvironment
import com.hoiekim.turnip.foundation.TimeInterval
import com.hoiekim.turnip.foundation.uuidString
import com.hoiekim.turnip.home.PhotoVideoResolver
import com.hoiekim.turnip.media.AVURLAsset
import com.hoiekim.turnip.settings.TurnipSettingsStore
import com.hoiekim.turnip.trickdetection.ClipDurationFormatter
import com.hoiekim.turnip.trickdetection.ClipPhotosSaver
import com.hoiekim.turnip.trickdetection.TrickWindow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToLong

/**
 * Playback seam for [SpinachViewModel], keeping Media3's [ExoPlayer] out of JVM unit tests.
 */
interface SpinachPlayer {
    val exoPlayer: ExoPlayer?
    fun loadSequence(segments: List<SpinachExportSegment>, startIndex: Int, autoPlay: Boolean)
    fun loadSingleForScrub(asset: AVURLAsset, timeSeconds: TimeInterval)
    fun seekScrub(timeSeconds: TimeInterval)
    fun seekToClip(index: Int)
    fun setMuted(muted: Boolean)
    fun setPlaying(playing: Boolean)
    fun currentSegmentPosition(): Pair<Int, TimeInterval>?
    fun release()
}

/** Production [SpinachPlayer] backed by Media3 [ExoPlayer] with clipped playlist items. */
class ExoSpinachPlayer(
    context: Context = AppEnvironment.appContext,
) : SpinachPlayer {
    override val exoPlayer: ExoPlayer = ExoPlayer.Builder(context).build().apply {
        repeatMode = Player.REPEAT_MODE_ALL
    }

    private var activeSegments: List<SpinachExportSegment> = emptyList()
    private var scrubbingAsset: AVURLAsset? = null

    override fun loadSequence(segments: List<SpinachExportSegment>, startIndex: Int, autoPlay: Boolean) {
        activeSegments = segments
        scrubbingAsset = null
        val items = segments.map { segment ->
            val clamped = SpinachClip.clampedWindow(
                requestedStart = segment.window.startTime,
                requestedEnd = segment.window.endTime,
                duration = segment.sourceDuration,
            )
            val startUs = (clamped.startTime * 1_000_000.0).roundToLong().coerceAtLeast(0L)
            val endUs = (clamped.endTime * 1_000_000.0).roundToLong()
            MediaItem.Builder()
                .setUri(segment.asset.url.toString().toUri())
                .setClippingConfiguration(
                    MediaItem.ClippingConfiguration.Builder()
                        .setStartPositionUs(startUs)
                        .setEndPositionUs(endUs)
                        .build(),
                )
                .build()
        }
        val clampedIndex = startIndex.coerceIn(0, (items.size - 1).coerceAtLeast(0))
        exoPlayer.setMediaItems(items, clampedIndex, 0L)
        exoPlayer.repeatMode = Player.REPEAT_MODE_ALL
        exoPlayer.prepare()
        exoPlayer.playWhenReady = autoPlay
    }

    override fun loadSingleForScrub(asset: AVURLAsset, timeSeconds: TimeInterval) {
        if (scrubbingAsset != asset) {
            scrubbingAsset = asset
            val item = MediaItem.fromUri(asset.url.toString().toUri())
            exoPlayer.setMediaItem(item)
            exoPlayer.repeatMode = Player.REPEAT_MODE_OFF
            exoPlayer.prepare()
        }
        exoPlayer.playWhenReady = false
        exoPlayer.seekTo((max(0.0, timeSeconds) * 1000.0).roundToLong())
    }

    override fun seekScrub(timeSeconds: TimeInterval) {
        exoPlayer.seekTo((max(0.0, timeSeconds) * 1000.0).roundToLong())
    }

    override fun seekToClip(index: Int) {
        if (index in activeSegments.indices && scrubbingAsset == null) {
            exoPlayer.seekTo(index, 0L)
        }
    }

    override fun setMuted(muted: Boolean) {
        exoPlayer.volume = if (muted) 0f else 1f
    }

    override fun setPlaying(playing: Boolean) {
        exoPlayer.playWhenReady = playing
    }

    override fun currentSegmentPosition(): Pair<Int, TimeInterval>? {
        if (scrubbingAsset != null || activeSegments.isEmpty()) return null
        val index = exoPlayer.currentMediaItemIndex
        if (index !in activeSegments.indices) return null
        val localSeconds = max(0L, exoPlayer.currentPosition) / 1000.0
        val clipStart = activeSegments[index].window.startTime
        return index to (clipStart + localSeconds)
    }

    override fun release() {
        exoPlayer.release()
    }
}

/**
 * Drives the Spinach patch editor: clip ordering, per-clip and all-clips range trimming, live sequential preview,
 * audio toggle, and MP4 export + save to Gallery.
 */
class SpinachViewModel(
    initialClips: List<SpinachClip>,
    sourceAssets: Map<UUID, AVURLAsset> = emptyMap(),
    private val player: SpinachPlayer? = null,
    private val exportPatch: suspend (
        segments: List<SpinachExportSegment>,
        includeAudio: Boolean,
        directory: File,
        progress: (Double) -> Unit,
    ) -> File = { segments, includeAudio, directory, progress ->
        SpinachExporter().export(segments, includeAudio, directory, progress = progress)
    },
    private val saveVideoToGallery: suspend (fileURL: File, albumTitle: String?) -> String = { fileURL, albumTitle ->
        ClipPhotosSaver().saveVideo(fileURL, albumTitle)
    },
    private val albumDestination: () -> String? = { TurnipSettingsStore.shared.current.albumDestination },
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
) {
    constructor(
        session: SpinachSession,
        player: SpinachPlayer = ExoSpinachPlayer(),
    ) : this(
        initialClips = session.sources.map { source ->
            SpinachClip.create(
                id = source.id,
                assetIdentifier = source.assetIdentifier,
                sourceDuration = source.sourceDuration,
                displaySize = source.displaySize,
                hasAudio = source.hasAudio,
            )
        },
        sourceAssets = session.sources.associate { it.id to it.asset },
        player = player,
    )

    private val sourceAssets: MutableMap<UUID, AVURLAsset> = sourceAssets.toMutableMap()
    private val addedSourceAssets: MutableList<AVURLAsset> = mutableListOf()

    var clips: List<SpinachClip> by mutableStateOf(initialClips)
        private set

    var selectedClipID: UUID? by mutableStateOf(initialClips.firstOrNull()?.id)
        private set

    private var rangeScopeState: SpinachRangeScope by mutableStateOf(SpinachRangeScope.single)

    val rangeScope: SpinachRangeScope
        get() = rangeScopeState

    var sharedWindow: TrickWindow by mutableStateOf(
        TrickWindow(0.0, SpinachClip.maxSourceDuration(initialClips)),
    )
        private set

    var includeAudio: Boolean by mutableStateOf(true)
        private set

    var isPlaying: Boolean by mutableStateOf(true)
        private set

    var isTrimming: Boolean by mutableStateOf(false)
        private set

    var playbackTime: TimeInterval by mutableStateOf(0.0)
        private set

    var activePlaybackClipIndex: Int by mutableIntStateOf(0)
        private set

    var exportProgress: Double? by mutableStateOf(null)
        private set

    var isSavingToGallery: Boolean by mutableStateOf(false)
        private set

    var addClipsResolution: SpinachResolutionProgress? by mutableStateOf(null)
        private set

    var addClipsErrorMessage: String? by mutableStateOf(null)

    var savedNoticeVisible: Boolean by mutableStateOf(false)

    var errorMessage: String? by mutableStateOf(null)

    var hasSavedExport: Boolean by mutableStateOf(false)
        private set

    var lastSavedAssetIdentifier: String? by mutableStateOf(null)
        private set

    val exoPlayer: ExoPlayer?
        get() = player?.exoPlayer

    private var pollJob: Job? = null
    private var exportJob: Job? = null
    private var addClipsJob: Job? = null
    private var resumePlayingAfterTrim = true
    private var resumePlayingAfterPicker = false

    // MARK: - Derived state

    val selectedClipIndex: Int?
        get() = selectedClipID?.let { id -> clips.indexOfFirst { it.id == id }.takeIf { it >= 0 } }

    val selectedClip: SpinachClip?
        get() = selectedClipIndex?.let { clips[it] }

    val totalDuration: TimeInterval
        get() = SpinachClip.totalDuration(clips)

    val maxSourceDuration: TimeInterval
        get() = SpinachClip.maxSourceDuration(clips)

    val minSourceDuration: TimeInterval
        get() = SpinachClip.minSourceDuration(clips)

    val activeTimelineRange: ClosedFloatingPointRange<TimeInterval>
        get() = when (rangeScope) {
            SpinachRangeScope.single -> 0.0..max(selectedClip?.sourceDuration ?: 0.0, SpinachClip.minimumDuration)
            SpinachRangeScope.all -> 0.0..max(maxSourceDuration, SpinachClip.minimumDuration)
        }

    val activeWindow: TrickWindow
        get() = when (rangeScope) {
            SpinachRangeScope.single -> selectedClip?.window ?: TrickWindow(0.0, 0.0)
            SpinachRangeScope.all -> sharedWindow
        }

    val sharedWindowClampsShorterClips: Boolean
        get() = rangeScope == SpinachRangeScope.all &&
            clips.size > 1 &&
            (sharedWindow.endTime > minSourceDuration + 0.01 ||
                sharedWindow.startTime > minSourceDuration - SpinachClip.minimumDuration)

    val isExporting: Boolean
        get() = exportProgress != null || isSavingToGallery

    val isAddingClips: Boolean
        get() = addClipsResolution != null

    val canAddClips: Boolean
        get() = !isExporting && !isAddingClips && !isTrimming

    val canRemoveSelectedClip: Boolean
        get() = clips.size > 1 && selectedClipIndex != null && !isExporting && !isAddingClips

    val canMoveSelectedClipLeft: Boolean
        get() = (selectedClipIndex ?: 0) > 0 && !isExporting && !isAddingClips

    val canMoveSelectedClipRight: Boolean
        get() = selectedClipIndex?.let { it < clips.lastIndex } == true && !isExporting && !isAddingClips

    fun sourceAsset(clipID: UUID): AVURLAsset? = sourceAssets[clipID]

    val summaryLabel: String
        get() {
            val countText = if (clips.size == 1) "1 clip" else "${clips.size} clips"
            return "$countText · ${ClipDurationFormatter.string(totalDuration)}"
        }

    // MARK: - Lifecycle

    fun start() {
        val mediaPlayer = player ?: return
        rebuildPreview(seekToIndex = selectedClipIndex ?: 0, autoPlay = true)
        pollJob?.cancel()
        pollJob = scope.launch {
            while (isActive) {
                if (!isTrimming) {
                    mediaPlayer.currentSegmentPosition()?.let { (index, sourceTime) ->
                        activePlaybackClipIndex = index
                        if (rangeScope == SpinachRangeScope.all || selectedClipIndex == index) {
                            playbackTime = sourceTime
                        }
                    }
                }
                delay(33L)
            }
        }
    }

    fun close() {
        pollJob?.cancel()
        exportJob?.cancel()
        addClipsJob?.cancel()
        player?.release()
        cleanupAddedTemporaryExports()
        scope.cancel()
    }

    /** Deletes temporary composition exports created for clips added after the session started. */
    fun cleanupAddedTemporaryExports() {
        for (asset in addedSourceAssets) {
            PhotoVideoResolver.deleteTemporaryExport(asset.url)
        }
        addedSourceAssets.clear()
    }

    // MARK: - Editing actions

    fun selectClip(id: UUID) {
        val index = clips.indexOfFirst { it.id == id }
        if (index < 0) return
        selectedClipID = id
        activePlaybackClipIndex = index
        playbackTime = clips[index].window.startTime
        if (!isTrimming) {
            player?.seekToClip(index)
        }
    }

    fun setRangeScope(scope: SpinachRangeScope) {
        if (isExporting || isAddingClips || scope == rangeScopeState) return
        rangeScopeState = scope
        if (scope == SpinachRangeScope.all) {
            sharedWindow = SpinachClip.clampedWindow(
                requestedStart = sharedWindow.startTime,
                requestedEnd = sharedWindow.endTime,
                duration = maxSourceDuration,
            )
        }
    }

    fun trimStart(newStart: TimeInterval): TimeInterval {
        if (isExporting || isAddingClips) return activeWindow.startTime
        beginTrimIfNeeded()
        return when (rangeScope) {
            SpinachRangeScope.single -> {
                val index = selectedClipIndex ?: return activeWindow.startTime
                val updated = clips[index].trimmingStart(newStart)
                clips = clips.toMutableList().apply { this[index] = this[index].copy(window = updated) }
                playbackTime = updated.startTime
                scrubFocusedClip(updated.startTime)
                updated.startTime
            }
            SpinachRangeScope.all -> {
                val maxDur = maxSourceDuration
                val minLen = min(SpinachClip.minimumDuration, maxDur)
                val safeStart = if (newStart.isFinite()) newStart else 0.0
                val clampedStart = min(max(safeStart, 0.0), max(0.0, sharedWindow.endTime - minLen))
                sharedWindow = TrickWindow(clampedStart, sharedWindow.endTime)
                applySharedWindowToAllClips()
                playbackTime = clampedStart
                selectedClip?.let { scrubFocusedClip(it.window.startTime) }
                clampedStart
            }
        }
    }

    fun trimEnd(newEnd: TimeInterval): TimeInterval {
        if (isExporting || isAddingClips) return activeWindow.endTime
        beginTrimIfNeeded()
        return when (rangeScope) {
            SpinachRangeScope.single -> {
                val index = selectedClipIndex ?: return activeWindow.endTime
                val updated = clips[index].trimmingEnd(newEnd)
                clips = clips.toMutableList().apply { this[index] = this[index].copy(window = updated) }
                playbackTime = updated.endTime
                scrubFocusedClip(updated.endTime)
                updated.endTime
            }
            SpinachRangeScope.all -> {
                val maxDur = maxSourceDuration
                val minLen = min(SpinachClip.minimumDuration, maxDur)
                val safeEnd = if (newEnd.isFinite()) newEnd else maxDur
                val clampedEnd = min(max(safeEnd, min(maxDur, sharedWindow.startTime + minLen)), maxDur)
                sharedWindow = TrickWindow(sharedWindow.startTime, clampedEnd)
                applySharedWindowToAllClips()
                playbackTime = clampedEnd
                selectedClip?.let { scrubFocusedClip(it.window.endTime) }
                clampedEnd
            }
        }
    }

    fun finishTrim() {
        if (!isTrimming) return
        isTrimming = false
        rebuildPreview(seekToIndex = selectedClipIndex ?: 0, autoPlay = resumePlayingAfterTrim)
    }

    fun resetRange() {
        if (isExporting || isAddingClips) return
        when (rangeScope) {
            SpinachRangeScope.single -> {
                val index = selectedClipIndex ?: return
                val full = TrickWindow(0.0, clips[index].sourceDuration)
                clips = clips.toMutableList().apply { this[index] = this[index].copy(window = full) }
                playbackTime = 0.0
            }
            SpinachRangeScope.all -> {
                sharedWindow = TrickWindow(0.0, maxSourceDuration)
                clips = clips.map { it.copy(window = TrickWindow(0.0, it.sourceDuration)) }
                playbackTime = 0.0
            }
        }
        rebuildPreview(seekToIndex = selectedClipIndex ?: 0, autoPlay = isPlaying)
    }

    fun moveSelectedClip(offset: Int) {
        val currentIndex = selectedClipIndex ?: return
        moveClip(currentIndex, currentIndex + offset)
    }

    fun moveClip(sourceIndex: Int, destinationIndex: Int) {
        if (sourceIndex !in clips.indices || destinationIndex !in clips.indices || sourceIndex == destinationIndex) {
            return
        }
        val mutable = clips.toMutableList()
        val moved = mutable.removeAt(sourceIndex)
        mutable.add(destinationIndex, moved)
        clips = mutable
        selectedClipID = moved.id
        activePlaybackClipIndex = destinationIndex
        rebuildPreview(seekToIndex = destinationIndex, autoPlay = isPlaying)
    }

    fun removeClip(id: UUID) {
        if (clips.size <= 1) return
        val index = clips.indexOfFirst { it.id == id }
        if (index < 0) return
        val remaining = clips.toMutableList().apply { removeAt(index) }
        clips = remaining
        if (selectedClipID == id) {
            val nextIndex = min(index, remaining.lastIndex)
            selectedClipID = remaining[nextIndex].id
            activePlaybackClipIndex = nextIndex
        }
        val newMax = maxSourceDuration
        sharedWindow = SpinachClip.clampedWindow(
            requestedStart = sharedWindow.startTime,
            requestedEnd = min(sharedWindow.endTime, newMax),
            duration = newMax,
        )
        rebuildPreview(seekToIndex = selectedClipIndex ?: 0, autoPlay = isPlaying)
    }

    /** Appends newly resolved source clips, tracks their temporary exports for cleanup, and selects the first added. */
    fun appendSources(newSources: List<SpinachSourceClip>) {
        if (newSources.isEmpty()) return
        val newClips = newSources.map { source ->
            SpinachClip.create(
                id = source.id,
                assetIdentifier = source.assetIdentifier,
                sourceDuration = source.sourceDuration,
                displaySize = source.displaySize,
                hasAudio = source.hasAudio,
            )
        }
        val newAssets = newSources.associate { it.id to it.asset }
        addedSourceAssets += newSources.map { it.asset }
        appendClips(newClips, newAssets)
    }

    /**
     * Pure clip-append mutation: adds [newClips] to the sequence, applies the active shared trim window when in
     * [SpinachRangeScope.all] with a non-full window (or expands [sharedWindow] if untrimmed), selects the first
     * added clip, and rebuilds the preview.
     */
    fun appendClips(newClips: List<SpinachClip>, assets: Map<UUID, AVURLAsset> = emptyMap()) {
        if (newClips.isEmpty() || isExporting || isTrimming) return
        val oldMaxDuration = maxSourceDuration
        val wasFullSharedWindow = sharedWindow.startTime == 0.0 &&
            abs(sharedWindow.endTime - oldMaxDuration) < 0.001
        val preparedClips = if (rangeScope == SpinachRangeScope.all && !wasFullSharedWindow) {
            newClips.map { clip ->
                clip.copy(
                    window = SpinachClip.clampedWindow(
                        requestedStart = sharedWindow.startTime,
                        requestedEnd = sharedWindow.endTime,
                        duration = clip.sourceDuration,
                    ),
                )
            }
        } else {
            newClips
        }

        val firstAddedIndex = clips.size
        clips = clips + preparedClips
        sourceAssets.putAll(assets)
        if (wasFullSharedWindow) {
            sharedWindow = TrickWindow(0.0, maxSourceDuration)
        }

        val firstAdded = clips[firstAddedIndex]
        selectedClipID = firstAdded.id
        activePlaybackClipIndex = firstAddedIndex
        playbackTime = firstAdded.window.startTime
        rebuildPreview(seekToIndex = firstAddedIndex, autoPlay = isPlaying)
    }

    /** Resolves [identifiers] via [resolve] and appends the resulting clips to the montage. */
    fun addClips(
        identifiers: List<String>,
        resolve: suspend (
            identifiers: List<String>,
            onProgress: (SpinachResolutionProgress) -> Unit,
        ) -> List<SpinachSourceClip>,
    ) {
        if (identifiers.isEmpty() || !canAddClips) return
        val shouldResumePlayback = resumePlayingAfterPicker || isPlaying
        resumePlayingAfterPicker = false
        if (isPlaying) {
            isPlaying = false
            player?.setPlaying(false)
        }
        addClipsErrorMessage = null
        addClipsResolution = SpinachResolutionProgress(currentIndex = 0, totalCount = identifiers.size)
        addClipsJob = scope.launch {
            try {
                val resolved = resolve(identifiers) { progress ->
                    addClipsResolution = progress
                }
                if (!isActive) {
                    for (source in resolved) PhotoVideoResolver.deleteTemporaryExport(source.asset.url)
                    restorePlaybackIfNeeded(shouldResumePlayback)
                    return@launch
                }
                if (resolved.isEmpty()) {
                    addClipsErrorMessage = "Selected videos are no longer available."
                    restorePlaybackIfNeeded(shouldResumePlayback)
                    return@launch
                }
                isPlaying = shouldResumePlayback
                appendSources(resolved)
            } catch (_: CancellationException) {
                restorePlaybackIfNeeded(shouldResumePlayback)
            } catch (error: Exception) {
                addClipsErrorMessage = error.localizedMessage ?: error.toString()
                restorePlaybackIfNeeded(shouldResumePlayback)
            } finally {
                addClipsResolution = null
                addClipsJob = null
            }
        }
    }

    fun cancelAddClips() {
        addClipsJob?.cancel()
    }

    fun pauseForPicker() {
        resumePlayingAfterPicker = isPlaying
        if (isPlaying) {
            isPlaying = false
            player?.setPlaying(false)
        }
    }

    fun resumeAfterPickerCancelled() {
        val shouldResume = resumePlayingAfterPicker
        resumePlayingAfterPicker = false
        restorePlaybackIfNeeded(shouldResume)
    }

    private fun restorePlaybackIfNeeded(shouldResume: Boolean) {
        if (!shouldResume || isExporting || isTrimming) return
        isPlaying = true
        player?.setPlaying(true)
    }

    fun toggleAudio() {
        includeAudio = !includeAudio
        player?.setMuted(!includeAudio)
    }

    fun togglePlayPause() {
        isPlaying = !isPlaying
        player?.setPlaying(isPlaying)
    }

    // MARK: - Export & Save

    fun saveCollage() {
        if (isExporting || isAddingClips || clips.isEmpty()) return
        val segments = buildExportSegments()
        if (segments.size != clips.size) {
            errorMessage = SpinachExportError.NoVideoTrack.message
            return
        }

        errorMessage = null
        savedNoticeVisible = false
        exportProgress = 0.0
        val shouldIncludeAudio = includeAudio
        val targetAlbum = albumDestination()
        isPlaying = false
        player?.setPlaying(false)

        exportJob = scope.launch {
            val scratchDir = File(AppDirectories.temporary, "turnip-spinach-export-${UUID.randomUUID().uuidString}")
            try {
                val outputFile = exportPatch(segments, shouldIncludeAudio, scratchDir) { fraction ->
                    scope.launch {
                        if (exportProgress != null) {
                            exportProgress = fraction.coerceIn(0.0, 1.0)
                        }
                    }
                }
                if (!isActive) throw CancellationException()
                isSavingToGallery = true
                lastSavedAssetIdentifier = saveVideoToGallery(outputFile, targetAlbum)
                hasSavedExport = true
                savedNoticeVisible = true
            } catch (_: CancellationException) {
                // User cancelled export.
            } catch (error: Exception) {
                if (error !is SpinachExportError.Cancelled) {
                    errorMessage = error.localizedMessage ?: error.toString()
                }
            } finally {
                withContext(Dispatchers.IO) { scratchDir.deleteRecursively() }
                exportProgress = null
                isSavingToGallery = false
                exportJob = null
            }
        }
    }

    fun cancelExport() {
        exportJob?.cancel()
    }

    // MARK: - Private helpers

    private fun applySharedWindowToAllClips() {
        clips = clips.map { clip ->
            clip.copy(
                window = SpinachClip.clampedWindow(
                    requestedStart = sharedWindow.startTime,
                    requestedEnd = sharedWindow.endTime,
                    duration = clip.sourceDuration,
                ),
            )
        }
    }

    private fun beginTrimIfNeeded() {
        if (isTrimming) return
        isTrimming = true
        resumePlayingAfterTrim = isPlaying
        isPlaying = false
        player?.setPlaying(false)
        val focused = selectedClip ?: return
        val asset = sourceAssets[focused.id] ?: return
        player?.loadSingleForScrub(asset, focused.window.startTime)
    }

    private fun scrubFocusedClip(time: TimeInterval) {
        val focused = selectedClip ?: return
        val asset = sourceAssets[focused.id] ?: return
        player?.loadSingleForScrub(asset, time)
        player?.seekScrub(time)
    }

    private fun rebuildPreview(seekToIndex: Int, autoPlay: Boolean) {
        val mediaPlayer = player ?: return
        val segments = buildExportSegments()
        if (segments.size != clips.size || segments.isEmpty()) return
        val clampedIndex = seekToIndex.coerceIn(0, clips.lastIndex)
        activePlaybackClipIndex = clampedIndex
        playbackTime = clips[clampedIndex].window.startTime
        isPlaying = autoPlay
        mediaPlayer.setMuted(!includeAudio)
        mediaPlayer.loadSequence(segments, startIndex = clampedIndex, autoPlay = autoPlay)
    }

    private fun buildExportSegments(): List<SpinachExportSegment> = clips.mapNotNull { clip ->
        val asset = sourceAssets[clip.id] ?: return@mapNotNull null
        SpinachExportSegment(
            asset = asset,
            window = clip.window,
            sourceDuration = clip.sourceDuration,
            displaySize = clip.displaySize,
            hasAudio = clip.hasAudio,
        )
    }
}
