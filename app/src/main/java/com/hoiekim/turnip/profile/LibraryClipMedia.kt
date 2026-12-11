package com.hoiekim.turnip.profile

import android.provider.Settings
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.VideocamOff
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import com.hoiekim.turnip.designsystem.ScrimIconButton
import com.hoiekim.turnip.designsystem.TurnipTheme
import com.hoiekim.turnip.designsystem.weight
import com.hoiekim.turnip.foundation.AppEnvironment
import com.hoiekim.turnip.foundation.CGSize
import com.hoiekim.turnip.home.PhotoVideoResolver
import com.hoiekim.turnip.home.ResolutionProgress
import com.hoiekim.turnip.media.BareVideoPlayerView
import com.hoiekim.turnip.media.VideoGravity
import com.hoiekim.turnip.media.mayAutoplayVideoLoops
import com.hoiekim.turnip.photos.ImageContentMode
import com.hoiekim.turnip.photos.ImageRequestOptions
import com.hoiekim.turnip.photos.MediaAsset
import com.hoiekim.turnip.photos.MediaColumnNames
import com.hoiekim.turnip.photos.MediaFetchOptions
import com.hoiekim.turnip.photos.MediaPredicate
import com.hoiekim.turnip.photos.PhotoImageManager
import com.hoiekim.turnip.photos.PhotoLibrary
import com.hoiekim.turnip.photos.PhotoLibraryAccessLevel
import com.hoiekim.turnip.photos.PhotoLibraryAuthorization
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.net.URI
import java.time.Instant
import java.util.UUID
import kotlin.coroutines.resume
import kotlin.math.max
import kotlin.math.min

/**
 * Why a saved clip's video couldn't be loaded for reasons of its own: the video left the gallery (iOS's one case,
 * `notInPhotos`). Other failures are the resolver's `VideoResolutionError`.
 */
class LibraryClipMediaError : Exception("This video isn't in your gallery any more.") {
    override fun equals(other: Any?): Boolean = other is LibraryClipMediaError

    override fun hashCode(): Int = javaClass.hashCode()
}

/**
 * Loads a saved clip's video to play, reporting a download's 0…1 fraction as it goes. The video is a URI, the
 * form the app's readers take an `AVAsset` in.
 */
typealias LoadLibraryClipVideo = suspend (clip: LibraryClip, onDownloadProgress: (Double) -> Unit) -> URI

/**
 * A saved clip's video, reached in the gallery by its `exportAssetID`. A clip whose video was deleted in the gallery
 * keeps its record (`docs/PROFILE_DESIGN.md` §2.3), so every read here can find nothing.
 */
object LibraryClipMedia {
    fun asset(clip: LibraryClip): MediaAsset? = LibraryMediaStore.asset(clip.exportAssetID)

    /** Whether any of [clips] still has its video in the gallery, asked in one fetch. */
    fun anyInPhotos(clips: List<LibraryClip>): Boolean =
        PhotoLibrary.shared.fetchAssets(localIdentifiers = clips.map { it.exportAssetID }).count > 0

    /** One final-quality frame, filling [pixelSize]. */
    suspend fun thumbnail(asset: MediaAsset, pixelSize: CGSize): ImageBitmap? {
        val options = ImageRequestOptions().apply {
            deliveryMode = ImageRequestOptions.DeliveryMode.highQualityFormat
            resizeMode = ImageRequestOptions.ResizeMode.fast
            isNetworkAccessAllowed = true
        }
        val manager = PhotoImageManager.default
        return suspendCancellableCoroutine { continuation ->
            val requestID = manager.requestImage(
                asset = asset,
                targetSize = pixelSize,
                contentMode = ImageContentMode.aspectFill,
                options = options,
            ) { image, _ ->
                if (continuation.isActive) continuation.resume(image?.asImageBitmap())
            }
            continuation.invokeOnCancellation { manager.cancelImageRequest(requestID) }
        }
    }

    /**
     * The production [LoadLibraryClipVideo]: the same `PhotoVideoResolver` a picked video goes through, so a video
     * that has to be fetched first reports its progress and a failed fetch is named as one.
     */
    suspend fun loadVideo(clip: LibraryClip, onDownloadProgress: (Double) -> Unit): URI {
        val asset = asset(clip) ?: throw LibraryClipMediaError()
        return PhotoVideoResolver().resolve(asset) { progress ->
            if (progress is ResolutionProgress.Downloading) onDownloadProgress(progress.value)
        }
    }
}

