package com.hoiekim.turnip.designsystem

import android.os.Handler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationEndReason
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.layout.layout
import androidx.compose.ui.node.CompositionLocalConsumerModifierNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.currentValueOf
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.SeekParameters
import com.hoiekim.turnip.foundation.CGFloat
import com.hoiekim.turnip.foundation.CGPoint
import com.hoiekim.turnip.foundation.CGRect
import com.hoiekim.turnip.foundation.TimeInterval
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlin.time.DurationUnit
import kotlin.time.TimeSource

/**
 * The per-frame geometry of a Photos-style expansion flight, shared by `ClipExpansionContainer` and
 * `HomeExpansionContainer`: where the flying card is on screen ([rect]), which part of its full-size content is
 * visible ([region]), and the one uniform [scale] mapping the two. Frames are in dp, the iOS point's counterpart,
 * in the window's coordinates ([frameInWindow]).
 *
 * The card is laid out once, at the destination's size and position, and never changes size during a flight. What
 * changes is a window onto its content: [region], in the card's own coordinates, grows from the part of the content
 * the source tile showed to the whole content, and is drawn scaled by a single factor onto [rect]. Width and height
 * always scale together, so the content is cropped as it grows and never stretched — the tile's center-cropped
 * picture "uncrops" into the destination's full picture, the way the real Photos app's zoom does. The container
 * applies this through [expansionFlight] (the window, [ExpansionFlightClip], and the scale and placement), a
 * render-time layer driven by the same live `progress`.
 */
