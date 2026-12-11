package com.hoiekim.turnip.cliplist

import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import com.hoiekim.turnip.app.MeasuresVerticalBar
import com.hoiekim.turnip.clipeditor.ClipEditorResult
import com.hoiekim.turnip.clipeditor.ClipEditorSource
import com.hoiekim.turnip.clipeditor.ClipEditorStage
import com.hoiekim.turnip.clipeditor.ClipEditorVideoSurface
import com.hoiekim.turnip.clipeditor.ClipEditorView
import com.hoiekim.turnip.clipeditor.ClipEditorViewModel
import com.hoiekim.turnip.clipeditor.LocalClipEditorCropMarkerFrameReporter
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
import com.hoiekim.turnip.foundation.TimeInterval
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.roundToLong

/**
 * The tapped card's gallery-style open/close flight into Turnip's crop-hole editor.
 *
 * Two layers share one `progress` clock (`0` = exactly at the card, `1` = fully open). A "card" carries the geometry
 * the whole way: the editor's own video surface ([ClipEditorVideoSurface], rendering the very same player the editor
 * renders), laid out at the editor's fixed crop marker exactly as the editor's stage lays it out — the video placed
 * so its crop rect fills the marker — and shown through a window that uncrops from the part the card showed (the
 * marker's center square) to the marker, scaled uniformly so the picture is cropped as it grows, never stretched
 * ([ExpansionFlightGeometry]). The real [ClipEditorView]'s video surface and frosted surround are hidden for the
 * entire flight and cut in once the card has arrived ([LocalExpansionHasLanded]); inside the marker both layers draw
 * the same player at the same frame in the same place, so the cut there is invisible, and the rest of the frame
 * appears around it under the frosted glass with the landing.
 *
 * The player is scrubbed alongside the geometry. Opening, it starts on the frame the card was showing when tapped
 * ([sourceTime]) and plays back to the clip's first frame as the card grows, so the editor's loop then starts where
 * the card left off. Closing, it starts on whatever frame the editor is showing and scrubs to the frame the card will
 * show again when it's revealed, so the video shrinks into the card with no cut.
 *
 * `progress` is animated for the tap-to-open and back-button-close paths, and driven 1:1 by drag translation for the
 * interactive swipe-to-dismiss — the same geometry math serves both. The swipe-to-dismiss gesture is handed to
 * [ClipEditorView] as a pointer-input modifier to attach to its own strip above the crop marker, so it sits where
 * the editor's touches land rather than out here behind it.
 *
 * Presented in a [com.hoiekim.turnip.designsystem.FullScreenCover], whose window shares the activity's coordinates:
 * [sourceFrame] is the card's frame in the window at the tap, the flight's start (opening) and end (closing) point.
 * [sourceTime] is the frame the card was showing when tapped, in asset time: its paused loop's position, or its
 * poster's time when it has no loop; the opening flight starts on it, and a closing flight lands back on it, because
 * the card is still showing it when it's revealed. [thumbnail] is the card's already-decoded poster, drawn under the
 * flying card's video surface so the card has a picture from the first frame of a flight even when the player hasn't
 * decoded one yet. [onFlightStarted] is called the instant the opening flight starts moving — when the presenter
 * should hide the card underneath; not at presentation, since the flight waits for its video surface to be able to
 * show [sourceTime]'s frame first, and until then the card itself is what's on screen. [onDismiss] removes the cover,
 * once a closing flight has landed (`@Environment(\.dismiss)`).
 */
