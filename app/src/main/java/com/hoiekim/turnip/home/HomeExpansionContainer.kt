package com.hoiekim.turnip.home

import android.graphics.Bitmap
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.unit.dp
import androidx.media3.exoplayer.ExoPlayer
import com.hoiekim.turnip.app.MeasuresVerticalBar
import com.hoiekim.turnip.designsystem.AnimationCurve
import com.hoiekim.turnip.designsystem.ExpansionFlightGeometry
import com.hoiekim.turnip.designsystem.FlightScrubber
import com.hoiekim.turnip.designsystem.LocalExpansionHasLanded
import com.hoiekim.turnip.designsystem.SystemTransition
import com.hoiekim.turnip.designsystem.TurnipTheme
import com.hoiekim.turnip.designsystem.expansionCrossfade
import com.hoiekim.turnip.designsystem.expansionFlight
import com.hoiekim.turnip.designsystem.withAnimationsDisabled
import com.hoiekim.turnip.foundation.CGFloat
import com.hoiekim.turnip.foundation.CGPoint
import com.hoiekim.turnip.foundation.CGRect
import com.hoiekim.turnip.foundation.CGSize
import com.hoiekim.turnip.foundation.TimeInterval
import com.hoiekim.turnip.media.BareVideoPlayerView
import com.hoiekim.turnip.processing.LocalProcessingPlayerReporter
import com.hoiekim.turnip.processing.LocalProcessingVideoFrameReporter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.min
import kotlin.math.roundToLong

/**
 * What a destination wires into its own close affordances — split out from [HomeExpansionContainer] itself so a
 * destination-building function can name its parameter's type. [onRequestClose] covers a plain back button;
 * [dismissTranslationChanged]/[dismissEnded]/[dismissCancelled] cover a destination with its own live vertical-drag
 * gesture (Processing, through `ProcessingView.DismissGestureHooks`) — a destination without one (Clip List) simply
 * never calls them. [onRequestSlideClose] is the clip list's back action: a sideways pop rather than a flight back
 * into the tile (see the container's slide close). Translations are in dp; [dismissEnded] returns whether the swipe
 * committed to closing.
 */
data class HomeExpansionCloseHandlers(
    val onRequestClose: () -> Unit,
    val onRequestSlideClose: () -> Unit,
    val dismissTranslationChanged: (CGFloat) -> Unit,
    val dismissEnded: (translation: CGFloat, predictedTranslation: CGFloat) -> Boolean,
    val dismissCancelled: () -> Unit,
)

/**
 * Home's Photos-style open/close flight: a tapped grid tile flies open into its full-screen destination (Processing,
 * or Clip List directly for a video the camera already analyzed), and back-button/swipe-down close flies the reverse,
 * landing on the tile for whichever video is actually on screen — not necessarily the one first tapped, since
 * Processing's own swipe-to-browse can move to a neighbor first.
 *
 * A sibling of the clip list's `ClipExpansionContainer` rather than a shared generic: the two share their render-time
 * primitives ([ExpansionFlightGeometry] and friends) but differ in what they fly between. Home's card is the tile's
 * square thumbnail at the center of the video's frame, with the full-frame [poster] and — during a close or a dismiss
 * drag — the destination's live player over it filling the rest, so the card uncrops from the tile's square into the
 * whole video as it grows and shows the video's current frame as it shrinks. The destination defaults to the full
 * screen, but it can be a *letterboxed* video: Processing's player fits its frame, so a video whose aspect ratio
 * doesn't match the screen's only occupies a smaller centered rect. Processing's measurement
 * ([LocalProcessingVideoFrameReporter]) corrects for that once it reports; until then the same letterbox math run
 * against [initialAspectRatio] stands in (known synchronously, unlike the real measurement), so the open flight grows
 * toward roughly the right rect from the first frame. Clip List as a destination never reports one, so the full-screen
 * default stands for it.
 *
 * Two things the clip list's container doesn't need: a [sourceFrame] that's a live lookup rather than a one-shot
 * capture (the close must land on whichever tile is current after a browse), and a dismiss gesture driven *into* it
 * from the destination's own existing swipe ([HomeExpansionCloseHandlers]) rather than one it owns itself.
 *
 * - [sourceFrame]: the current video's tile frame (window coordinates, dp), re-read at open, at close, and whenever
 *   it changes while a drag is in progress, so a close after browsing to a neighbor lands on *that* tile. `null`
 *   while the tile isn't on screen; a small centered square stands in until it resolves.
 * - [thumbnail]: the tapped tile's already-decoded thumbnail — the poster frame center-cropped to the tile's square —
 *   drawn at the center of the card's frame, so the card starts as exactly the tile.
 * - [poster]: the same frame, full-frame (`ThumbnailLoader.cachedPoster`), when one has been loaded: fills the card
 *   around the tile's square so the uncropping growth reveals the rest of the picture.
 * - [initialAspectRatio]: the video's pixel dimensions (`MediaAsset.pixelWidth`/`pixelHeight`, already upright),
 *   used to letterbox the fallback destination; `null` for a destination that never letterboxes (Clip List directly).
 * - [onFlightStarted]: when the opening flight starts moving — when the presenter should hide the tile underneath.
 * - [onSlideOutStarted]: as the slide close starts moving the page sideways, so the presenter can show the hidden tile
 *   again: the grid is uncovered as the page slides off it.
 * - [onDismiss]: the cover's own dismissal, once a close has visually landed (`@Environment(\.dismiss)`).
 * - [content]: the destination, given the handlers it wires into its back button and dismiss gesture.
 *
 * Platform difference: an ExoPlayer draws to one surface at a time, where an `AVPlayer` draws to any number of
 * layers. So the card takes the destination's player only while it is the one on screen with a reason to scrub it — a
 * close, or a dismiss drag — and hands it back to the destination's own surface when a cancelled drag lands; on the
 * opening flight it shows the thumbnail and poster alone, and the destination's surface keeps its player.
 */