data class ExpansionFlightGeometry(
    /** Where the card is on screen, in the same space `sourceFrame`/`destination` use. */
    val rect: CGRect,
    /** The visible window onto the card's content, in the card's own coordinates (origin at `destination`'s origin). */
    val region: CGRect,
    /** The uniform scale mapping [region] onto [rect]. */
    val scale: CGFloat,
) {
    companion object {
        /**
         * How long an animated open or close flight takes, wall-clock, in both containers. A timing curve with an
         * explicit duration rather than a spring, so the visible growth lasts exactly this long instead of a
         * spring's long tail.
         */
        const val flightDuration: TimeInterval = 0.25

        /** The flight's own curve: SwiftUI's `.easeInOut(duration: flightDuration)`. */
        val flightCurve: AnimationCurve get() = AnimationCurve.easeInOut(flightDuration)

        /**
         * Runs a flight — [progress] to [targetValue], `0` or `1`, on the flight's own curve — and calls [completion]
         * once that animation has actually reached its end value, which is the one moment the card's window equals
         * the settled destination and the two can be swapped without a pop. A flight interrupted by another write to
         * [progress] (a drag's `snapTo`, a close's own flight) never completes, so a stale completion can't land.
         */
        fun animateFlight(
            scope: CoroutineScope,
            progress: Animatable<Float, AnimationVector1D>,
            targetValue: Float,
            completion: () -> Unit = {},
        ): Job = scope.launch {
            val result = progress.animateTo(targetValue, flightCurve.spec())
            if (result.endReason == AnimationEndReason.Finished) completion()
        }

        /**
         * The opacity of a layer that cross-fades alongside a flight, at [progress] (`0` at the tile, `1` fully open),
         * for a layer whose fade crosses half at [inflection] — an ease-in-out that spans the whole flight but whose
         * steepest point sits at [inflection] rather than the middle: a power-[steepness] ease-in from `0` to half
         * over `[0, inflection]` and the matching ease-out from half to `1` over `[inflection, 1]`.
         *
         * A function of the card's travel, not of time, so a dragged dismiss and the back button's flight play the
         * same cross-fade (docs/UIUX.md, "A gesture and its button play one animation"); the containers apply it per
         * frame through [expansionCrossfade].
         */
        fun crossfadeOpacity(progress: CGFloat, inflection: CGFloat, steepness: CGFloat): CGFloat {
            val travel = min(max(progress, 0.0), 1.0)
            if (travel <= inflection) {
                return 0.5 * (travel / inflection).pow(steepness)
            }
            return 1 - 0.5 * ((1 - travel) / (1 - inflection)).pow(steepness)
        }

        /**
         * Where the destination chrome's fade crosses half, as a fraction of the card's travel. Stated once for both
         * directions because the roles swap with the direction and the two readings agree: opening, the chrome is the
         * layer *appearing* and crosses half this far out; closing, it is the layer *disappearing* and crosses half at
         * the same point on the way back. At `0.99` the chrome effectively arrives as the card lands and is the first
         * thing to go on a close — the picture does the transition, the controls join it at rest.
         */
        const val chromeCrossfadeInflection: CGFloat = 0.99

        /**
         * Where the scrim's fade crosses half — the presenter under it is the layer disappearing on an open (half
         * covered at 60% of the way out) and appearing on a close (half back at 40% of the way back):
         * `progress = 0.6` either way, so the grid or list stays readable through the first half of an open and is
         * back for the last part of a close.
         */
        const val scrimCrossfadeInflection: CGFloat = 0.6

        /**
         * The power of each half of [crossfadeOpacity]'s curve, per layer: `3` holds a layer within a few percent of
         * its start value for the first half of its run-up to the inflection, where the near-quadratic system curves
         * would already show it clearly — on a black backdrop a layer's perceived brightness runs well ahead of its
         * opacity; `4` holds it longer still. Separate for the chrome and the scrim because the two read differently:
         * white chrome over the card is seen long before a dark scrim over bright tiles is.
         */
        const val chromeCrossfadeSteepness: CGFloat = 4.0
        const val scrimCrossfadeSteepness: CGFloat = 3.0

        /**
         * Downward drag distance, in dp, that carries a swipe-to-dismiss all the way back to the tile. The drag maps
         * linearly onto the flight's progress — the same card path the back button flies — so a finger and a button
         * play one animation. (A pointer's translation is in pixels: divide by the density first.)
         */
        const val dismissTravel: CGFloat = 420.0

        /**
         * The flight's progress for a downward dismiss drag of [translation] dp: `1` at rest, `0` once the drag has
         * covered [dismissTravel]. An upward drag stays at `1`.
         */
        fun progress(translation: CGFloat): CGFloat = 1 - min(max(0.0, translation) / dismissTravel, 1.0)

        /**
         * How far a dismiss drag must carry the card — a quarter of the way back to the tile — before letting go
         * closes rather than springing back to fully open.
         */
        const val dismissCommitDistance: CGFloat = dismissTravel / 4

        /**
         * How far a dismiss drag's projected end must reach for a quick flick that lifts short of
         * [dismissCommitDistance] to close anyway: half the way back, so a fast swipe still leaves while a short,
         * slow one is a change of mind.
         */
        const val dismissFlickDistance: CGFloat = dismissTravel / 2

        /**
         * Whether a released dismiss drag closes rather than springs back: once it has covered
         * [dismissCommitDistance], or when a flick's predicted end (where the drag would have stopped had it kept
         * its speed) reaches [dismissFlickDistance].
         */
        fun dismissCommits(translation: CGFloat, predictedTranslation: CGFloat): Boolean =
            translation >= dismissCommitDistance || predictedTranslation >= dismissFlickDistance

        /**
         * Whether a destination's chrome cross-fades in over the flying card. iOS needs the destination's navigation
         * container to be see-through (iOS 18) and falls back to a hard cut before that. A Compose destination draws
         * no opaque container of its own, so it always can.
         */
        val destinationChromeCrossfades: Boolean get() = true

        /**
         * @param progress `0` exactly at the source tile, `1` fully open.
         * @param sourceFrame the tile's on-screen frame.
         * @param destination the settled content's on-screen frame; the card is laid out here.
         * @param focus the part of the card's content the tile shows, in the card's own coordinates. The tile
         *   aspect-fills it, so the window at `progress == 0` is its largest sub-rect with the tile's own aspect
         *   ratio, centered.
         */
        fun resolve(
            progress: CGFloat,
            sourceFrame: CGRect,
            destination: CGRect,
            focus: CGRect,
        ): ExpansionFlightGeometry {
            val width = sourceFrame.width + (destination.width - sourceFrame.width) * progress
            val height = sourceFrame.height + (destination.height - sourceFrame.height) * progress
            val midX = sourceFrame.midX + (destination.midX - sourceFrame.midX) * progress
            val midY = sourceFrame.midY + (destination.midY - sourceFrame.midY) * progress
            val rect = CGRect(midX - width / 2, midY - height / 2, width, height)

            val focusRect = if (focus.width > 0 && focus.height > 0) focus else CGRect(CGPoint.zero, destination.size)
            val sourceScale = max(
                sourceFrame.width / max(focusRect.width, 1.0),
                sourceFrame.height / max(focusRect.height, 1.0),
            )
            val scale = sourceScale + (1 - sourceScale) * progress
            val regionMidX = focusRect.midX + (destination.width / 2 - focusRect.midX) * progress
            val regionMidY = focusRect.midY + (destination.height / 2 - focusRect.midY) * progress
            val regionWidth = width / max(scale, 0.0001)
            val regionHeight = height / max(scale, 0.0001)
            val region = CGRect(regionMidX - regionWidth / 2, regionMidY - regionHeight / 2, regionWidth, regionHeight)
            return ExpansionFlightGeometry(rect, region, scale)
        }
    }
}