@Composable
fun ClipExpansionContainer(
    sourceFrame: CGRect,
    sourceTime: TimeInterval,
    thumbnail: Bitmap?,
    source: ClipEditorSource,
    onCommit: (ClipEditorResult) -> Unit,
    onFlightStarted: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val viewModel = remember { ClipEditorViewModel(source) }
    val scrubber = remember { FlightScrubber(seek = { time -> viewModel.scrub(time) }) }
    val scope = rememberCoroutineScope()
    val flight = remember { ClipExpansionFlight(sourceTime, source, viewModel, scrubber, scope) }
    flight.onCommit = onCommit
    flight.onFlightStarted = onFlightStarted
    flight.onDismiss = onDismiss
    DisposableEffect(Unit) {
        onDispose {
            scrubber.cancel()
            viewModel.close()
        }
    }
    LaunchedEffect(Unit) { flight.armOpenFlight() }
    val dismissGesture = remember(flight) { Modifier.dismissDrag(flight) }
    val progress = flight.progress

    // The editor lays its back chevron down the vertical bar (`VerticalBarColumnOverlay`). Read out here: the
    // container reaches past the safe area.
    MeasuresVerticalBar {
        BoxWithConstraints(modifier.fillMaxSize()) {
            val screenRect = CGRect(0.0, 0.0, maxWidth.value.toDouble(), maxHeight.value.toDouble())
            // The card is the editor's crop marker: the video placed in it exactly as the editor places it under the
            // marker, so inside the marker the settled card and the editor's own surface are the same picture. The
            // flight shows the crop and nothing outside it; the rest of the frame, under the editor's frosted
            // surround, only appears once the card has landed and the editor's own edge-to-edge surface takes over.
            val destination = flight.measuredMarker ?: flight.fallbackMarker(screenRect)
            // The card's whole content, in its own coordinates: what the card shows, and so the part of the card the
            // window starts on.
            val focus = CGRect(CGPoint.zero, destination.size)

            // System Back is the editor's back chevron by another route: the edits handed back, then the flight
            // home. Registered before the editor's own content, so a handler the editor installs takes precedence.
            BackHandler { flight.closeCommitting() }

            Box(
                Modifier
                    .fillMaxSize()
                    .expansionCrossfade(
                        progress = { progress.value },
                        inflection = ExpansionFlightGeometry.scrimCrossfadeInflection,
                        steepness = ExpansionFlightGeometry.scrimCrossfadeSteepness,
                    )
                    .background(TurnipTheme.colors.background),
            )

            CardLayer(
                flight = flight,
                viewModel = viewModel,
                thumbnail = thumbnail,
                focus = focus,
                // Laid out at the marker — fixed, not animated — with the flight modifier doing the actual flight on
                // top: its window never reaches past the card's bounds, so only the crop ever shows.
                modifier = Modifier
                    .expansionFlight(
                        progress = { progress.value },
                        sourceFrame = sourceFrame,
                        destination = destination,
                        focus = focus,
                        sourceCornerRadius = ClipExpansionContainer.sourceCornerRadius,
                    )
                    // Rendered as one group before any opacity touches it, and the hard cut to the editor's video
                    // surface: unanimated, since `hasLanded` is only ever written as a cut.
                    .graphicsLayer {
                        compositingStrategy = CompositingStrategy.Offscreen
                        alpha = if (flight.hasLanded) 0f else 1f
                    },
            )

            // Over the card, fading in with the flight: the editor's chrome (its top row, the playback pill, the
            // trim slider) cross-fades in place over the growing picture, while its own video surface, frosted
            // surround and marker outline stay hidden under `LocalExpansionHasLanded` until the card has landed.
            CompositionLocalProvider(
                LocalExpansionHasLanded provides flight.hasLanded,
                LocalClipEditorCropMarkerFrameReporter provides flight::reportMarker,
            ) {
                Box(
                    Modifier
                        .fillMaxSize()
                        .expansionCrossfade(
                            progress = { progress.value },
                            inflection = ExpansionFlightGeometry.chromeCrossfadeInflection,
                            steepness = ExpansionFlightGeometry.chromeCrossfadeSteepness,
                        )
                        .blocksNewTouches { !flight.hasLanded },
                ) {
                    ClipEditorView(
                        viewModel = viewModel,
                        onCommit = onCommit,
                        onRequestClose = flight::close,
                        dismissGesture = dismissGesture,
                        onDismiss = onDismiss,
                    )
                }
            }
        }
    }
}

