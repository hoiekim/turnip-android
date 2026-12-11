package com.hoiekim.turnip.clipeditor

import androidx.core.net.toUri
import com.hoiekim.turnip.media.AVURLAsset
import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.os.Handler
import android.os.Looper
import android.view.Surface
import androidx.annotation.OptIn
import androidx.media3.common.ColorInfo
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import com.hoiekim.turnip.foundation.AppEnvironment
import com.hoiekim.turnip.foundation.CGAffineTransform
import com.hoiekim.turnip.foundation.CGSize
import com.hoiekim.turnip.foundation.TimeInterval
import com.hoiekim.turnip.media.VideoFrameTimes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume
import kotlin.math.max
import kotlin.math.roundToLong

// The clip editor's platform seams, with no Swift file of their own: on iOS `ClipEditorViewModel` holds an
// `AVPlayer` and reads the asset through `AVAsset`'s loads. Here the view model talks to an [EditorPlayer] and an
// [EditorMedia], which the app implements with ExoPlayer and `MediaExtractor` and the JVM tests fake, the way the
// iOS tests stand a `/dev/null` asset in for a movie.

/**
 * The editor's player: what `ClipEditorViewModel` asks of iOS's `AVPlayer`. One item at a time, the video at the
 * asset URI the view model was opened with (`ClipEditorSource.asset`).
 */
interface EditorPlayer {
    /** The current item's time, `null` with no item (`AVPlayer.currentTime()` not numeric). */
    val currentTime: TimeInterval?

    /** The playback rate: 0 while paused, and once the item has played out, as `AVPlayer.rate` reads. */
    val rate: Double

    var isMuted: Boolean

    /** Whether an item is attached (`AVPlayer.currentItem != nil`). */
    val hasItem: Boolean

    /**
     * Attaches the video at `asset` as the current item, shown in standard range (iOS's `AVPlayerItem(sdrAsset:)`;
     * the preview's compositor tone maps an HDR take's frames, `PreviewCompositor`).
     */
    fun replaceCurrentItem(asset: String)

    fun play()

    fun pause()

    /** Seeks exactly to `time` (`seek(to:toleranceBefore: .zero, toleranceAfter: .zero)`), without waiting. */
    fun seek(time: TimeInterval)

    /** Seeks exactly to `time` and returns once the player has that frame. */
    suspend fun seekAndWait(time: TimeInterval)

    /**
     * Calls `block` with the item's time every `interval` while it plays, and when the time jumps, on the main
     * thread (`addPeriodicTimeObserver(forInterval:queue:using:)`). Closing the result removes the observer.
     */
    fun addPeriodicTimeObserver(interval: TimeInterval, block: (TimeInterval) -> Unit): AutoCloseable

    /**
     * Calls `block` on the main thread each time the item plays out to its end, after which the player has paused
     * itself (`AVPlayerItem.didPlayToEndTimeNotification`). Closing the result removes the observer.
     */
    fun addDidPlayToEndObserver(block: () -> Unit): AutoCloseable

    /**
     * Hands `listener` each video frame's presentation time and the `System.nanoTime()` it reaches the surface at,
     * on the player's own thread, as the frame is about to be shown (`PreviewFrames`); `null` stops it.
     */
    fun setFrameListener(listener: ((time: TimeInterval, releaseNanos: Long) -> Unit)?)

    /**
     * Decodes the item's video into `surface` (`PreviewCompositor.surface`), `null` for none: iOS's
     * `AVPlayerItemVideoOutput`, which `PreviewFrames.attach(to:)` adds to the item. A player that shows no video
     * (the JVM tests') ignores it.
     */
    fun setVideoSurface(surface: Surface?) {}

    /**
     * The colour of the video frames being shown — the transfer an HDR take's frames are tone mapped by
     * (`PreviewCompositor`) — read on any thread; `null` before the first frame, or for a player that shows none.
     */
    val videoColorInfo: ColorInfo? get() = null

    /** Lets go of the decoders; the player is unusable after. */
    fun release()
}

/**
 * [EditorPlayer] on Media3's ExoPlayer, created on the main thread. The editor's views show its frames through
 * `PreviewFrames`, which hands it the compositor's surface ([setVideoSurface]).
 */
@OptIn(UnstableApi::class)
class ExoEditorPlayer(context: Context = AppEnvironment.appContext) : EditorPlayer {
    val exoPlayer: ExoPlayer = ExoPlayer.Builder(context).build()
    private val main = Handler(Looper.getMainLooper())

    @Volatile private var frameListener: ((time: TimeInterval, releaseNanos: Long) -> Unit)? = null

    @Volatile override var videoColorInfo: ColorInfo? = null
        private set