/**
 * The window onto the flying card's content, as a clip: a rounded rectangle at [ExpansionFlightGeometry.region].
 * The corner radius eases from the tile's to 0, expressed in content space so it reads as the tile's radius on screen
 * after the flight's scale. Compose clips a layer in its own coordinates, before the layer's transform, so the window
 * is in the card's coordinates as it stands — iOS's version offsets it by the destination's origin, since there the
 * clip applies to a layer whose origin is the screen's.
 */
class ExpansionFlightClip(
    val progress: CGFloat,
    val sourceFrame: CGRect,
    val destination: CGRect,
    val focus: CGRect,
    val sourceCornerRadius: CGFloat,
) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val geometry = ExpansionFlightGeometry.resolve(progress, sourceFrame, destination, focus)
        val window = geometry.region
        val radius = sourceCornerRadius * (1 - progress) / max(geometry.scale, 0.0001)
        val px = density.density.toDouble()
        return Outline.Rounded(
            RoundRect(
                left = (window.minX * px).toFloat(),
                top = (window.minY * px).toFloat(),
                right = (window.maxX * px).toFloat(),
                bottom = (window.maxY * px).toFloat(),
                cornerRadius = CornerRadius((radius * px).toFloat()),
            ),
        )
    }
}

/**
 * Lays the card out at [destination] — fixed, never resized — and flies it: the window [ExpansionFlightClip] cuts
 * out of it is scaled uniformly and placed over [ExpansionFlightGeometry.rect] (iOS's `ExpansionFlightEffect`). Apply
 * it to the card inside a container that fills the window from its origin, as both expansion containers do, since
 * every frame here is in the window's coordinates.
 *
 * Render-time only: [progress] is read in the layer's own block, so a frame of the flight (animated or under a drag)
 * redraws the layer without recomposing or laying anything out again — the reason iOS reaches for a
 * `GeometryEffect` and an animatable `Shape` rather than animated `.frame`/`.position`.
 */
fun Modifier.expansionFlight(
    progress: () -> Float,
    sourceFrame: CGRect,
    destination: CGRect,
    focus: CGRect,
    sourceCornerRadius: CGFloat,
): Modifier = layout { measurable, constraints ->
    val cardWidth = (destination.width * density).roundToInt().coerceAtLeast(0)
    val cardHeight = (destination.height * density).roundToInt().coerceAtLeast(0)
    val placeable = measurable.measure(Constraints.fixed(cardWidth, cardHeight))
    val x = (destination.minX * density).roundToInt()
    val y = (destination.minY * density).roundToInt()
    val width = if (constraints.hasBoundedWidth) constraints.maxWidth else max(x + cardWidth, 0)
    val height = if (constraints.hasBoundedHeight) constraints.maxHeight else max(y + cardHeight, 0)
    layout(width, height) {
        placeable.placeWithLayer(x, y) {
            val travel = progress().toDouble()
            val geometry = ExpansionFlightGeometry.resolve(travel, sourceFrame, destination, focus)
            val scale = geometry.scale
            val px = density.toDouble()
            // Card point p lands at (x + translation + scale·p); the region's origin has to land on rect's.
            transformOrigin = TransformOrigin(0f, 0f)
            scaleX = scale.toFloat()
            scaleY = scale.toFloat()
            translationX = (geometry.rect.minX * px - scale * geometry.region.minX * px - x).toFloat()
            translationY = (geometry.rect.minY * px - scale * geometry.region.minY * px - y).toFloat()
            shape = ExpansionFlightClip(travel, sourceFrame, destination, focus, sourceCornerRadius)
            clip = true
        }
    }
}