/** [ClipExpansionContainer]'s statics. */
object ClipExpansionContainer {
    /**
     * How long the opening flight waits for the card's video surface before starting anyway, with the poster standing
     * in for a frame that never came.
     */
    const val surfaceReadinessTimeout: TimeInterval = 0.3

    /**
     * The card's own corner radius as the flight starts; it eases to 0 as the card grows, matching the editor's
     * sharp-cornered preview.
     */
    const val sourceCornerRadius: CGFloat = 8.0

    /** The least a touch travels, in dp, before the swipe-to-dismiss takes it (`DragGesture(minimumDistance: 8)`). */
    const val dismissMinimumDistance: CGFloat = 8.0

    /**
     * UIKit's normal deceleration rate, per millisecond: what a drag's predicted end assumes the finger's speed decays
     * by after it lifts.
     */
    private const val decelerationRate: Double = 0.998

    /**
     * Where a drag would have stopped had it kept going and slowed as a flick does — SwiftUI's
     * `predictedEndTranslation` — from its [translation] and its [velocity] at the lift (dp, dp per second): the
     * deceleration's projected distance, `velocity · rate / (1 − rate)` in milliseconds, past the lift.
     */
    fun predictedEndTranslation(translation: CGFloat, velocity: CGFloat): CGFloat =
        translation + velocity / 1000 * decelerationRate / (1 - decelerationRate)

    /**
     * The frame a closing flight scrubs to: [sourceTime] when the card will show the same clip it did at the tap —
     * its loop resumes from where it paused — or the new window's midpoint, the card's new poster frame, when an edit
     * means the card rebuilds anyway. [duration] is the asset's, once loaded, which the editor clamped the opening
     * window to.
     */
    fun landingTime(
        source: ClipEditorSource,
        result: ClipEditorResult,
        duration: TimeInterval?,
        sourceTime: TimeInterval,
    ): TimeInterval {
        val originalWindow = duration?.let { ClipEditorViewModel.clamped(source.window, it) } ?: source.window
        val isUnchanged = result.window == originalWindow &&
            result.cropRect == source.cropRect &&
            result.followCrop == source.followCrop
        return if (isUnchanged) sourceTime else (result.window.startTime + result.window.endTime) / 2
    }
}

/**
 * The flight's state and steps, outside the composable so the gesture, the effects and the timers all read the live
 * values: an effect's lambda can capture an earlier composition's state.
 */