    init {
        // One listener for the item's whole life, on the playback thread: it notes each frame's colour, as the
        // decoder reports it, before the frame reaches the surface, and hands its timing on.
        exoPlayer.setVideoFrameMetadataListener { presentationTimeUs, releaseTimeNs, format, mediaFormat ->
            videoColorInfo = colorInfo(format.colorInfo, mediaFormat)
            frameListener?.invoke(presentationTimeUs / 1_000_000.0, releaseTimeNs)
        }
    }

    override val currentTime: TimeInterval?
        get() = if (exoPlayer.currentMediaItem == null) null else exoPlayer.currentPosition / 1000.0

    override val rate: Double
        get() {
            val playing = exoPlayer.playWhenReady &&
                exoPlayer.playbackState != Player.STATE_ENDED &&
                exoPlayer.playbackState != Player.STATE_IDLE
            return if (playing) exoPlayer.playbackParameters.speed.toDouble() else 0.0
        }

    override var isMuted: Boolean
        get() = exoPlayer.volume == 0f
        set(value) {
            exoPlayer.volume = if (value) 0f else 1f
        }

    override val hasItem: Boolean get() = exoPlayer.currentMediaItem != null

    override fun replaceCurrentItem(asset: String) {
        exoPlayer.setMediaItem(MediaItem.fromUri(asset))
        exoPlayer.prepare()
    }

    override fun play() = exoPlayer.play()

    override fun pause() = exoPlayer.pause()

    override fun seek(time: TimeInterval) {
        if (!hasItem) return
        exoPlayer.seekTo(max((time * 1000).roundToLong(), 0))
    }

    override suspend fun seekAndWait(time: TimeInterval) {
        if (!hasItem) return
        suspendCancellableCoroutine { continuation ->
            val listener = object : Player.Listener {
                override fun onEvents(player: Player, events: Player.Events) {
                    val settled = events.containsAny(
                        Player.EVENT_POSITION_DISCONTINUITY,
                        Player.EVENT_PLAYBACK_STATE_CHANGED,
                    ) && player.playbackState != Player.STATE_BUFFERING
                    if (settled && continuation.isActive) {
                        player.removeListener(this)
                        continuation.resume(Unit)
                    }
                }
            }
            exoPlayer.addListener(listener)
            continuation.invokeOnCancellation { main.post { exoPlayer.removeListener(listener) } }
            seek(time)
            if (exoPlayer.playbackState == Player.STATE_IDLE) {
                exoPlayer.removeListener(listener)
                continuation.resume(Unit)
            }
        }
    }

    override fun addPeriodicTimeObserver(interval: TimeInterval, block: (TimeInterval) -> Unit): AutoCloseable {
        val period = max((interval * 1000).roundToLong(), 1)
        var last: Long? = null
        val tick = object : Runnable {
            override fun run() {
                if (hasItem) {
                    val position = exoPlayer.currentPosition
                    if (exoPlayer.isPlaying || position != last) {
                        last = position
                        block(position / 1000.0)
                    }
                }
                main.postDelayed(this, period)
            }
        }
        main.postDelayed(tick, period)
        return AutoCloseable { main.removeCallbacks(tick) }
    }

    override fun addDidPlayToEndObserver(block: () -> Unit): AutoCloseable {
        val listener = object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_ENDED) block()
            }
        }
        exoPlayer.addListener(listener)
        return AutoCloseable { exoPlayer.removeListener(listener) }
    }

    override fun setFrameListener(listener: ((time: TimeInterval, releaseNanos: Long) -> Unit)?) {
        frameListener = listener
    }

    override fun setVideoSurface(surface: Surface?) {
        exoPlayer.setVideoSurface(surface)
    }

    override fun release() {
        setFrameListener(null)
        exoPlayer.release()
    }

    private companion object {
        /**
         * The frame's colour: the track's own as Media3 parsed it, or else what the decoder's output format says.
         */
        fun colorInfo(track: ColorInfo?, output: MediaFormat?): ColorInfo? {
            if (track != null && track.colorTransfer != Format.NO_VALUE) return track
            if (output == null || !output.containsKey(MediaFormat.KEY_COLOR_TRANSFER)) return track
            return ColorInfo.Builder()
                .setColorTransfer(output.getInteger(MediaFormat.KEY_COLOR_TRANSFER))
                .setColorRange(
                    if (output.containsKey(MediaFormat.KEY_COLOR_RANGE)) {
                        output.getInteger(MediaFormat.KEY_COLOR_RANGE)
                    } else {
                        Format.NO_VALUE
                    },
                )
                .build()
        }
    }
}

