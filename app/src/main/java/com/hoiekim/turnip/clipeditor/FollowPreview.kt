package com.hoiekim.turnip.clipeditor

import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.VectorConverter
import androidx.compose.foundation.layout.Spacer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalView
import androidx.core.graphics.withMatrix
import com.hoiekim.turnip.foundation.CGAffineTransform
import com.hoiekim.turnip.foundation.CGFloat
import com.hoiekim.turnip.foundation.CGPoint
import com.hoiekim.turnip.foundation.CGRect
import com.hoiekim.turnip.foundation.CGSize
import com.hoiekim.turnip.foundation.TimeInterval
import com.hoiekim.turnip.media.VideoTrackGeometry
import kotlinx.coroutines.flow.first
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * How the preview draws one frame: the picture shifted, in the source's displayed pixels, so that the framing's
 * center lands on the clip's crop center, then zoomed and turned about it — the order a follow crop is exported in
 * (`ClipExportTransform.make(followCrop:…)`).
 */
data class PreviewFraming(
    val shift: CGPoint,
    /** [CropAdjustment.scale]'s meaning. */
    val scale: CGFloat,
    val rotationRadians: Double,
) {
    companion object {
        val identity = PreviewFraming(shift = CGPoint.zero, scale = 1.0, rotationRadians = 0.0)
    }
}

/**
 * A follow crop's movement in the editor's preview: how the picture is drawn at each frame the player can show — the
 * crop's center at that frame moved onto the clip's crop center, at that frame's zoom and turn.
 *
 * It steps once per source frame, on the frame's own presentation time: the preview draws the picture with the frame
 * it shows (`EditorPlayerView`).
 *
 * `frames` are the presentation times across the crop's moving span (`VideoFrameTimes.frames(across:)`); a crop
 * that never moves has no steps.
 */
class FollowPan(crop: FollowCrop, cropCenter: CGPoint, frames: List<TimeInterval>) {
    /** One step: from the frame presented at `time` on, the picture is drawn with `framing`. */
    data class Step(val time: TimeInterval, val framing: PreviewFraming)

    /** The framing before the first step. */
    val initial: PreviewFraming

    /** Each step's frame time and the framing from then on, in time order. */
    val steps: List<Step>

    init {
        val path = crop.path
        fun framing(time: TimeInterval): PreviewFraming {
            val framing = path.framing(time)
            return PreviewFraming(
                shift = CGPoint(cropCenter.x - framing.center.x, cropCenter.y - framing.center.y),
                scale = framing.scale,
                rotationRadians = framing.rotationRadians,
            )
        }
        initial = framing(path.movingSpan?.start ?: 0.0)
        steps = if (path.movingSpan == null) emptyList() else frames.map { Step(it, framing(it)) }
    }

    fun framing(time: TimeInterval): PreviewFraming = steps.lastOrNull { it.time <= time }?.framing ?: initial

    override fun equals(other: Any?): Boolean =
        other is FollowPan && initial == other.initial && steps == other.steps

    override fun hashCode(): Int = 31 * initial.hashCode() + steps.hashCode()

    override fun toString(): String = "FollowPan(initial=$initial, steps=${steps.size})"
}

/**
 * How much of each pan the preview draws, keyed by the pan's generation ([PreviewPanBlend.pans]). At rest one
 * generation has all of it; an ease (`docs/UIUX.md` § "An automatic change moves, it never cuts") hands it to a new
 * generation along the view's animation of this value, so the pan, the zoom and the turn move onto the new
 * generation's by the same curve on the same frame — an ease that interrupts another included, since the weights
 * add the way SwiftUI adds the animations of a vector value (`VectorArithmetic` on iOS; the Compose view animates
 * the weights the same way, by adding what each ease has yet to travel).
 *
 * Immutable: Swift's in-place `scale(by:)` is [scaled], which returns the scaled weights.
 */