private class ClipExpansionFlight(
    private val sourceTime: TimeInterval,
    private val source: ClipEditorSource,
    private val viewModel: ClipEditorViewModel,
    private val scrubber: FlightScrubber,
    private val scope: CoroutineScope,
) {
    val progress = Animatable(0f)

    /**
     * The editor's crop marker frame, as `LocalClipEditorCropMarkerFrameReporter` reports it — the flight's
     * destination. Live through the opening flight (a newly composed view's first reports settle over a few passes)
     * and frozen from the moment a close can begin ([acceptsDestinationUpdates]).
     */
    var measuredMarker: CGRect? by mutableStateOf(null)
        private set

    /**
     * The two readiness signals the opening flight waits for, and whether it has started. The card's video surface
     * is transparent until the player has decoded a frame, and that frame is only the right one once the seek to
     * [sourceTime] has completed; starting the flight before both would grow either an empty window or the wrong
     * frame over the hidden card.
     */
    var isSeekedToSource: Boolean by mutableStateOf(false)
        private set
    private var isSurfaceReady = false
    var hasStartedOpenFlight: Boolean by mutableStateOf(false)
        private set

    /**
     * Whether the card has landed on the editor's preview: `true` from the opening flight's completion until the first
     * frame of any close. Drives the hard cut between the card and the editor's video surface — both read it, and it's
     * only written as a cut ([setLanded]).
     */
    var hasLanded: Boolean by mutableStateOf(false)
        private set

    /**
     * Gates [measuredMarker] updates: `true` through the opening flight, `false` from the first move of an
     * interactive drag or from the moment [close] runs, whichever comes first. Once the user could be leaving, the
     * flight's endpoint shouldn't keep tracking a value that could still move underneath it. A drag that springs back
     * reopens it once the card has landed again, so the next close aims at wherever the marker has settled.
     */
    private var acceptsDestinationUpdates = true

    /**
     * True from a drag's first move until it ends or the system takes it. A drag the system cancels never reaches its
     * end, and its reset ([cancelDrag]) runs from the gesture's own cleanup instead.
     */
    var isDragging = false

    /** The progress the drag last set, which the [progress] write it launched may not have applied yet. */
    private var dragProgress: Float? = null

    /**
     * The frame the editor was showing when an interactive drag began scrubbing, so a cancelled drag can scrub back
     * to it. `null` while no drag is in progress.
     */
    private var dragScrubOrigin: TimeInterval? = null

    /**
     * Set by [close], so a deferred step from an earlier flight (releasing playback after an open, resuming it after a
     * cancelled drag) that lands after the user has already started leaving does nothing instead of restarting the
     * loop under the closing scrub.
     */
    private var isClosing = false

    var onCommit: (ClipEditorResult) -> Unit = {}
    var onFlightStarted: () -> Unit = {}
    var onDismiss: () -> Unit = {}

    private val flightDuration = ExpansionFlightGeometry.flightDuration

    fun reportMarker(frame: CGRect) {
        if (!acceptsDestinationUpdates || frame == CGRect.zero) return
        measuredMarker = frame
    }

    /**
     * A placeholder marker for the brief window before the editor's own report arrives: the marker depends only on
     * the editor's layout, not on media, so the real frame lands with the editor's first layout pass — before the
     * flight, which waits on the player, can start. The same marker rule over a rough stage band, so even that first
     * frame is close.
     */
    fun fallbackMarker(screen: CGRect): CGRect {
        val stage = screen.insetBy(0.0, screen.height * 0.15)
        return ClipEditorStage.markerRect(stage, viewModel.targetAspectRatio)
    }

    private val landingTime: TimeInterval
        get() = ClipExpansionContainer.landingTime(source, viewModel.result, viewModel.duration, sourceTime)

    /** Writes [hasLanded] as a cut, so the card/editor swap it drives is one unanimated frame. */
    private fun setLanded(landed: Boolean) {
        if (hasLanded == landed) return
        withAnimationsDisabled { hasLanded = landed }
    }

    // Opening

    /**
     * Seeks the shared player to [sourceTime] and starts the flight once the card can show that frame — or after
     * [ClipExpansionContainer.surfaceReadinessTimeout], with the poster standing in.
     */
    fun armOpenFlight() {
        scope.launch {
            viewModel.holdPlayback(sourceTime)
            isSeekedToSource = true
            startOpenFlightIfReady(force = false)
        }
        scope.launch {
            delay(millis(ClipExpansionContainer.surfaceReadinessTimeout))
            startOpenFlightIfReady(force = true)
        }
    }

    fun surfaceDidBecomeReady() {
        isSurfaceReady = true
        startOpenFlightIfReady(force = false)
    }

    private fun startOpenFlightIfReady(force: Boolean) {
        if (hasStartedOpenFlight || !(force || (isSeekedToSource && isSurfaceReady))) return
        hasStartedOpenFlight = true
        onFlightStarted()
        ExpansionFlightGeometry.animateFlight(scope, progress, 1f) {
            if (isClosing) return@animateFlight
            setLanded(true)
            viewModel.releasePlayback()
        }
        scrubber.animate(sourceTime, viewModel.window.startTime, flightDuration)
    }

    // Closing

    /**
     * A drag's move: drives `progress` directly from its downward translation (dp) — the same geometry math the
     * open/close flights use, sampled live instead of animated — and scrubs the player in step with it.
     */
    fun dragChanged(translation: CGFloat) {
        acceptsDestinationUpdates = false
        setLanded(false)
        val origin = dragScrubOrigin ?: viewModel.beginPresenterScrub()
        dragScrubOrigin = origin
        val travel = ExpansionFlightGeometry.progress(translation)
        dragProgress = travel.toFloat()
        scope.launch { progress.snapTo(travel.toFloat()) }
        scrubber.request(origin + (landingTime - origin) * (1 - travel))
    }

    /**
     * A released drag: one that carried the card far enough, or a downward flick, closes; a short or slow one springs
     * back to fully open. A committing release is the editor's back navigation by another route (`docs/UIUX.md`
     * § "Clip Detail / Editor"), so it hands the edits back through `onCommit` exactly as the editor's own back
     * chevron does before closing — the editor holds its draft until it's left, and nothing else delivers it. A
     * cancelled drag commits nothing: the editor stays open.
     */
    fun dragEnded(translation: CGFloat, predictedTranslation: CGFloat) {
        if (ExpansionFlightGeometry.dismissCommits(translation, predictedTranslation)) {
            closeCommitting()
        } else {
            cancelDrag()
        }
    }

    /** The editor's edits handed back, then the flight home: its back chevron's path, for Back and a drag. */
    fun closeCommitting() {
        if (isClosing) return
        onCommit(viewModel.result)
        close()
    }

    /**
     * Flies back to fully open and scrubs the player back to the frame the drag started on, then resumes playback if
     * the user hadn't paused it.
     */
    fun cancelDrag() {
        val current = dragProgress ?: progress.value
        dragProgress = null
        if (current < 1f) {
            ExpansionFlightGeometry.animateFlight(scope, progress, 1f) {
                // Not if another drag has started, or a close, while this snap-back ran.
                if (isDragging || isClosing) return@animateFlight
                setLanded(true)
                acceptsDestinationUpdates = true
            }
        } else {
            // The drag never moved the card (it only ever went up), so there is nothing to animate and no completion
            // to wait for.
            setLanded(true)
            acceptsDestinationUpdates = true
        }
        val origin = dragScrubOrigin ?: return
        dragScrubOrigin = null
        scrubber.animate(viewModel.currentTime, origin, flightDuration)
        scope.launch {
            delay(millis(flightDuration))
            if (dragScrubOrigin != null || isClosing) return@launch
            viewModel.endPresenterScrub()
        }
    }

    /**
     * Reverse flight back to the card, scrubbing the player from the frame it's showing to [landingTime], then — once
     * it's visually landed — the actual dismiss, with no system transition ([SystemTransition.dismiss]).
     */
    fun close() {
        if (isClosing) return
        acceptsDestinationUpdates = false
        isClosing = true
        setLanded(false)
        val from = viewModel.beginPresenterScrub()
        dragScrubOrigin = null
        dragProgress = null
        scope.launch { progress.animateTo(0f, ExpansionFlightGeometry.flightCurve.spec()) }
        scrubber.animate(from, landingTime, flightDuration)
        dismissAfterLanding(delay = flightDuration + 0.05)
    }

    /**
     * Dismisses once the flight has visually landed — [delay] after it began, and never before the scrub's final seek
     * has put the landing frame on screen.
     */
    private fun dismissAfterLanding(delay: TimeInterval) {
        scope.launch {
            delay(millis(delay))
            scrubber.waitUntilDone()
            SystemTransition.dismiss { onDismiss() }
        }
    }

    private fun millis(seconds: TimeInterval): Long = (seconds * 1000).roundToLong()
}