/**
 * Whether the presenting container's flying card has landed on the destination — `true` from the moment the opening
 * flight's animation completes until the first frame of any close (the back button's flight, or an interactive
 * drag's first move). A destination reads it to hide its own backdrop and video surface while `false`
 * ([expansionVideoSurface]): the card draws those in their place until it lands, and the rest of the destination's
 * chrome fades in over the card meanwhile. `true` by default: a destination shown without an expansion is simply
 * itself.
 *
 * A plain flag the container writes as a cut, not the live flight `progress`: a destination that mounts *mid-flight*
 * (Home's Processing screen replacing its resolving placeholder when the video resolves, typically well inside the
 * 250 ms) has to read the flag's current value, not join an animation already running. The container flips the
 * card's own visibility off the same flag in the same frame, so the two never show together and never both hide.
 * iOS's `expansionHasLanded` environment value.
 */
val LocalExpansionHasLanded = compositionLocalOf { true }

/**
 * Hides a destination's backdrop or video surface until the expansion flight has landed ([LocalExpansionHasLanded]).
 * The flying card shows this content's picture until then, so the cut is invisible; everything a destination draws
 * *without* this modifier fades in over the card instead. The flag is read at draw time, so the swap is an instant
 * cut in the frame it changes.
 */
fun Modifier.expansionVideoSurface(): Modifier = this then ExpansionVideoSurfaceElement

private data object ExpansionVideoSurfaceElement : ModifierNodeElement<ExpansionVideoSurfaceNode>() {
    override fun create() = ExpansionVideoSurfaceNode()

    override fun update(node: ExpansionVideoSurfaceNode) = Unit

    override fun InspectorInfo.inspectableProperties() {
        name = "expansionVideoSurface"
    }
}

private class ExpansionVideoSurfaceNode : Modifier.Node(), DrawModifierNode, CompositionLocalConsumerModifierNode {
    override fun ContentDrawScope.draw() {
        // Read in the draw phase, so a change of the flag invalidates this draw and nothing else.
        if (currentValueOf(LocalExpansionHasLanded)) drawContent()
    }
}

/**
 * Makes a destination's container see-through so an expansion container can fade it in *over* its flying card. iOS
 * clears its `NavigationStack`'s opaque system background here; a Compose destination has no such container, so
 * there is nothing to clear — but a destination must not paint an opaque backdrop of its own except under
 * [expansionVideoSurface]. Kept so the destination call sites read as they do on iOS.
 */
fun Modifier.expansionTransparentNavigationContainer(): Modifier = this

/**
 * Scrubs a player's displayed frame alongside an expansion flight, so the card's video plays back (or forward) from
 * the frame it starts on to the frame it lands on while it grows or shrinks.
 *
 * Seeks are chained, one in flight at a time: each one is awaited before the next target is computed from the
 * clock, so a slow decode just lowers the scrub's frame rate rather than queueing seeks the player will discard. An
 * animated scrub always ends with an exact seek to its final time, so the landing frame doesn't depend on how many
 * intermediate seeks completed. [request] serves an interactive drag the same way, keeping only the latest target
 * while a seek is still in flight.
 *
 * Runs on the main thread, as the players it drives do; a container holds one in `remember` and [cancel]s it when
 * it leaves the composition.
 */