@Composable
fun HomeExpansionContainer(
    sourceFrame: () -> CGRect?,
    thumbnail: Bitmap?,
    initialAspectRatio: CGSize?,
    modifier: Modifier = Modifier,
    poster: Bitmap? = null,
    onFlightStarted: () -> Unit = {},
    onSlideOutStarted: () -> Unit = {},
    onDismiss: () -> Unit = {},
    content: @Composable (HomeExpansionCloseHandlers) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val model = remember { HomeExpansionModel(scope) }
    model.sourceFrame = sourceFrame
    model.onSlideOutStarted = onSlideOutStarted
    model.onDismiss = onDismiss
    val flightStarted by rememberUpdatedState(onFlightStarted)
    DisposableEffect(model) { onDispose { model.scrubber.cancel() } }

    // `.onAppear`: the opening flight, from `progress = 0` — which renders identically to the tile still sitting there.
    LaunchedEffect(model) {
        flightStarted()
        model.open()
    }

    // The destination's screens lay their top controls down the vertical bar (`VerticalBarColumnOverlay`). Read out
    // here, where the frame spans the window, as iOS reads it outside the safe area.
    MeasuresVerticalBar {
        BoxWithConstraints(
            modifier
                .fillMaxSize()
                .graphicsLayer { translationX = model.slideProgress.value * size.width },
        ) {
            val screen = CGSize(maxWidth.value.toDouble(), maxHeight.value.toDouble())
            val destination = model.measuredDestination ?: HomeExpansionContainer.fallbackDestination(
                initialAspectRatio,
                screen,
            )
            // Resolved once per composition — the same source the flight below flies from: the layer's own
            // parameters have to be plain values, not something it re-evaluates itself.
            val source = model.lockedSourceFrame
                ?: sourceFrame()
                ?: HomeExpansionContainer.fallbackSourceFrame(destination.size)
            val focus = HomeExpansionContainer.centerSquare(destination.size)
            val progress = { model.progress.value }

            Box(
                Modifier
                    .fillMaxSize()
                    .expansionCrossfade(
                        progress = progress,
                        inflection = ExpansionFlightGeometry.scrimCrossfadeInflection,
                        steepness = ExpansionFlightGeometry.scrimCrossfadeSteepness,
                    )
                    .background(TurnipTheme.colors.background),
            )

            CardLayer(
                model = model,
                thumbnail = thumbnail,
                poster = poster,
                destination = destination,
                focus = focus,
                modifier = Modifier
                    // The hard cut to the destination's video surface: written as a flag, never animated, and read
                    // in the same frame the destination's `expansionVideoSurface()` reads it.
                    .graphicsLayer { alpha = if (model.hasLanded) 0f else 1f }
                    .expansionFlight(
                        progress = progress,
                        sourceFrame = source,
                        destination = destination,
                        focus = focus,
                        sourceCornerRadius = HomeExpansionContainer.sourceCornerRadius,
                    ),
            )

            // Over the card, fading in with the flight (`destinationChromeCrossfades` is always true here): its chrome
            // cross-fades in place over the growing picture, while its backdrop and video surface stay hidden under
            // `expansionVideoSurface()` until the card has landed — the card draws those in their place. A per-frame
            // `expansionCrossfade`, not a cut: it follows the chrome's own fade curve across the whole flight.
            Box(
                Modifier
                    .fillMaxSize()
                    .expansionCrossfade(
                        progress = progress,
                        inflection = ExpansionFlightGeometry.chromeCrossfadeInflection,
                        steepness = ExpansionFlightGeometry.chromeCrossfadeSteepness,
                    ),
            ) {
                CompositionLocalProvider(
                    LocalExpansionHasLanded provides model.hasLanded,
                    LocalProcessingPlayerReporter provides model.playerReporter,
                    LocalProcessingVideoFrameReporter provides model.videoFrameReporter,
                ) {
                    content(model.closeHandlers)
                }
            }
            // `.allowsHitTesting(hasLanded)` on the destination: until the card has landed, touches stop here. A
            // touch already down when this appears (a dismiss drag's own) keeps its targets.
            if (!model.hasLanded) {
                Box(
                    Modifier
                        .fillMaxSize()
                        .pointerInput(Unit) {
                            awaitPointerEventScope {
                                while (true) {
                                    awaitPointerEvent().changes.forEach { it.consume() }
                                }
                            }
                        },
                )
            }
        }
    }
}