/**
 * The parts of a saved clip's still that are logic rather than drawing (the still itself is a composable of the same
 * name): what a finished frame request leaves on the tile.
 */
object LibraryClipThumbnail {
    sealed class Still {
        data object Loading : Still()

        data class Frame(val value: ImageBitmap) : Still()

        data object NotInPhotos : Still()

        /** The video is in the gallery but no frame came back. The tile asks again when it next appears. */
        data object Unavailable : Still()
    }

    /**
     * What a finished frame request leaves on the tile. A request that returned nothing because the video left the
     * gallery meanwhile shows as gone, not as a failed fetch.
     */
    fun still(loaded: ImageBitmap?, isInPhotos: () -> Boolean): Still {
        if (loaded != null) return Still.Frame(loaded)
        return if (isInPhotos()) Still.Unavailable else Still.NotInPhotos
    }
}

/**
 * The loop behind `LibraryClipPlayer`, or the Clip view's player, and where its video is on the way to playing.
 *
 * Main-thread state, as the iOS class is `@MainActor`. [player] is a Media3 [Player]: a muted loop
 * ([Player.REPEAT_MODE_ONE], volume 0) for a card, as iOS's `AVQueuePlayer` and `AVPlayerLooper`; otherwise the clip
 * once through with its sound. [makePlayer] builds it for a loaded video ([ExoPlayer] on the device), so JVM tests can
 * stand one in. [close] is iOS's `deinit`.
 */
class LibraryClipPlayback(
    /**
     * A muted loop, for a card; otherwise the clip once through with its sound, as Home's player plays a video, which
     * the `VideoScrubBar` under it starts over at its end.
     */
    private val loops: Boolean = true,
    private val mayAutoplayLoops: () -> Boolean = {
        mayAutoplayVideoLoops(isVideoAutoplayEnabled = true, isReduceMotionEnabled = isReduceMotionEnabled())
    },
    private val loadVideo: LoadLibraryClipVideo = { clip, progress -> LibraryClipMedia.loadVideo(clip, progress) },
    private val makePlayer: (URI) -> Player = ::exoPlayer,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
) {
    sealed class Phase {
        data object Loading : Phase()

        /** A download in flight, with its 0…1 fraction. */
        data class Downloading(val value: Double) : Phase()

        data object Ready : Phase()

        data object NotInPhotos : Phase()

        /** The load failed for a reason the user can read; a retry starts over. */
        data class Failed(val value: String) : Phase()
    }

    var player by mutableStateOf<Player?>(null)
        private set

    var isPlaying by mutableStateOf(false)
        private set

    var phase by mutableStateOf<Phase>(Phase.Loading)
        private set

    /**
     * Identifies the load in flight, so a late progress report or result from an earlier one can't overwrite a newer
     * load's phase.
     */
    private var loadToken: UUID? = null
    private var loadedVideo: URI? = null

    suspend fun load(clip: LibraryClip, autoplay: Boolean) {
        teardown()
        val token = UUID.randomUUID()
        loadToken = token
        phase = Phase.Loading
        val video = try {
            loadVideo(clip) { fraction -> scope.launch { reportDownload(fraction, token) } }
        } catch (error: CancellationException) {
            currentCoroutineContext().ensureActive()
            return
        } catch (error: Exception) {
            if (loadToken != token) return
            phase = if (error is LibraryClipMediaError) {
                Phase.NotInPhotos
            } else {
                Phase.Failed(error.localizedMessage ?: "The video couldn't be loaded.")
            }
            return
        }
        if (loadToken != token || !currentCoroutineContext().isActive) {
            discard(video)
            return
        }
        val player = makePlayer(video)
        if (loops) {
            player.repeatMode = Player.REPEAT_MODE_ONE
            player.volume = 0f
        }
        this.player = player
        loadedVideo = video
        phase = Phase.Ready
        if (autoplay) playIfAllowed()
    }

    fun playIfAllowed() {
        if (!mayAutoplayLoops()) return
        play()
    }

    fun toggle() {
        if (isPlaying) pause() else play()
    }

    fun play() {
        player?.play()
        isPlaying = player != null
    }

    fun pause() {
        player?.pause()
        isPlaying = false
    }

    fun teardown() {
        loadToken = null
        player?.pause()
        player?.release()
        player = null
        isPlaying = false
        loadedVideo?.let { discard(it) }
        loadedVideo = null
    }

    /** Tears the player down and stops what the view model started: iOS's `deinit`. */
    fun close() {
        teardown()
        scope.cancel()
    }

    /** A download fraction counts only for the load still in flight and only until it settles. */
    private fun reportDownload(fraction: Double, token: UUID) {
        if (loadToken != token) return
        when (phase) {
            Phase.Loading, is Phase.Downloading -> phase = Phase.Downloading(fraction)
            Phase.Ready, Phase.NotInPhotos, is Phase.Failed -> Unit
        }
    }

    companion object {
        /**
         * A composition the resolver exported into the temporary directory is this player's to remove once it's done
         * with it.
         */
        private fun discard(video: URI) {
            PhotoVideoResolver.deleteTemporaryExport(video)
        }

        /**
         * iOS's Reduce Motion: the system's "Remove animations" (an animator duration scale of 0). Android has no
         * counterpart of iOS's Auto-Play Video Previews switch, so that one always allows.
         */
        private fun isReduceMotionEnabled(): Boolean = Settings.Global.getFloat(
            AppEnvironment.appContext.contentResolver,
            Settings.Global.ANIMATOR_DURATION_SCALE,
            1f,
        ) == 0f

        /** The device player for a loaded video: an [ExoPlayer] on the main thread, prepared, paused. */
        private fun exoPlayer(video: URI): Player = ExoPlayer.Builder(AppEnvironment.appContext).build().apply {
            setMediaItem(MediaItem.fromUri(video.toString()))
            prepare()
        }
    }
}