class PreviewPanWeights(values: Map<Int, Double> = emptyMap()) {
    /** A missing generation weighs nothing. */
    val values: Map<Int, Double> = values.filterValues { it != 0.0 }

    operator fun plus(rhs: PreviewPanWeights): PreviewPanWeights = PreviewPanWeights(merged(rhs.values))

    operator fun minus(rhs: PreviewPanWeights): PreviewPanWeights =
        PreviewPanWeights(merged(rhs.values.mapValues { -it.value }))

    /** These weights, each multiplied by `rhs`. */
    fun scaled(rhs: Double): PreviewPanWeights = PreviewPanWeights(values.mapValues { it.value * rhs })

    val magnitudeSquared: Double get() = values.values.fold(0.0) { sum, value -> sum + value * value }

    private fun merged(other: Map<Int, Double>): Map<Int, Double> {
        val merged = LinkedHashMap(values)
        for ((generation, value) in other) {
            merged[generation] = (merged[generation]?.let { it + value }) ?: value
        }
        return merged
    }

    override fun equals(other: Any?): Boolean = other is PreviewPanWeights && values == other.values

    override fun hashCode(): Int = values.hashCode()

    override fun toString(): String = "PreviewPanWeights($values)"

    companion object {
        val zero: PreviewPanWeights get() = PreviewPanWeights()
    }
}

/**
 * What the preview draws the picture with: a blend of follow pans, a missing one meaning the unshifted frame, before
 * the follow crop is in hand. Each frame's framing is worked out at the frame's own presentation time, so the pan,
 * the zoom and the turn never step on a different refresh from their frame.
 *
 * The blend weighs each generation's shift, zoom and turn and adds them up, so an ease ([PreviewPanWeights]) moves
 * all three along the view's curve together.
 */
data class PreviewPanBlend(
    /** The pans by generation; a generation without one draws the unshifted frame. */
    val pans: Map<Int, FollowPan>,
    val weights: PreviewPanWeights,
) {
    /**
     * The picture's framing for the frame presented at `time`, with a live pinch's `gestureScale` and a live turn's
     * `gestureRotation` on top; the framing keeps its center through both.
     */
    fun framing(time: TimeInterval, gestureScale: CGFloat = 1.0, gestureRotation: Double = 0.0): PreviewFraming {
        var shiftX = 0.0
        var shiftY = 0.0
        var scale = 0.0
        var rotation = 0.0
        var weight = 0.0
        for ((generation, share) in weights.values) {
            val framing = pans[generation]?.framing(time) ?: PreviewFraming.identity
            shiftX += framing.shift.x * share
            shiftY += framing.shift.y * share
            scale += framing.scale * gestureScale * share
            rotation += (framing.rotationRadians + gestureRotation) * share
            weight += share
        }
        // An ease's weights add up to one; this only keeps rounding off the zoom.
        if (!(weight > 1e-9)) return PreviewFraming.identity
        return PreviewFraming(
            shift = CGPoint(shiftX / weight, shiftY / weight),
            scale = scale / weight,
            rotationRadians = rotation / weight,
        )
    }
}

/**
 * The editor's video frames, handed to the views that show them ([EditorPlayerView]) — the editor's stage and the
 * expansion flight's card — so each draws a frame with the framing for that frame's own presentation time.
 *
 * On iOS the frames are taken off the player item one display refresh at a time (`AVPlayerItemVideoOutput`) and shown
 * in a layer of the app's own, in the same Core Animation transaction as their pan, zoom and turn. Here the player
 * decodes into the [PreviewCompositor]'s surface, which draws each frame upright, tone mapped if HDR, ahead of the
 * display; the views step through those frames once per display frame ([step]) and draw the one due at the refresh
 * they prepare, with its framing, in the same Compose frame. A mismatch between the two would otherwise show as the
 * picture stepping a refresh before or after its pan (`docs/DESIGN.md` step 6, "Editor preview").
 *
 * The compositor is made when the first view registers and kept until [release]: the JVM tests, which show no
 * frames, never make one.
 */
