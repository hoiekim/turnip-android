package com.hoiekim.turnip.clipeditor

import android.os.Handler
import android.os.Looper
import com.hoiekim.turnip.foundation.CGAffineTransform
import com.hoiekim.turnip.foundation.CGFloat
import com.hoiekim.turnip.foundation.CGPoint
import com.hoiekim.turnip.foundation.CGRect
import com.hoiekim.turnip.foundation.TimeInterval
import com.hoiekim.turnip.media.VideoTrackGeometry

// `PreviewCompositor.swift` is not ported, and `PreviewFrames.composition(…)` with it: on iOS the editor's frames are
// drawn upright and tone mapped by an `AVVideoComposition` (an in-app compositor for an HDR take), because the
// frames are taken off the player item and shown in a layer of the app's own. ExoPlayer renders the decoded frames
// to its surface itself, upright, and tone maps an HDR take for a standard-range display on its own, so there is
// no composition to build. `FollowPreviewTests`' three composition and compositor tests are dropped with them.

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
 * The editor's video frames' timing, handed to the views that show them (`EditorPlayerView`) — the editor's stage and
 * the expansion flight's card — so each draws the picture with the framing for the frame on screen.
 *
 * On iOS the frames themselves are taken off the player item one display refresh at a time and shown in a layer of
 * the app's own, in the same Core Animation transaction as their pan, zoom and turn. ExoPlayer renders the frames to
 * its surface itself, so what the views get here is each frame's presentation time and the moment it reaches the
 * surface (`EditorPlayer.setFrameListener`): a view sets the framing for that time just as the frame is released, on
 * the main thread.
 */
class PreviewFrames {
    /** The presentation time, on the item's clock, of the frame shown now; `null` before the first. */
    var latest: TimeInterval? = null
        private set

    private var player: EditorPlayer? = null
    private val views = mutableListOf<(TimeInterval) -> Unit>()
    private val main by lazy { Handler(Looper.getMainLooper()) }

    /** Takes frame times from `player`'s item from now on. */
    fun attach(player: EditorPlayer) {
        this.player?.setFrameListener(null)
        this.player = player
        latest = null
        player.setFrameListener { time, releaseNanos ->
            val delay = (releaseNanos - System.nanoTime()) / 1_000_000
            main.postDelayed({ show(time) }, delay.coerceAtLeast(0))
        }
    }

    /** Hands `view` the time of each frame from now on, and the one on screen now, if any. */
    fun register(view: (TimeInterval) -> Unit) {
        views.remove(view)
        views.add(view)
        latest?.let(view)
    }

    fun unregister(view: (TimeInterval) -> Unit) {
        views.remove(view)
    }

    private fun show(time: TimeInterval) {
        latest = time
        for (view in views.toList()) {
            view(time)
        }
    }

    companion object {
        /**
         * The frames are drawn no larger than this on their long side: past it, the preview can't show the detail
         * at the editor's zoom range.
         */
        const val maximumDimension: CGFloat = 1920.0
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
 * Where the editor's video layer goes in its view, and how it is drawn: the upright frame the size of the view, so
 * the unshifted frame fills the view's bounds, then shifted by the framing's shift (displayed pixels, at the view's
 * points per displayed pixel) and zoomed and turned about the crop center.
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