/**
 * The media library reads the Profile makes, through the photos layer (`PhotoLibrary`), as iOS makes them through
 * `PHAsset.fetchAssets`: whether records still name a video, and the videos created in a span of time.
 */
internal object LibraryMediaStore {
    /** `PHAsset.fetchAssets(withLocalIdentifiers:)`'s first result. */
    fun asset(localIdentifier: String): MediaAsset? =
        PhotoLibrary.shared.fetchAssets(localIdentifiers = listOf(localIdentifier)).firstObject

    /** Whether the app can read the whole library: full access, not partial. */
    fun canReadWholeLibrary(): Boolean =
        PhotoLibraryAuthorization(PhotoLibrary.shared.authorizationStatus(PhotoLibraryAccessLevel.readWrite)) ==
            PhotoLibraryAuthorization.Authorized

    /** Which of [localIDs] name a video in the gallery. */
    fun existing(localIDs: List<String>): Set<String> {
        if (localIDs.isEmpty()) return emptySet()
        val found = PhotoLibrary.shared.fetchAssets(localIdentifiers = localIDs)
        if (found.count == 0) return emptySet()
        return found.objects(0 until found.count).map { it.localIdentifier }.toSet()
    }

    /**
     * The videos created within [range]: taken then (`DATE_TAKEN`, milliseconds), or, for a video with no capture
     * date, added then (`DATE_ADDED`, seconds), as a `MediaAsset`'s `creationDate` reads. The selection is a second
     * wide at each end, for the columns' units; each video's own date decides.
     */
    fun videos(range: ClosedRange<Instant>): List<LibraryAssetCandidate> {
        val lowerMillis = range.start.toEpochMilli() - 1_000
        val upperMillis = range.endInclusive.toEpochMilli() + 1_000
        val predicate = MediaPredicate(
            selection = "(${MediaColumnNames.DATE_TAKEN} BETWEEN ? AND ?) OR " +
                "((${MediaColumnNames.DATE_TAKEN} IS NULL OR ${MediaColumnNames.DATE_TAKEN} = 0) AND " +
                "${MediaColumnNames.DATE_ADDED} BETWEEN ? AND ?)",
            selectionArgs = listOf(
                lowerMillis.toString(),
                upperMillis.toString(),
                (lowerMillis / 1_000).toString(),
                (upperMillis / 1_000).toString(),
            ),
        )
        val found = PhotoLibrary.shared.fetchAssets(options = MediaFetchOptions(predicate = predicate))
        if (found.count == 0) return emptyList()
        return found.objects(0 until found.count)
            .filter { asset -> asset.creationDate?.let { it in range } == true }
            .map { LibraryAssetCandidate(localID = it.localIdentifier, duration = it.duration) }
    }
}