class PreviewFrames {
    /** The frame shown now, with its presentation time on the item's clock; `null` before the first. */
    var latest: PreviewCompositorFrame? by mutableStateOf(null)
        private set

    @Volatile private var player: EditorPlayer? = null
    private var compositor: PreviewCompositor? = null
    private var track: VideoTrackGeometry? = null
    private var views = 0
    private var isReleased = false

    /** Set by [showStill]: the frames are one still, and no compositor is made to draw any others. */
    private var isStill = false

    /** Frames drawn ahead of their refresh, in release order. */
    private val pending = ArrayDeque<PreviewCompositorFrame>()

    /**
     * The frames [latest] replaced, newest first, kept until replaced in turn: the render thread may still be drawing
     * one when the next arrives.
     */
    private val held = ArrayDeque<PreviewCompositorFrame>()
    private val times = FrameTimes()

    /** Takes frames from `player`'s item from now on (iOS's `attach(to:)`). */
    fun attach(player: EditorPlayer) {
        this.player?.let { attached ->
            attached.setFrameListener(null)
            if (compositor != null) attached.setVideoSurface(null)
        }
        this.player = player
        times.clear()
        player.setFrameListener(times::record)
        compositor?.let { connect(player, it) }
    }

    /**
     * A view showing the frames, from its first composition until it leaves ([unregister]): the first makes the
     * compositor and hands the player its surface. Main thread.
     */
    fun register() {
        views += 1
        if (compositor == null && !isReleased && !isStill) {
            val made = PreviewCompositor(
                colorInfo = { player?.videoColorInfo },
                presentationTime = { times.time(it) ?: player?.currentTime ?: 0.0 },
                onFrame = ::receive,
            )
            compositor = made
            track?.let { made.setRenderSize(renderSize(it)) }
            player?.let { connect(it, made) }
        }
    }

    fun unregister() {
        views = max(views - 1, 0)
    }

    /** Draws the frames for `track` ([renderSize]) from now on: what the views know once media info has loaded. */
    fun compose(track: VideoTrackGeometry) {
        if (track == this.track) return
        this.track = track
        compositor?.setRenderSize(renderSize(track))
    }

    /**
     * Shows the newest frame due by the display refresh after `frameTimeNanos` (a Compose frame's time), which the
     * frame drawn now reaches the screen on, if it's new. Each view calls it once per display frame; calling it again
     * for the same frame changes nothing.
     */
    fun step(frameTimeNanos: Long, refreshNanos: Long) {
        var due: PreviewCompositorFrame? = null
        while (pending.isNotEmpty()) {
            val next = pending.first()
            val ahead = next.releaseNanos - frameTimeNanos
            // A frame stamped further ahead than the player ever draws one isn't on the display's clock: shown now.
            if (ahead > refreshNanos && ahead < maximumLead) break
            due?.close()
            due = pending.removeFirst()
        }
        due?.let(::show)
    }

    /**
     * Shows [bitmap] as the frame at [time] from now on, with no player or compositor behind it: the Play listing's
     * screenshots (marketing/play-store/) render the editor on the JVM, where nothing decodes video. Main thread.
     */
    internal fun showStill(bitmap: Bitmap, time: TimeInterval) {
        isStill = true
        show(PreviewCompositorFrame(bitmap, time, releaseNanos = 0, isToneMapped = false, image = null))
    }

    /** Lets go of the compositor and every frame, for good: the editor has closed. Main thread. */
    fun release() {
        isReleased = true
        player?.setFrameListener(null)
        player = null
        compositor?.release()
        compositor = null
        (pending + held).forEach { it.close() }
        pending.clear()
        held.clear()
        latest?.close()
        latest = null
    }

    /**
     * Hands `player` the compositor's surface. A paused player has drawn its frame into the surface it had, so it
     * seeks to that frame again to draw it into this one.
     */
    private fun connect(player: EditorPlayer, compositor: PreviewCompositor) {
        player.setVideoSurface(compositor.surface)
        val time = player.currentTime
        if (time != null && player.rate == 0.0) player.seek(time)
    }

