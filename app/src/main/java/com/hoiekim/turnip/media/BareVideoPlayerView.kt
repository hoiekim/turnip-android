package com.hoiekim.turnip.media

import android.graphics.Matrix
import android.view.TextureView
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.exoplayer.ExoPlayer
import kotlin.math.max
import kotlin.math.min

/** `AVLayerVideoGravity`: how the decoded frame fills the surface's bounds. */
enum class VideoGravity {
    /** The whole frame, letterboxed (`.resizeAspect`). */
    resizeAspect,

    /** The bounds filled, the frame's overflow cropped (`.resizeAspectFill`). */
    resizeAspectFill,

    /** The frame stretched to the bounds (`.resize`). */
    resize,
}

/**
 * A video surface with no playback chrome — just the decoded frames. Surfaces that draw their own chrome or none
 * (Processing, the clip list's tiles, the editor, the expansion card) use it rather than Media3's `PlayerView`.
 *
 * Presented on a `TextureView`, which composes in SDR and tone-maps HDR frames down, so playback matches the SDR still
 * the thumbnail loader shows (see [MediaItem] with `sdrAsset`). A player renders to one surface at a time: attaching it
 * here detaches it from the surface it had.
 *
 * [onReadyForDisplay] is called on the main thread once the surface has its first frame to draw — the surface is
 * transparent until then. An expansion flight uses this to start only once the card's video surface can actually show
 * the frame it's meant to start on.
 */
@Composable
fun BareVideoPlayerView(
    player: ExoPlayer,
    modifier: Modifier = Modifier,
    videoGravity: VideoGravity = VideoGravity.resizeAspect,
    onReadyForDisplay: (() -> Unit)? = null,
) {
    val ready by rememberUpdatedState(onReadyForDisplay)
    val surface = remember { SurfaceState() }
    surface.gravity = videoGravity

    AndroidView(
        modifier = modifier,
        factory = { context ->
            TextureView(context).also { view ->
                surface.view = view
                view.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> surface.layOut() }
            }
        },
        update = { surface.layOut() },
    )

    DisposableEffect(player) {
        val view = surface.view
        if (view != null) player.setVideoTextureView(view)
        surface.videoSize = player.videoSize
        surface.layOut()
        if (player.playbackState != Player.STATE_IDLE && player.videoSize != VideoSize.UNKNOWN) {
            // A player already showing frames draws its current one onto a new surface straight away.
            view?.post { ready?.invoke() }
        }
        val listener = object : Player.Listener {
            override fun onVideoSizeChanged(videoSize: VideoSize) {
                surface.videoSize = videoSize
                surface.layOut()
            }

            override fun onRenderedFirstFrame() {
                ready?.invoke()
            }
        }
        player.addListener(listener)
        onDispose {
            player.removeListener(listener)
            if (view != null) player.clearVideoTextureView(view)
        }
    }
}

/** The texture view and what lays its frame out: the video's size and the gravity. */
private class SurfaceState {
    var view: TextureView? = null
    var videoSize: VideoSize = VideoSize.UNKNOWN
    var gravity: VideoGravity = VideoGravity.resizeAspect

    /** Scales the stretched texture back to the frame's aspect ratio, fitted or filled about the view's center. */
    fun layOut() {
        val view = view ?: return
        val width = view.width.toFloat()
        val height = view.height.toFloat()
        val size = videoSize
        if (width <= 0 || height <= 0 || size.width <= 0 || size.height <= 0) {
            view.setTransform(null)
            return
        }
        val videoAspect = size.width * size.pixelWidthHeightRatio / size.height
        // The texture fills the view, so the frame arrives stretched to it: undo the stretch on one axis.
        val viewAspect = width / height
        val scaleX: Float
        val scaleY: Float
        when (gravity) {
            VideoGravity.resize -> {
                scaleX = 1f
                scaleY = 1f
            }
            VideoGravity.resizeAspect -> {
                scaleX = min(1f, videoAspect / viewAspect)
                scaleY = min(1f, viewAspect / videoAspect)
            }
            VideoGravity.resizeAspectFill -> {
                scaleX = max(1f, videoAspect / viewAspect)
                scaleY = max(1f, viewAspect / videoAspect)
            }
        }
        view.setTransform(Matrix().apply { setScale(scaleX, scaleY, width / 2, height / 2) })
    }
}