/** `HomeExpansionContainer`'s geometry, pure so it stays testable without a view host. */
object HomeExpansionContainer {
    /** How long the slide close takes to carry the page off screen — a navigation pop's pace, not the flight's. */
    const val slideDuration: TimeInterval = 0.3

    /**
     * The tile's own corner radius: Home's grid tiles are square-cornered (`VideoTileView` clips without rounding), so
     * the flying card starts square and stays square.
     */
    const val sourceCornerRadius: CGFloat = 0.0

    /**
     * The part of the video's frame a square grid tile shows: the thumbnail loader requests tile images aspect-filled
     * to the tile, which is the frame's center square.
     */
    fun centerSquare(size: CGSize): CGRect {
        val side = min(size.width, size.height)
        return CGRect((size.width - side) / 2, (size.height - side) / 2, side, side)
    }

    /** The stand-in source while the tile isn't on screen: a small square at the center of [size]. */
    fun fallbackSourceFrame(size: CGSize): CGRect {
        val side = size.width * 0.3
        return CGRect((size.width - side) / 2, (size.height - side) / 2, side, side)
    }

    /**
     * The destination before Processing has measured one: [initialAspectRatio]'s letterboxed rect inside [size]
     * (matching what Processing will eventually measure) when it's known, else the full screen — correct as-is for a
     * destination that never letterboxes (Clip List directly).
     */
    fun fallbackDestination(initialAspectRatio: CGSize?, size: CGSize): CGRect {
        if (initialAspectRatio == null || initialAspectRatio.width <= 0 || initialAspectRatio.height <= 0) {
            return CGRect(CGPoint.zero, size)
        }
        return aspectFitRect(initialAspectRatio, CGRect(CGPoint.zero, size))
    }

    /** `AVMakeRect(aspectRatio:insideRect:)`: the largest rect of [aspectRatio]'s shape centered in [bounds]. */
    fun aspectFitRect(aspectRatio: CGSize, bounds: CGRect): CGRect {
        if (aspectRatio.width <= 0 || aspectRatio.height <= 0) return bounds
        val scale = min(bounds.width / aspectRatio.width, bounds.height / aspectRatio.height)
        val width = aspectRatio.width * scale
        val height = aspectRatio.height * scale
        return CGRect(bounds.midX - width / 2, bounds.midY - height / 2, width, height)
    }
}

/** Where a presenter scrub started: the frame, and whether the player was playing so a cancelled drag can resume. */
private data class ScrubOrigin(val time: TimeInterval, val wasPlaying: Boolean)

/**
 * The container's state and its open/close/drag logic — the iOS view's `@State`s and private methods, held in one
 * remembered object so the destination's handlers are one stable instance.
 */
private class HomeExpansionModel(private val scope: CoroutineScope) {
    /** `0` exactly at the tile, `1` fully open. Read at render time by the card's flight and the cross-fades. */
    val progress = Animatable(0f)