    /** A frame the compositor drew, on the main thread: due at its refresh, or at once with no view stepping. */
    private fun receive(frame: PreviewCompositorFrame) {
        if (isReleased) {
            frame.close()
            return
        }
        if (views == 0) {
            show(frame)
            return
        }
        pending.addLast(frame)
        while (pending.size > maximumPending) pending.removeFirst().close()
    }

    private fun show(frame: PreviewCompositorFrame) {
        latest?.let { held.addFirst(it) }
        while (held.size > 2) held.removeLast().close()
        latest = frame
    }

    /**
     * The presentation times of the frames the player has released lately, by the `System.nanoTime()` each is due
     * on screen at: the player reports them on its own thread as each frame goes to the compositor, which reads them
     * back by the frame's timestamp.
     */
    private class FrameTimes {
        private val releases = LongArray(capacity)
        private val times = DoubleArray(capacity)
        private var count = 0
        private var next = 0

        @Synchronized
        fun record(time: TimeInterval, releaseNanos: Long) {
            releases[next] = releaseNanos
            times[next] = time
            next = (next + 1) % capacity
            count = min(count + 1, capacity)
        }

        /** The time of the frame released nearest `releaseNanos`, within a millisecond; `null` for none. */
        @Synchronized
        fun time(releaseNanos: Long): TimeInterval? {
            var best: TimeInterval? = null
            var bestDistance = tolerance
            for (index in 0 until count) {
                val distance = abs(releases[index] - releaseNanos)
                if (distance <= bestDistance) {
                    best = times[index]
                    bestDistance = distance
                }
            }
            return best
        }

        @Synchronized
        fun clear() {
            count = 0
            next = 0
        }

        private companion object {
            const val capacity = 32
            const val tolerance = 1_000_000L
        }
    }

    companion object {
        /**
         * The frames are drawn no larger than this on their long side: past it, the preview can't show the detail
         * at the editor's zoom range, and the buffers are held in the app.
         */
        const val maximumDimension: CGFloat = 1920.0

        /**
         * Frames waiting for their refresh: the player releases a frame up to 50 ms ahead of it (ExoPlayer's
         * `MediaCodecVideoRenderer`), three refreshes at 60 Hz, and one more while the next is drawn.
         */
        private const val maximumPending = 4

        /** The furthest ahead of the display a frame can be stamped and still be on its clock. */
        private const val maximumLead = 500_000_000L

        /**
         * The size the editor's frames are drawn at (iOS's `composition(track:trackID:duration:frameRate:isHDR:)`,
         * whose render size this is): the displayed frame, within [maximumDimension], rounded to whole pixels. The
         * player's decoder already turns each frame upright, so the size is all a composition has to say; whether a
         * frame is tone mapped is decided by its own colour ([PreviewCompositor.shader]).
         */
        fun renderSize(track: VideoTrackGeometry): CGSize {
            val size = track.displayedSize
            val scale = min(1.0, maximumDimension / max(max(size.width, size.height), 1.0))
            return CGSize(swiftRounded(size.width * scale), swiftRounded(size.height * scale))
        }
    }
}

/**
 * The editor's video: the frames [PreviewFrames] hands it, each drawn with the framing for its own presentation time
 * ([PreviewPanBlend]) — shifted, zoomed and turned about the clip's crop center — laid out so the unshifted frame sits
 * exactly on the view's bounds. Shared by the editor's stage and the expansion flight's card.
 *
 * `pan`'s weights are animated here, as SwiftUI animates the iOS view's `animatableData`: each change eases in over
 * [ClipEditorViewModel.fitAnimation], added to any ease still running ([PreviewPanWeights]), and every step is drawn
 * on the frame on screen in the same Compose frame.
 *
 * @param track The source track's geometry, for the frame's displayed size; `null` until media info has loaded.
 * @param cropCenter The clip's crop center, in displayed pixels: what the picture zooms and turns about.
 * @param gestureScale A live pinch, drawn on top of the framing until it commits (`CropGestureSurface`).
 * @param gestureRotation A live turn, in radians.
 */