/**
 * A saved clip's still: its first frame from the gallery, a "not in the gallery" glyph once the video is gone, or a
 * failure glyph when the video is there but its frame didn't come. Fills whatever frame its caller gives it, or with
 * [ContentScale.Fit] letterboxes the frame in it the way a player with `resizeAspect` gravity draws the video, leaving
 * the bars to whatever is behind.
 */
@Composable
fun LibraryClipThumbnail(
    clip: LibraryClip,
    modifier: Modifier = Modifier,
    contentMode: ContentScale = ContentScale.Crop,
) {
    var still by remember { mutableStateOf<LibraryClipThumbnail.Still>(LibraryClipThumbnail.Still.Loading) }
    // The asset `still` describes. A tile reused for another clip starts over rather than showing the previous clip's
    // frame.
    var shownAssetID by remember { mutableStateOf<String?>(null) }
    val fills = contentMode != ContentScale.Fit
    BoxWithConstraints(modifier.clipToBounds(), contentAlignment = Alignment.Center) {
        // The frame comes back covering a square: the view's longer side for a frame that fills the view, its shorter
        // side for one that fits — a clip that spans the view's width needs no more. Constraints are in pixels.
        val width = if (constraints.hasBoundedWidth) constraints.maxWidth else constraints.minWidth
        val height = if (constraints.hasBoundedHeight) constraints.maxHeight else constraints.minHeight
        val side = (if (fills) max(width, height) else min(width, height)).coerceAtLeast(1).toDouble()
        val showsBackdrop = (still as? LibraryClipThumbnail.Still.Frame)?.let { fills } ?: true
        if (showsBackdrop) {
            Box(
                Modifier
                    .fillMaxSize()
                    .background(TurnipTheme.colors.quaternarySystemFill),
            )
        }
        when (val shown = still) {
            LibraryClipThumbnail.Still.Loading -> Unit
            is LibraryClipThumbnail.Still.Frame -> Image(
                bitmap = shown.value,
                contentDescription = null,
                contentScale = contentMode,
                modifier = Modifier.fillMaxSize(),
            )
            LibraryClipThumbnail.Still.NotInPhotos -> ThumbnailGlyph(Icons.Outlined.VideocamOff)
            LibraryClipThumbnail.Still.Unavailable -> ThumbnailGlyph(Icons.Outlined.CloudOff)
        }
        LaunchedEffect(clip.exportAssetID) {
            if (shownAssetID != clip.exportAssetID) {
                still = LibraryClipThumbnail.Still.Loading
                shownAssetID = clip.exportAssetID
            }
            if (still is LibraryClipThumbnail.Still.Frame) return@LaunchedEffect
            // The gallery is a content provider: asked off the main thread.
            val asset = withContext(Dispatchers.IO) { LibraryClipMedia.asset(clip) }
            if (asset == null) {
                still = LibraryClipThumbnail.Still.NotInPhotos
                return@LaunchedEffect
            }
            val loaded = LibraryClipMedia.thumbnail(asset, pixelSize = CGSize(side, side))
            if (shownAssetID != clip.exportAssetID) return@LaunchedEffect
            val isInPhotos = loaded != null || withContext(Dispatchers.IO) { LibraryClipMedia.asset(clip) != null }
            still = LibraryClipThumbnail.still(loaded, isInPhotos = { isInPhotos })
        }
    }
}

@Composable
private fun ThumbnailGlyph(image: ImageVector) {
    Icon(
        image,
        contentDescription = null,
        tint = TurnipTheme.colors.secondary,
        modifier = Modifier.size(glyph(TurnipTheme.typography.title3)),
    )
}

/**
 * Loops a saved clip's video, muted, over its still until the first frame is ready. Plays on its own only where the
 * system allows auto-playing loops (`mayAutoplayVideoLoops`); otherwise it waits on its first frame for the play
 * button. While a cloud-only clip downloads it says so with the download's progress, and a failed download says that,
 * with a way to try again.
 *
 * [isActive] is false for a page beside the current one: its loop is built, paused.
 */