    /**
     * The slide close's own clock, separate from [progress] (which stays at `1` — the destination is fully open while
     * it leaves): `0` in place, `1` a full screen width off to the trailing edge.
     */
    val slideProgress = Animatable(0f)

    val scrubber = FlightScrubber()

    /**
     * Whether the card has landed on the destination: `true` from the opening flight's completion until the first
     * frame of any close. Drives the hard cut between the card and the destination's video surface — both read it —
     * and is handed to the destination as [LocalExpansionHasLanded].
     */
    var hasLanded by mutableStateOf(false)
        private set

    /**
     * Latches [sourceFrame]'s value the instant a non-interactive close (back button, or a committed swipe) begins,
     * preferred over the live lookup for the rest of that flight: once the flight isn't driven by a live gesture,
     * there's no reason for its endpoint to keep tracking a value that could still change underneath it.
     */
    var lockedSourceFrame by mutableStateOf<CGRect?>(null)
        private set

    /**
     * Processing's real, letterboxed video rect (window coordinates, dp), once it's reported one. Keeps the latest
     * report rather than locking after the first: nothing this container applies to the destination changes its
     * layout, so the measurement can't feed back into itself, and browsing to a neighbor with a different aspect ratio
     * must retarget it.
     */
    var measuredDestination by mutableStateOf<CGRect?>(null)
        private set

    /**
     * The destination's player, once Processing reports it: the card renders it during a close or a dismiss drag, so
     * the card shows the very frame the destination is showing when one replaces the other, and a closing flight can
     * scrub it back to the poster frame the tile shows. `null` for a destination without one.
     */
    var destinationPlayer by mutableStateOf<ExoPlayer?>(null)
        private set

    /**
     * Whether the card's own surface holds the destination's player: from the start of a close or a dismiss drag until
     * the card lands again (a cancelled drag's snap-back), when the player goes back to the destination's surface.
     */
    var cardTakesPlayer by mutableStateOf(false)
        private set

    /** Where the drag's scrub started, with whether the player was playing; `null` while no drag is in progress. */
    var dragScrubOrigin by mutableStateOf<ScrubOrigin?>(null)
        private set

    /**
     * Set by [close] and [slideClose], so a cancelled drag's deferred resume that lands after the user has already
     * started leaving doesn't restart the player under the closing scrub.
     */
    var isClosing by mutableStateOf(false)
        private set

    var sourceFrame: () -> CGRect? = { null }
    var onSlideOutStarted: () -> Unit = {}
    var onDismiss: () -> Unit = {}

    private val flightDuration = ExpansionFlightGeometry.flightDuration

    val playerReporter: (ExoPlayer?) -> Unit = { player ->
        destinationPlayer = player
        scrubber.seek = player?.let { FlightScrubber.exactSeek(it) } ?: {}
    }

    val videoFrameReporter: (CGRect) -> Unit = { frame ->
        if (frame != CGRect.zero) measuredDestination = frame
    }

    val closeHandlers = HomeExpansionCloseHandlers(
        onRequestClose = ::close,
        onRequestSlideClose = ::slideClose,
        dismissTranslationChanged = ::dismissTranslationChanged,
        dismissEnded = ::dismissEnded,
        dismissCancelled = ::cancelDrag,
    )

    fun open() {
        ExpansionFlightGeometry.animateFlight(scope, progress, targetValue = 1f) {
            if (!isClosing && dragScrubOrigin == null) setLanded(true)
        }
    }

    /**
     * Writes [hasLanded] as a cut, so the card/destination swap it drives is instant even when it lands in the same
     * update as an animated [progress] change (a close's first frame). Landing gives the player back to the
     * destination's surface.
     */
    private fun setLanded(landed: Boolean) {
        if (hasLanded == landed) return
        withAnimationsDisabled {
            hasLanded = landed
            if (landed) cardTakesPlayer = false
        }
    }

    private fun dismissTranslationChanged(translation: CGFloat) {
        setLanded(false)
        val travel = ExpansionFlightGeometry.progress(translation)
        snapProgress(travel.toFloat())
        val origin = dragScrubOrigin ?: beginPresenterScrub()
        dragScrubOrigin = origin
        scrubber.request(origin.time * travel)
    }

    private fun dismissEnded(translation: CGFloat, predictedTranslation: CGFloat): Boolean {
        if (ExpansionFlightGeometry.dismissCommits(translation, predictedTranslation)) {
            close()
            return true
        }
        cancelDrag()
        return false
    }