@Composable
fun EditorPlayerView(
    frames: PreviewFrames,
    track: VideoTrackGeometry?,
    cropCenter: CGPoint,
    pan: PreviewPanBlend,
    modifier: Modifier = Modifier,
    gestureScale: CGFloat = 1.0,
    gestureRotation: Double = 0.0,
    onReadyForDisplay: (() -> Unit)? = null,
) {
    val weights = rememberEasedWeights(pan.weights)
    val view = LocalView.current
    DisposableEffect(frames) {
        frames.register()
        onDispose { frames.unregister() }
    }
    LaunchedEffect(frames, track) {
        track?.let(frames::compose)
    }
    LaunchedEffect(frames) {
        val rate = view.display?.refreshRate?.takeIf { it > 0f } ?: 60f
        val refreshNanos = (1_000_000_000L / rate).toLong()
        while (true) {
            withFrameNanos { frames.step(it, refreshNanos) }
        }
    }
    val ready by rememberUpdatedState(onReadyForDisplay)
    LaunchedEffect(frames) {
        snapshotFlow { frames.latest != null }.first { it }
        ready?.invoke()
    }
    val paint = remember { Paint(Paint.FILTER_BITMAP_FLAG) }
    Spacer(
        modifier.drawBehind {
            val frame = frames.latest ?: return@drawBehind
            val geometry = track ?: return@drawBehind
            val drawing = EditorPlayerDrawing(
                pan = PreviewPanBlend(pans = pan.pans, weights = weights.value),
                cropCenter = cropCenter,
                gestureScale = gestureScale,
                gestureRotation = gestureRotation,
            )
            // Drawn with the framing a hair past the frame's time, so a rounding below the frame's own time never
            // draws it with the step before.
            val placement = EditorVideoPlacement(
                track = geometry,
                bounds = CGRect(0.0, 0.0, size.width.toDouble(), size.height.toDouble()),
                cropCenter = cropCenter,
                framing = drawing.framing(frame.time + 0.0005),
            )
            drawIntoCanvas { canvas ->
                canvas.nativeCanvas.withMatrix(placement.matrix()) {
                    drawBitmap(frame.bitmap, null, RectF(0f, 0f, size.width, size.height), paint)
                }
            }
        },
    )
}

/**
 * The layer transform [EditorVideoPlacement] describes, as a canvas matrix: a point of the layer's bounds moved by
 * [EditorVideoPlacement.transform] about the anchor point, which lands on [EditorVideoPlacement.position].
 */
private fun EditorVideoPlacement.matrix(): Matrix {
    val t = transform
    return Matrix().apply {
        setValues(
            floatArrayOf(
                t.a.toFloat(), t.c.toFloat(), t.tx.toFloat(),
                t.b.toFloat(), t.d.toFloat(), t.ty.toFloat(),
                0f, 0f, 1f,
            ),
        )
        preTranslate(-(anchorPoint.x * bounds.width).toFloat(), -(anchorPoint.y * bounds.height).toFloat())
        postTranslate(position.x.toFloat(), position.y.toFloat())
    }
}

/**
 * `target` as SwiftUI animates a `VectorArithmetic` value: each change eases in over
 * [ClipEditorViewModel.fitAnimation], and an ease that interrupts another adds to it, each moving what it has yet to
 * travel — the weights always add up to the target's sum, one. Snaps under the system's Remove animations.
 */