/**
 * The asset's media info `ClipEditorViewModel.prepare()` loads: its duration, the video track's encoded size and
 * orientation (`AVAssetTrack.naturalSize` / `preferredTransform`), and its nominal frame rate (0 when the file
 * doesn't say). iOS also reads whether the track is HDR, for the preview's composition; here the compositor reads it
 * off each frame's colour as it is decoded (`EditorPlayer.videoColorInfo`).
 */
data class EditorMediaInfo(
    val duration: TimeInterval,
    val naturalSize: CGSize,
    val preferredTransform: CGAffineTransform,
    val frameRate: Double,
)

/** What the editor reads off the video file at `asset`, as iOS reads it through `AVAsset`'s loads. */
interface EditorMedia {
    /** The asset's media info, or `null` when it has no readable video track (`failedToLoad`). */
    suspend fun mediaInfo(asset: String): EditorMediaInfo?

    /** The source's real frame times over `range` (`VideoFrameTimes.load(from:over:)`), or `null` when unreadable. */
    suspend fun frameTimes(asset: String, range: ClosedFloatingPointRange<Double>): VideoFrameTimes?
}

/** [EditorMedia] on the device: `MediaExtractor` for the track, `VideoFrameTimes` for the frame times. */
object DeviceEditorMedia : EditorMedia {
    override suspend fun mediaInfo(asset: String): EditorMediaInfo? = withContext(Dispatchers.IO) {
        val extractor = MediaExtractor()
        try {
            extractor.setAssetSource(asset)
            var duration = 0L
            var video: MediaFormat? = null
            for (index in 0 until extractor.trackCount) {
                val format = extractor.getTrackFormat(index)
                if (format.containsKey(MediaFormat.KEY_DURATION)) {
                    duration = max(duration, format.getLong(MediaFormat.KEY_DURATION))
                }
                val mime = format.getString(MediaFormat.KEY_MIME) ?: continue
                if (video == null && mime.startsWith("video/")) video = format
            }
            val format = video ?: return@withContext null
            val width = format.integer(MediaFormat.KEY_WIDTH) ?: 0
            val height = format.integer(MediaFormat.KEY_HEIGHT) ?: 0
            if (width <= 0 || height <= 0 || duration <= 0) return@withContext null
            // The container writes the rate as an integer or a float, whichever its muxer chose.
            val frameRate = format.integer(MediaFormat.KEY_FRAME_RATE)?.toDouble()
                ?: runCatching { format.getFloat(MediaFormat.KEY_FRAME_RATE).toDouble() }.getOrDefault(0.0)
            EditorMediaInfo(
                duration = duration / 1_000_000.0,
                naturalSize = CGSize(width.toDouble(), height.toDouble()),
                preferredTransform = preferredTransform(
                    format.integer(MediaFormat.KEY_ROTATION) ?: 0,
                    width.toDouble(),
                    height.toDouble(),
                ),
                frameRate = frameRate,
            )
        } catch (e: Exception) {
            null
        } finally {
            extractor.release()
        }
    }

    override suspend fun frameTimes(asset: String, range: ClosedFloatingPointRange<Double>): VideoFrameTimes? =
        VideoFrameTimes.load(AVURLAsset.of(asset), range)

    private fun MediaFormat.integer(key: String): Int? =
        if (containsKey(key)) runCatching { getInteger(key) }.getOrNull() else null

    /**
     * The track's orientation as iOS writes it: the transform that turns the encoded `width`×`height` frame upright,
     * for the clockwise `rotation` in degrees Android's container metadata gives.
     */
    fun preferredTransform(rotation: Int, width: Double, height: Double): CGAffineTransform =
        when (((rotation % 360) + 360) % 360) {
            90 -> CGAffineTransform(0.0, 1.0, -1.0, 0.0, height, 0.0)
            180 -> CGAffineTransform(-1.0, 0.0, 0.0, -1.0, width, height)
            270 -> CGAffineTransform(0.0, -1.0, 1.0, 0.0, 0.0, width)
            else -> CGAffineTransform.identity
        }
}

/** Opens the video at `asset`: a `content://` or `file://` URI, or a plain file path. */
internal fun MediaExtractor.setAssetSource(asset: String) {
    val uri = asset.toUri()
    when (uri.scheme) {
        null, "" -> setDataSource(asset)
        "file" -> setDataSource(uri.path ?: asset)
        else -> setDataSource(AppEnvironment.appContext, uri, null)
    }
}

/** Opens the video at `asset`: a `content://` or `file://` URI, or a plain file path. */
internal fun MediaMetadataRetriever.setAssetSource(asset: String) {
    val uri = asset.toUri()
    when (uri.scheme) {
        null, "" -> setDataSource(asset)
        "file" -> setDataSource(uri.path ?: asset)
        else -> setDataSource(AppEnvironment.appContext, uri)
    }
}