@Composable
fun LibraryClipPlayer(
    clip: LibraryClip,
    modifier: Modifier = Modifier,
    videoGravity: VideoGravity = VideoGravity.resizeAspect,
    isActive: Boolean = true,
) {
    val playback = remember { LibraryClipPlayback() }
    DisposableEffect(playback) { onDispose { playback.close() } }
    var isReady by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val active by rememberUpdatedState(isActive)
    val player = playback.player as? ExoPlayer

    LaunchedEffect(clip.exportAssetID) {
        isReady = false
        playback.load(clip, autoplay = active)
    }
    LaunchedEffect(isActive) {
        if (isActive) playback.playIfAllowed() else playback.pause()
    }

    Box(modifier) {
        if (!isReady) {
            LibraryClipThumbnail(clip = clip, modifier = Modifier.fillMaxSize())
        }
        if (player != null) {
            BareVideoPlayerView(
                player = player,
                modifier = Modifier.fillMaxSize(),
                videoGravity = videoGravity,
                onReadyForDisplay = { isReady = true },
            )
        }
        LibraryClipLoadStatus(
            phase = playback.phase,
            retry = { scope.launch { playback.load(clip, autoplay = active) } },
            modifier = Modifier.align(Alignment.Center),
        )
        if (player != null) {
            ScrimIconButton(
                systemImage = if (playback.isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                accessibilityLabel = if (playback.isPlaying) "Pause" else "Play",
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(8.dp)
                    .testTag("clip-play-pause"),
                diameter = 36.dp,
                font = TurnipTheme.typography.footnote.weight(FontWeight.Bold),
            ) {
                playback.toggle()
            }
        }
    }
}

/**
 * What a clip's video is doing before it plays, over its still: nothing while it loads from the device, the
 * download's progress while it comes from the cloud, and a failure with "Try Again". A clip whose video left the
 * gallery shows its still's own glyph instead.
 */
@Composable
fun LibraryClipLoadStatus(phase: LibraryClipPlayback.Phase, retry: () -> Unit, modifier: Modifier = Modifier) {
    when (phase) {
        is LibraryClipPlayback.Phase.Downloading -> Column(
            modifier = modifier
                .widthIn(max = 220.dp)
                .background(Color.Black.copy(alpha = 0.6f), RoundedCornerShape(12.dp))
                .padding(12.dp)
                .testTag("clip-downloading")
                .clearAndSetSemantics {
                    contentDescription = "Downloading from the cloud…"
                    stateDescription = ProfileAccessibility.downloadValue(phase.value)
                },
            verticalArrangement = Arrangement.spacedBy(8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text("Downloading from the cloud…", style = TurnipTheme.typography.footnote, color = Color.White)
            LinearProgressIndicator(
                progress = { phase.value.toFloat() },
                modifier = Modifier.fillMaxWidth(),
                color = Color.White,
                trackColor = Color.White.copy(alpha = 0.3f),
                drawStopIndicator = {},
            )
        }
        is LibraryClipPlayback.Phase.Failed -> Column(
            modifier = modifier
                .widthIn(max = 260.dp)
                .background(Color.Black.copy(alpha = 0.6f), RoundedCornerShape(12.dp))
                .padding(12.dp)
                .testTag("clip-load-failed"),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    Icons.Outlined.CloudOff,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(glyph(TurnipTheme.typography.footnote)),
                )
                Text(
                    phase.value,
                    style = TurnipTheme.typography.footnote,
                    color = Color.White,
                    textAlign = TextAlign.Center,
                )
            }
            OutlinedButton(
                onClick = retry,
                colors = ButtonDefaults.outlinedButtonColors(contentColor = Color.White),
                modifier = Modifier.testTag("clip-load-retry"),
            ) {
                Text("Try Again", style = TurnipTheme.typography.footnote.weight(FontWeight.SemiBold))
            }
        }
        LibraryClipPlayback.Phase.Loading, LibraryClipPlayback.Phase.Ready, LibraryClipPlayback.Phase.NotInPhotos ->
            Unit
    }
}