@Composable
private fun rememberEasedWeights(target: PreviewPanWeights): State<PreviewPanWeights> {
    val ease = remember { WeightsEase(target) }
    LaunchedEffect(target) {
        val animates = (coroutineContext[MotionDurationScale]?.scaleFactor ?: 1f) > 0f
        ease.retarget(target, withFrameNanos { it }, animates)
        while (ease.step(withFrameNanos { it })) {
            // Steps once per frame until every ease has run its course.
        }
    }
    return ease.value
}

/** The eases [rememberEasedWeights] runs: each change of target, and when it began. */
private class WeightsEase(initial: PreviewPanWeights) {
    val value = mutableStateOf(initial)
    private var target = initial
    private val eases = mutableListOf<Pair<PreviewPanWeights, Long>>()
    private val spec = ClipEditorViewModel.fitAnimation.vectorize(Float.VectorConverter)
    private val start = AnimationVector1D(0f)
    private val end = AnimationVector1D(1f)
    private val duration = spec.getDurationNanos(start, end, start)

    fun retarget(new: PreviewPanWeights, now: Long, animates: Boolean) {
        if (new == target) return
        if (animates) eases += (new - target) to now else eases.clear()
        target = new
        step(now)
    }

    /** Sets [value] for the frame at `now`; whether an ease is still running. */
    fun step(now: Long): Boolean {
        eases.removeAll { now - it.second >= duration }
        var weights = target
        for ((delta, began) in eases) {
            val progress = spec.getValueFromNanos(now - began, start, end, start).value.toDouble()
            weights -= delta.scaled(1.0 - progress)
        }
        value.value = weights
        return eases.isNotEmpty()
    }
}

/**
 * What `EditorPlayerView` draws its frames with: the blend of framings, the crop center they zoom and turn about,
 * and a live pinch and turn.
 */
data class EditorPlayerDrawing(
    val pan: PreviewPanBlend,
    val cropCenter: CGPoint,
    val gestureScale: CGFloat = 1.0,
    val gestureRotation: Double = 0.0,
) {
    /** The framing for the frame presented at `time`; before any frame, the blend at time zero. */
    fun framing(time: TimeInterval?): PreviewFraming =
        pan.framing(time ?: 0.0, gestureScale = gestureScale, gestureRotation = gestureRotation)
}

/**
 * Where the editor's video layer goes in its view, and how it is drawn: the upright frame (as the compositor draws
 * it) the size of the view, so the unshifted frame fills the view's bounds, then shifted by the framing's shift
 * (displayed pixels, at the view's points per displayed pixel) and zoomed and turned about the crop center.
 */
data class EditorVideoPlacement(
    val bounds: CGRect,
    /** The crop center, as a fraction of the layer's bounds: what the transform turns about. */
    val anchorPoint: CGPoint,
    /** The crop center in the view. */
    val position: CGPoint,
    val transform: CGAffineTransform,
) {
    companion object {
        /** Swift's `init(track:bounds:cropCenter:framing:)`; `bounds` is the view's. */
        operator fun invoke(
            track: VideoTrackGeometry,
            bounds: CGRect,
            cropCenter: CGPoint,
            framing: PreviewFraming,
        ): EditorVideoPlacement {
            val displayed = track.displayedSize
            val scale = if (displayed.width > 0) bounds.width / displayed.width else 0.0
            val anchorPoint = if (displayed.width > 0 && displayed.height > 0) {
                CGPoint(cropCenter.x / displayed.width, cropCenter.y / displayed.height)
            } else {
                CGPoint(0.5, 0.5)
            }
            return EditorVideoPlacement(
                bounds = CGRect(CGPoint.zero, bounds.size),
                anchorPoint = anchorPoint,
                position = CGPoint(
                    bounds.minX + anchorPoint.x * bounds.width,
                    bounds.minY + anchorPoint.y * bounds.height,
                ),
                transform = CGAffineTransform.translation(framing.shift.x * scale, framing.shift.y * scale)
                    .concatenating(CGAffineTransform.scale(framing.scale, framing.scale))
                    .concatenating(CGAffineTransform.rotation(framing.rotationRadians)),
            )
        }
    }
}