/**
 * The flying card: the editor's video surface at the marker, over the card's poster once the flight has started. The
 * surface is invisible until the seek to the source time has completed, so a frame the player happened to have
 * before that never shows over the card; the poster only joins once the flight has started, so that while the card
 * still sits transparent over the visible card underneath, nothing covers it.
 */
@Composable
private fun CardLayer(
    flight: ClipExpansionFlight,
    viewModel: ClipEditorViewModel,
    thumbnail: Bitmap?,
    focus: CGRect,
    modifier: Modifier = Modifier,
) {
    Box(modifier) {
        Box(
            Modifier
                .fillMaxSize()
                .clearAndSetSemantics {},
        ) {
            if (flight.hasStartedOpenFlight) {
                // The card's poster at the crop marker — it's the crop rect's content, already adjusted the way the
                // card shows it — or the card's placeholder fill without one.
                if (thumbnail != null) {
                    Image(
                        bitmap = thumbnail.asImageBitmap(),
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    Box(
                        Modifier
                            .fillMaxSize()
                            .background(TurnipTheme.colors.quaternarySystemFill),
                    )
                }
            }
            // The same placement the editor's stage uses, from a marker of the same size: the surface itself hides
            // the player until the displayed size is known, so no guessed geometry ever shows over the card before
            // the editor has prepared.
            ClipEditorVideoSurface(
                frames = viewModel.previewFrames,
                track = viewModel.trackGeometry,
                geometry = viewModel.previewOverlay?.let { it.videoSize to it.cropRect },
                marker = focus,
                pan = viewModel.previewPan,
                onReadyForDisplay = flight::surfaceDidBecomeReady,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer { alpha = if (flight.isSeekedToSource) 1f else 0f },
            )
        }
        // Lets a UI test read this layer's laid-out (pre-transform, i.e. settled) frame, to verify it tracks the real
        // destination rather than a placeholder. An element of the card's own size rather than the card itself: the
        // video inside lays the whole frame out past the card's bounds.
        Box(
            Modifier
                .fillMaxSize()
                .testTag("expansion-card"),
        )
    }
}

/**
 * The interactive swipe-to-dismiss, as the pointer-input modifier the editor attaches: a drag of at least
 * [ClipExpansionContainer.dismissMinimumDistance] in any direction, its translation counted from the touch-down,
 * driving the flight while it moves and deciding on the lift. A touch a control under it already took, or one that
 * lands while the editor isn't taking touches, never starts one. A drag the system takes runs the cancel-spring
 * from the gesture's cleanup, since it never reaches its lift.
 */
private fun Modifier.dismissDrag(flight: ClipExpansionFlight): Modifier = pointerInput(flight) {
    val minimumDistance = ClipExpansionContainer.dismissMinimumDistance.toFloat() * density
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = true)
        val tracker = VelocityTracker()
        tracker.addPosition(down.uptimeMillis, down.position)
        var isDragging = false
        var didEnd = false
        try {
            while (true) {
                val event = awaitPointerEvent()
                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                tracker.addPosition(change.uptimeMillis, change.position)
                val translation: Offset = change.position - down.position
                if (!change.pressed) {
                    if (isDragging) {
                        didEnd = true
                        val velocity = tracker.calculateVelocity().y / density
                        val translationY = (translation.y / density).toDouble()
                        flight.dragEnded(
                            translation = translationY,
                            predictedTranslation = ClipExpansionContainer.predictedEndTranslation(
                                translationY,
                                velocity.toDouble(),
                            ),
                        )
                    }
                    break
                }
                if (!isDragging) {
                    if (change.isConsumed) break
                    if (translation.getDistance() < minimumDistance) continue
                    isDragging = true
                    flight.isDragging = true
                }
                change.consume()
                flight.dragChanged((translation.y / density).toDouble())
            }
        } finally {
            if (isDragging) {
                flight.isDragging = false
                if (!didEnd) flight.cancelDrag()
            }
        }
    }
}

/**
 * SwiftUI's `.allowsHitTesting(false)` while [isBlocked]: a touch that lands then goes to nothing under this view. A
 * touch already under way when it turns on keeps going — the interactive dismiss turns it on with its own first move.
 */
internal fun Modifier.blocksNewTouches(isBlocked: () -> Boolean): Modifier = pointerInput(Unit) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        if (!isBlocked()) return@awaitEachGesture
        down.consume()
        while (true) {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            event.changes.forEach { it.consume() }
            if (event.changes.none { it.pressed }) break
        }
    }
}