    /** Writes a drag's progress now, interrupting any flight in progress (its completion then never lands). */
    private fun snapProgress(value: Float) {
        scope.launch(start = CoroutineStart.UNDISPATCHED) { progress.snapTo(value) }
    }

    /**
     * Pauses the destination's player for a closing flight or dismiss drag, hands it to the card's surface, and returns
     * the frame the scrub starts from, with whether it was playing so a cancelled drag can resume it. Harmless without
     * a player: the scrub then has nothing to drive.
     */
    private fun beginPresenterScrub(): ScrubOrigin {
        val player = destinationPlayer ?: return ScrubOrigin(0.0, wasPlaying = false)
        // `rate > 0`: playback requested, whether or not it's momentarily stalled.
        val wasPlaying = player.playWhenReady
        player.pause()
        cardTakesPlayer = true
        return ScrubOrigin(currentTime(player), wasPlaying)
    }

    /**
     * Flies back to fully open and scrubs the player back to the frame the drag started on, then resumes playback if
     * it was playing.
     */
    private fun cancelDrag() {
        // Cleared before anything can return early below (a destination without a player has an origin but nothing
        // to scrub), since the completion reads it to tell this drag's snap-back from a newer drag's.
        val origin = dragScrubOrigin
        dragScrubOrigin = null
        if (progress.value < 1f) {
            ExpansionFlightGeometry.animateFlight(scope, progress, targetValue = 1f) {
                // Not if another drag has started, or a close, while this snap-back ran.
                if (dragScrubOrigin == null && !isClosing) setLanded(true)
            }
        } else {
            // The drag never moved the card (it only ever went up), so there is nothing to animate and no completion
            // to wait for.
            setLanded(true)
        }
        val player = destinationPlayer ?: return
        if (origin == null) return
        scrubber.animate(currentTime(player), origin.time, flightDuration)
        scope.launch {
            delay(seconds(flightDuration))
            if (dragScrubOrigin != null || isClosing || !origin.wasPlaying) return@launch
            player.play()
        }
    }

    /**
     * Reverse flight back to the tile — scrubbing the destination's player from the frame it's showing back to the
     * poster frame the tile shows — then, once it's visually landed, the actual dismissal, with no system transition.
     * Once only: system Back can ask again mid-flight, which iOS's disabled hit testing never lets happen.
     */
    private fun close() {
        if (isClosing) return
        lockedSourceFrame = sourceFrame()
        isClosing = true
        setLanded(false)
        val origin = beginPresenterScrub()
        dragScrubOrigin = null
        scope.launch { progress.animateTo(0f, ExpansionFlightGeometry.flightCurve.spec()) }
        if (destinationPlayer != null) {
            scrubber.animate(origin.time, 0.0, flightDuration)
        }
        scope.launch {
            delay(seconds(flightDuration + 0.05))
            // Never before the scrub's final seek has put the landing frame on screen.
            scrubber.waitUntilDone()
            SystemTransition.dismiss { onDismiss() }
        }
    }

    /**
     * The clip list's way out: the page slides off to the trailing edge like a navigation pop, uncovering Home,
     * instead of flying back into the tile. The list's tiles are the clips cut out of the video, not the video itself,
     * so a shrink back into the video's tile reads as the wrong thing returning. [progress] stays at `1` throughout,
     * and [onSlideOutStarted] reveals the tile underneath as the grid comes back into view.
     */
    private fun slideClose() {
        if (isClosing) return
        isClosing = true
        scrubber.cancel()
        onSlideOutStarted()
        scope.launch {
            slideProgress.animateTo(1f, AnimationCurve.easeInOut(HomeExpansionContainer.slideDuration).spec())
        }
        scope.launch {
            delay(seconds(HomeExpansionContainer.slideDuration + 0.05))
            SystemTransition.dismiss { onDismiss() }
        }
    }

    private fun currentTime(player: ExoPlayer): TimeInterval = player.currentPosition.coerceAtLeast(0) / 1000.0

    private fun seconds(interval: TimeInterval): Long = (interval * 1000).roundToLong()
}

/**
 * Laid out at the destination's size and position (by [expansionFlight] in [modifier]) — fixed, not animated — with
 * the flight's window and scale applied on top. Bottom to top: the tile's square thumbnail at the frame's center
 * square (exactly what the tile shows, so the card starts as the tile), the full-frame poster where one has loaded,
 * and the destination's live player while the card holds it — each a picture of the same video, so whichever is on
 * top at a given moment, the card reads as one.
 *
 * Carries the `expansion-card` test tag so a UI test can read this layer's laid-out (pre-transform, settled) frame and
 * check it tracks the real destination rather than a placeholder.
 */