class FlightScrubber(
    /**
     * Performs one exact seek and returns once the player has that frame. Settable, for a container whose player only
     * becomes known after it's mounted.
     */
    var seek: suspend (TimeInterval) -> Unit = {},
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
) {
    private var animationTask: Job? = null
    private var drainTask: Job? = null
    private var pendingTime: TimeInterval? = null

    /**
     * Scrubs from [startTime] to [endTime] over [duration], on the same ease-in-out curve the flight's own geometry
     * follows. Intermediate seeks stop once another one couldn't complete before [duration] elapses (judged by how
     * long the previous one took), so the final exact seek lands as the flight does rather than one decode later.
     */
    fun animate(startTime: TimeInterval, endTime: TimeInterval, duration: TimeInterval) {
        cancel()
        val start = TimeSource.Monotonic.markNow()
        val seek = seek
        animationTask = scope.launch {
            var lastSeekDuration: TimeInterval = 0.0
            while (isActive) {
                val elapsed = start.elapsedNow().toDouble(DurationUnit.SECONDS)
                if (!(elapsed + lastSeekDuration < duration)) break
                val fraction = min(1.0, max(0.0, elapsed / max(duration, 0.001)))
                val seekStart = TimeSource.Monotonic.markNow()
                seek(startTime + (endTime - startTime) * easeInOut(fraction))
                lastSeekDuration = seekStart.elapsedNow().toDouble(DurationUnit.SECONDS)
                delay(4)
            }
            if (!isActive) return@launch
            seek(endTime)
        }
    }

    /**
     * Seeks to [time] as soon as the seek in flight, if any, completes — later requests replace earlier ones that
     * haven't started yet.
     */
    fun request(time: TimeInterval) {
        pendingTime = time
        if (drainTask?.isActive == true) return
        val seek = seek
        drainTask = scope.launch {
            while (isActive) {
                val next = pendingTime ?: break
                pendingTime = null
                seek(next)
            }
        }
    }

    /**
     * Returns once the scrub in progress, if any, has issued its final seek and that seek has completed — so a
     * presenter can dismiss on the landing frame, not before it.
     */
    suspend fun waitUntilDone() {
        animationTask?.join()
        drainTask?.join()
    }

    fun cancel() {
        animationTask?.cancel()
        animationTask = null
        drainTask?.cancel()
        drainTask = null
        pendingTime = null
    }

    companion object {
        /** How long [exactSeek] waits for a seek before giving up on it, so a stalled player can't hold a flight. */
        private const val SEEK_TIMEOUT_MILLIS = 1_000L

        /**
         * A seek that drives [player] directly, for a destination that exposes its player rather than a view model:
         * exact (no snapping to a sync frame), returning once the player is ready at the new position.
         */
        fun exactSeek(player: ExoPlayer): suspend (TimeInterval) -> Unit = { time ->
            withTimeoutOrNull(SEEK_TIMEOUT_MILLIS) {
                suspendCancellableCoroutine { continuation ->
                    val listener = object : Player.Listener {
                        override fun onPlaybackStateChanged(playbackState: Int) {
                            if (playbackState == Player.STATE_BUFFERING) return
                            player.removeListener(this)
                            if (continuation.isActive) continuation.resume(Unit)
                        }
                    }
                    // Cancellation can run on any thread, and the player is only used on its own.
                    continuation.invokeOnCancellation {
                        Handler(player.applicationLooper).post { player.removeListener(listener) }
                    }
                    if (player.playbackState == Player.STATE_IDLE || player.currentMediaItem == null) {
                        continuation.resume(Unit)
                        return@suspendCancellableCoroutine
                    }
                    val previous = player.seekParameters
                    player.addListener(listener)
                    player.setSeekParameters(SeekParameters.EXACT)
                    player.seekTo((time * 1000).roundToLong().coerceAtLeast(0))
                    // Seek parameters are read when the seek is processed, in order: restoring them now leaves the
                    // seek exact and the player as its owner configured it.
                    player.setSeekParameters(previous)
                    // A seek masks the state to buffering until the new position is ready; one that didn't has
                    // nothing to wait for.
                    if (player.playbackState != Player.STATE_BUFFERING) {
                        player.removeListener(listener)
                        if (continuation.isActive) continuation.resume(Unit)
                    }
                }
            }
        }

        /**
         * The geometry's ease-in-out is a cubic Bézier; this quadratic ease-in-out tracks it closely enough that the
         * scrub and the geometry read as one motion.
         */
        fun easeInOut(fraction: Double): Double =
            if (fraction < 0.5) 2 * fraction * fraction else 1 - (-2 * fraction + 2).pow(2) / 2
    }
}

/**
 * Fades a layer alongside a flight on [ExpansionFlightGeometry.crossfadeOpacity]'s curve, from the live
 * [progress]. The curve is applied per frame in the layer's own block — a fade animated on its own between the
 * flight's endpoints would interpolate linearly instead (docs/EXPANSION_TRANSITIONS.md). Under a drag, `progress` is
 * written directly and the same curve applies.
 */
fun Modifier.expansionCrossfade(progress: () -> Float, inflection: CGFloat, steepness: CGFloat): Modifier =
    graphicsLayer {
        alpha = ExpansionFlightGeometry.crossfadeOpacity(progress().toDouble(), inflection, steepness).toFloat()
    }