@Composable
private fun CardLayer(
    model: HomeExpansionModel,
    thumbnail: Bitmap?,
    poster: Bitmap?,
    destination: CGRect,
    focus: CGRect,
    modifier: Modifier,
) {
    Box(modifier.clearAndSetSemantics { testTag = "expansion-card" }) {
        Box(
            Modifier
                .offset(focus.minX.dp, focus.minY.dp)
                .size(focus.width.dp, focus.height.dp)
                .clipToBounds()
                .then(
                    if (thumbnail == null) Modifier.background(TurnipTheme.colors.quaternarySystemFill) else Modifier,
                ),
        ) {
            thumbnail?.let {
                Image(
                    bitmap = it.asImageBitmap(),
                    contentDescription = null,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop,
                )
            }
        }
        poster?.let {
            Image(
                bitmap = it.asImageBitmap(),
                contentDescription = null,
                modifier = Modifier.fillMaxSize().clipToBounds(),
                contentScale = ContentScale.Crop,
            )
        }
        val player = model.destinationPlayer
        if (player != null && model.cardTakesPlayer && !model.hasLanded) {
            CardPlayerSurface(player = player, destination = destination, isClosing = { model.isClosing })
        }
    }
}

/**
 * The destination's player on the card's own surface, for a close or a dismiss drag.
 *
 * An ExoPlayer renders to one surface at a time, so taking it here takes it off the destination's surface (iOS draws
 * one `AVPlayer` on both layers at once). Before it does, this finds the destination's surface — the one video
 * texture in the cover's window, Processing's stage — to give the player back to when the card lands again on a
 * cancelled drag, and copies the frame that surface is showing to stand in until the player's next frame reaches the
 * card's surface, so the card starts on the very frame the destination was showing. Without a surface to give back
 * to, the card takes the player only for a close, after which nothing needs it back; a drag then shows the copied
 * frame.
 */
@Composable
private fun CardPlayerSurface(player: ExoPlayer, destination: CGRect, isClosing: () -> Boolean) {
    val rootView = LocalView.current.rootView
    val density = LocalDensity.current.density
    // Read before this composition's own surface exists, so the only video texture in the window is the destination's.
    val handback = remember(player) { destinationSurface(rootView) }
    val snapshot = remember(handback) { handback?.snapshot() }
    snapshot?.let { (bitmap, origin) ->
        Canvas(Modifier.fillMaxSize()) {
            drawImage(
                image = bitmap.asImageBitmap(),
                topLeft = Offset(
                    ((origin.x - destination.minX) * density).toFloat(),
                    ((origin.y - destination.minY) * density).toFloat(),
                ),
            )
        }
    }
    val closing = isClosing()
    if (handback != null || closing) {
        // Declared ahead of the surface, so it's disposed after it: the surface has let go of the player by the time
        // the destination's gets it back.
        DisposableEffect(player, handback) {
            onDispose {
                if (handback != null && handback.isAttachedToWindow && !isClosing()) {
                    player.setVideoTextureView(handback)
                }
            }
        }
        BareVideoPlayerView(player = player, modifier = Modifier.fillMaxSize())
    }
}

/**
 * The destination's video surface in the cover's window: its one shown `TextureView`, or `null` when there isn't
 * exactly one (none yet, or a browse's two pages mid-slide), when the card then leaves the player where it is.
 */
private fun destinationSurface(root: View): TextureView? {
    val found = mutableListOf<TextureView>()
    fun visit(view: View) {
        if (view is TextureView) {
            if (view.isAttachedToWindow && view.isShown) found += view
        } else if (view is ViewGroup) {
            for (index in 0 until view.childCount) visit(view.getChildAt(index))
        }
    }
    visit(root)
    return found.singleOrNull()
}

/** The frame this surface is showing and where the view sits in the window (dp), or `null` before it has one. */
private fun TextureView.snapshot(): Pair<Bitmap, CGPoint>? {
    if (!isAvailable || width <= 0 || height <= 0) return null
    val bitmap = bitmap ?: return null
    val location = IntArray(2)
    getLocationInWindow(location)
    val scale = resources.displayMetrics.density.toDouble()
    return bitmap to CGPoint(location[0] / scale, location[1] / scale)
}
