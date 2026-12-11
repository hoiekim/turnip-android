package com.hoiekim.turnip.processing

import android.graphics.Bitmap
import android.os.Handler
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.fadeIn
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBackIos
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCut
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.SeekParameters
import com.hoiekim.turnip.app.*
import com.hoiekim.turnip.designsystem.*
import com.hoiekim.turnip.foundation.CGFloat
import com.hoiekim.turnip.foundation.CGRect
import com.hoiekim.turnip.foundation.CGSize
import com.hoiekim.turnip.foundation.TimeInterval
import com.hoiekim.turnip.home.*
import com.hoiekim.turnip.media.*
import com.hoiekim.turnip.pose.*
import com.hoiekim.turnip.settings.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.min
import kotlin.time.Duration.Companion.seconds

/**
 * The pipeline progress screen (`docs/UIUX.md` § "Processing").
 *
 * The root of Home's expansion when a video is picked. It does *not* start the pipeline on appear: the idle state
 * fills the screen with the picked video (no native playback chrome — a thin scrub bar draws over the bottom) and a
 * "Clip it" button in the top-trailing corner — black background, no title, gallery-app look. "Clip it" pushes
 * [destination] with an empty, `analysisSkipped` result, without running the pipeline; the clip list there offers
 * the choice between analyzing and clipping by hand, and its "Analyze clips" comes back to this screen to run
 * ([ProcessingDestinationActions.analyze]). A run shows real per-frame progress ("Analyzing frame 400 of 1200") over
 * the video, and on success pushes [destination] with the detected clips — including a run that detected zero
 * tricks, which still goes there rather than stopping on this screen; the clip list itself puts up the "no tricks
 * found" notice. Only the error state stays on this screen, with a way back.
 *
 * The success destination is injected rather than hardcoded to Clip List, so Processing never depends on its view:
 * the screen that presents this one supplies [destination], and this screen pushes it over itself, sliding in from
 * the trailing edge as a navigation push does, with system Back popping to Home as the destination's own back
 * button does. The destination also receives [ProcessingDestinationActions]: `popToRoot` — the flow's "back to
 * Home" action — so its back button can skip this screen instead of stepping back through the flow, and `analyze`.
 *
 * [autostart] is `false` from Home (analysis starts from the clip list's "Analyze clips", never automatically).
 * [popToRoot] returns to Home (Home's slide-close), threaded into the destination. [initialPoster] and [poster] are
 * this video's poster frame, drawn under the player until it has decoded a frame of its own, so a screen a swipe
 * just slid into place shows the picture the sliding page did. [previous] and [next] are the videos before and after
 * this one in Home's grid order, reached by swiping right and left — null at either end of the grid, where the swipe
 * gives a little and springs back. [browsingNeighbor] non-null means a swipe has landed on a video still being
 * fetched; after a moment it blocks the screen with the same determinate progress Home shows, which
 * [cancelBrowsing] cancels. [trash] is what the trash beside "Clip it" does (none without it). [onRequestClose]
 * intercepts the back control's close so a presenter can play its reverse transition first, [onDismiss] being the
 * fallback; [dismissGestureHooks] hands a presenter this screen's swipe down live
 * ([ProcessingView.DismissGestureHooks]).
 *
 * The player this screen owns is released when it leaves the composition; a presenter drawing it in a closing
 * flight ([LocalProcessingPlayerReporter]) keeps this screen composed until the flight lands.
 */
@Suppress("ModifierParameter") // The UI contract's fixed order: the Swift init's parameters, then modifier.
@Composable
fun ProcessingView(
    video: SelectedVideo,
    runner: ProcessingRunning = ProcessingPipeline(),
    autostart: Boolean = true,
    popToRoot: () -> Unit = {},
    initialPoster: Bitmap? = null,
    poster: PosterLoader? = null,
    previous: BrowseNeighbor? = null,
    next: BrowseNeighbor? = null,
    browsingNeighbor: VideoLibraryViewModel.Resolution? = null,
    cancelBrowsing: (() -> Unit)? = null,
    trash: VideoTrash? = null,
    onRequestClose: (() -> Unit)? = null,
    dismissGestureHooks: ProcessingView.DismissGestureHooks? = null,
    onDismiss: () -> Unit = {},
    modifier: Modifier = Modifier,
    destination: @Composable (ProcessingResult, ProcessingDestinationActions) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val viewModel = remember { ProcessingViewModel(runner = runner) }
    // Lives as long as the screen, not its page: the destination pushed over the page takes the page out of the
    // composition, and "Analyze clips" brings it back to the same player, poster and geometry.
    val screen = remember { ProcessingScreen(initialPoster) }
    val seeker = remember { FlightScrubber(scope = scope) }

    val latestPrevious = rememberUpdatedState(previous)
    val latestNext = rememberUpdatedState(next)
    val latestIsBrowsing = rememberUpdatedState(browsingNeighbor != null)
    val latestHooks = rememberUpdatedState(dismissGestureHooks)
    val latestOnRequestClose = rememberUpdatedState(onRequestClose)
    val latestOnDismiss = rememberUpdatedState(onDismiss)
    val latestPopToRoot = rememberUpdatedState(popToRoot)
    val swipe = remember {
        ProcessingSwipeState(
            scope = scope,
            host = object : ProcessingSwipeState.Host {
                override val previous: BrowseNeighbor? get() = latestPrevious.value
                override val next: BrowseNeighbor? get() = latestNext.value
                override val isAnalyzing: Boolean get() = viewModel.state is ProcessingViewModel.State.Processing
                override val isBrowsingNeighbor: Boolean get() = latestIsBrowsing.value
                override val dismissGestureHooks: ProcessingView.DismissGestureHooks? get() = latestHooks.value

                override fun pausePlayer() {
                    screen.player?.pause()
                }

                override fun cancelRun() {
                    viewModel.cancel()
                }

                // `close()`: the presenter's own reverse transition when it intercepts the close, else dismiss.
                override fun close() {
                    latestOnRequestClose.value?.invoke() ?: latestOnDismiss.value()
                }
            },
        )
    }

    DisposableEffect(Unit) {
        onDispose {
            seeker.cancel()
            screen.player?.release()
            viewModel.close()
        }
    }

    // A dismissal of the destination that skips its back button (Home's flow pops to root on its own back button)
    // would otherwise reveal the `succeeded` page, which draws nothing: pop to root as the back button does. The
    // list's "Analyze clips" leaves it too, but takes the state out of `succeeded` first (`analyzeFromClips`), so
    // that one stays on this screen for the run.
    LaunchedEffect(viewModel.isShowingClips) {
        if (!viewModel.isShowingClips && viewModel.state == ProcessingViewModel.State.Succeeded) {
            latestPopToRoot.value()
        }
    }

    // The clip list's "Analyze clips": pops back to this screen, which shows the run's progress over the video as a
    // run started anywhere does.
    val analyzeFromClips: () -> Unit = {
        screen.player?.pause()
        viewModel.analyzeFromClips(video, ProcessingView.people)
    }
    val showsDestination = viewModel.isShowingClips && viewModel.result != null
    AnimatedContent(
        targetState = showsDestination,
        modifier = modifier.fillMaxSize(),
        transitionSpec = { navigationPush() },
        label = "ProcessingView destination",
    ) { showing ->
        if (showing) {
            // Before the destination's own handler, which takes Back first when it has one.
            BackHandler { latestPopToRoot.value() }
            // A pushed screen sits on the navigation container's own opaque background.
            Box(Modifier.fillMaxSize().background(Color.Black)) {
                viewModel.result?.let { result ->
                    destination(result, ProcessingDestinationActions(popToRoot = popToRoot, analyze = analyzeFromClips))
                }
            }
        } else {
            ProcessingPage(
                video = video,
                autostart = autostart,
                poster = poster,
                previous = previous,
                next = next,
                browsingNeighbor = browsingNeighbor,
                cancelBrowsing = cancelBrowsing,
                trash = trash,
                viewModel = viewModel,
                screen = screen,
                swipe = swipe,
                seeker = seeker,
            )
        }
    }
}

/** `ProcessingView`'s nested types and statics, beside `@Composable fun ProcessingView` (docs/PORTING.md §5). */
object ProcessingView {
    /**
     * Hands a presenter this screen's own vertical drag, live, instead of this screen deciding commit/cancel itself:
     * `HomeExpansionContainer` drives its flying card's geometry straight off [onChanged]'s translation and owns the
     * commit-or-spring-back rule (`ExpansionFlightGeometry.dismissCommits`). This screen's own
     * [BrowseSwipe.commitDistance]/[BrowseSwipe.flickDistance] threshold ([dismissCommits]) stays as the fallback for
     * a caller that doesn't supply hooks.
     *
     * [onChanged] is called on every update while the vertical axis is locked in, with the drag's raw vertical
     * translation in dp. [onEnded] is called once the drag ends on the vertical axis, with the translation and the
     * predicted end translation — the presenter owns the decision and the close flight from there — and returns
     * whether it committed, so the screen knows it is leaving. [onCancelled] is called when the drag is abandoned
     * before [onEnded] can run (the system cancelled it, or the scrub bar took it over): the presenter's recovery
     * signal, without which its flight would stay stuck mid-close.
     */
    data class DismissGestureHooks(
        val onChanged: (CGFloat) -> Unit,
        val onEnded: (translation: CGFloat, predictedTranslation: CGFloat) -> Boolean,
        val onCancelled: () -> Unit,
    )

    /** How long a committed swipe takes to carry the page the rest of the way off screen. */
    internal const val slideDuration: TimeInterval = 0.25

    /** How long a browse may resolve before its progress overlay goes up: a local video lands before then. */
    internal const val browsingOverlayDelay: TimeInterval = 0.4

    /** How far a finger moves, in dp, before this screen's swipe recognizes a drag (SwiftUI's `minimumDistance`). */
    internal const val swipeMinimumDistance: CGFloat = 20.0

    /**
     * Whose tricks a run here cuts clips for: everyone the pose model finds, each with clips of their own. The screen
     * offers no choice, and neither does the camera, whose fully covered takes never pass through here.
     */
    internal val people: PersonMode = PersonMode.everyone

    /**
     * The tolerance of the seeks that keep the picture on the frame a run is analyzing: within a tenth of a second
     * either side, so each lands on a nearby decodable frame rather than decoding from a keyframe to an exact one.
     */
    internal val progressSeekParameters: SeekParameters = SeekParameters(100_000L, 100_000L)

    /**
     * Whether [translation] reads as the start of a downward swipe rather than a horizontal browse: more vertical
     * travel than horizontal, and moving down rather than up (an upward drag isn't a gesture this screen gives
     * meaning to, so it's treated as the horizontal branch, which a translation with so little width leaves inert).
     */
    fun isDownwardTranslation(translation: CGSize): Boolean =
        translation.height > 0 && abs(translation.height) > abs(translation.width)

    /**
     * Whether a swipe down that lifted at [translation] with [predictedTranslation] closes the screen, for a
     * presenter that doesn't drive the dismiss itself: [BrowseSwipe]'s commit distance, or its flick.
     */
    fun dismissCommits(translation: CGFloat, predictedTranslation: CGFloat): Boolean =
        translation >= BrowseSwipe.commitDistance || predictedTranslation >= BrowseSwipe.flickDistance

    /**
     * AVFoundation's `AVMakeRect(aspectRatio:insideRect:)`: the largest rect of [aspectRatio]'s shape that fits
     * inside [insideRect], centered in it — where the player's `resizeAspect` gravity draws the video. A degenerate
     * aspect ratio gives an empty rect at the center.
     */
    fun aspectFitRect(aspectRatio: CGSize, insideRect: CGRect): CGRect {
        if (!(aspectRatio.width > 0 && aspectRatio.height > 0)) {
            return CGRect(insideRect.midX, insideRect.midY, 0.0, 0.0)
        }
        val scale = min(insideRect.width / aspectRatio.width, insideRect.height / aspectRatio.height)
        val width = aspectRatio.width * scale
        val height = aspectRatio.height * scale
        return CGRect(insideRect.midX - width / 2, insideRect.midY - height / 2, width, height)
    }
}

/**
 * Which way `ProcessingView`'s single swipe gesture is currently committed to acting: browse (horizontal) or dismiss
 * (vertical). Locked in per drag by [ProcessingSwipeState.dragAxis].
 */
internal enum class DragAxis {
    horizontal,
    vertical,
}

/**
 * What the screen keeps across its page leaving and coming back (the destination pushed over it, then "Analyze
 * clips"): the player it owns, the frame size the player shows, and the posters. The Swift view's `@State`s of the
 * same names.
 */
private class ProcessingScreen(initialPoster: Bitmap?) {
    var player: ExoPlayer? by mutableStateOf(null)

    /**
     * The frame size as the player shows it (display orientation), loaded once alongside the player — this screen
     * owns the player, so it owns the geometry the pose overlay needs to land on it too
     * ([VideoTrackGeometry.displayedSize]).
     */
    var displaySize: CGSize? by mutableStateOf(null)

    /**
     * Starts as the initial poster — a poster already in hand is on screen from the first frame, since the poster
     * loads can only deliver one a frame or more later.
     */
    var posterImage: Bitmap? by mutableStateOf(initialPoster)
    val neighborPosters = mutableStateMapOf<BrowseSwipe.Direction, Bitmap>()

    /**
     * The window's size in dp, measured by the swipe's backdrop: how far a committed swipe carries the page so it
     * leaves the screen entirely, where the neighbor pages wait offstage, and the size posters are requested at.
     */
    var pageSize: CGSize by mutableStateOf(CGSize.zero)
}

/**
 * This video's page and the chrome over it: everything `ProcessingView`'s body draws below its navigation push.
 *
 * The back/cancel control and "Clip it" are siblings of the draggable strip, not passengers inside it: they stay
 * floating in place through every swipe — horizontal browse or vertical dismiss — rather than sliding with whichever
 * page is under the finger.
 */
@Composable
private fun ProcessingPage(
    video: SelectedVideo,
    autostart: Boolean,
    poster: PosterLoader?,
    previous: BrowseNeighbor?,
    next: BrowseNeighbor?,
    browsingNeighbor: VideoLibraryViewModel.Resolution?,
    cancelBrowsing: (() -> Unit)?,
    trash: VideoTrash?,
    viewModel: ProcessingViewModel,
    screen: ProcessingScreen,
    swipe: ProcessingSwipeState,
    seeker: FlightScrubber,
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    var showsBrowsingProgress by remember { mutableStateOf(false) }
    // The trash's own question, for a video nothing outside the app asks about (`VideoTrash.asksFirst`).
    var isConfirmingTrash by remember { mutableStateOf(false) }
    var trashFailure by remember { mutableStateOf<String?>(null) }

    val state = viewModel.state
    // The in-flight run's latest progress report, or null outside `processing` — the scrub/overlay's single read of
    // the state's payload. Back/Cancel track the *processing* state rather than `isRunning`: idle is this screen's
    // resting state (analysis starts from the clip list), so it keeps the back chevron to Home.
    val currentProgress = (state as? ProcessingViewModel.State.Processing)?.value
    val isAnalyzing = currentProgress != null
    val isIdle = state == ProcessingViewModel.State.Idle

    // Pauses first: the clip list pushes over this screen, and nothing would pause the player once it is covered.
    val clipIt: () -> Unit = {
        if (!swipe.controlsWait) {
            screen.player?.pause()
            viewModel.skipAnalysis(video)
        }
    }
    val backOrCancel: () -> Unit = { if (!swipe.controlsWait) swipe.handleBackAction() }
    val deleteVideo: () -> Unit = { if (trash != null) swipe.deleteVideo(trash) { trashFailure = it } }
    // Deletes the video, asking first only where nothing else will.
    val trashTapped: () -> Unit = {
        if (!swipe.controlsWait && trash != null) {
            if (trash.asksFirst) isConfirmingTrash = true else deleteVideo()
        }
    }

    // What the back control does, and system Back too.
    BackHandler(onBack = backOrCancel)

    LaunchedEffect(Unit) {
        if (screen.player == null) {
            val newPlayer = ExoPlayer.Builder(context).build()
            newPlayer.setMediaItem(MediaItem(sdrAsset = video.asset))
            newPlayer.prepare()
            seeker.seek = newPlayer.progressSeek()
            screen.player = newPlayer
            // Autoplay on arrival: opening this screen from a video tile is the user's play action, gallery-app
            // style — no separate tap needed.
            newPlayer.play()
        }
        if (screen.displaySize == null) {
            screen.displaySize = loadDisplaySize(video)
        }
        if (autostart) {
            viewModel.start(video, ProcessingView.people)
        }
    }
    DisposableEffect(Unit) {
        onDispose {
            // Pause the player before this page leaves: nothing would pause it afterwards, so its audio would keep
            // playing with no UI to stop it. Every way off this page lands here — swipe down, back, the destination
            // pushed over it — so the pause is on teardown, not on each exit.
            screen.player?.pause()
            viewModel.cancel()
        }
    }
    // Posters are sized to the window, so they wait for the backdrop's first measurement.
    LaunchedEffect(screen.pageSize) {
        loadPosters(screen, poster, previous, next, density.density.toDouble())
    }
    val isBrowsing = browsingNeighbor != null
    LaunchedEffect(isBrowsing) {
        if (!isBrowsing) {
            showsBrowsingProgress = false
            // A browse that lands replaces this screen outright, so the only way back here with the page still
            // parked off screen is a cancelled or failed one.
            swipe.browsingSettled()
            return@LaunchedEffect
        }
        delay(ProcessingView.browsingOverlayDelay.seconds)
        showsBrowsingProgress = true
    }
    // Once analysis is driving the picture, it follows the frame each report was scored on. Free-running playback
    // would fight the scrub on every report, so it pauses too.
    LaunchedEffect(currentProgress?.timestamp) {
        val time = currentProgress?.timestamp ?: return@LaunchedEffect
        val player = screen.player ?: return@LaunchedEffect
        player.pause()
        seeker.request(time)
    }

    Box(
        Modifier
            .fillMaxSize()
            .onSizeChanged { size ->
                val pageSize = CGSize(size.width / density.density.toDouble(), size.height / density.density.toDouble())
                screen.pageSize = pageSize
                swipe.pageWidth = pageSize.width
            }
            // One attachment, covering every page of the strip, the bottom controls and the corner controls: a drag
            // that starts on the chevron or "Clip it" swipes like one that starts anywhere else, without the control
            // acting on it (`controlsWait`). See `videoSwipeGesture`.
            .videoSwipeGesture(swipe),
    ) {
        SwipeStrip(
            state = state,
            previous = previous,
            next = next,
            screen = screen,
            swipe = swipe,
            onRetry = { viewModel.retry(video, ProcessingView.people) },
            onBackHome = { swipe.close() },
        )
        val verticalBar = LocalVerticalBar.current
        if (verticalBar != null) {
            VerticalBarColumn(bar = verticalBar) {
                BackOrCancelButton(isAnalyzing = isAnalyzing, action = backOrCancel)
                if (isIdle) {
                    // A glyph here, as the column is too narrow for the label at larger text.
                    ScrimIconButton(
                        systemImage = Icons.Filled.ContentCut,
                        accessibilityLabel = "Clip it",
                        modifier = Modifier.testTag("processing-clip-it"),
                        action = clipIt,
                    )
                    if (trash != null) TrashButton(isTrashing = swipe.isTrashing, action = trashTapped)
                }
            }
        } else {
            CornerControls(
                isAnalyzing = isAnalyzing,
                isIdle = isIdle,
                hasTrash = trash != null,
                isTrashing = swipe.isTrashing,
                backOrCancel = backOrCancel,
                clipIt = clipIt,
                trashTapped = trashTapped,
            )
        }
        // Last, so it draws over both the strip and the corner controls — it belongs to the video arriving, not to
        // anything on the page leaving, and it blocks the controls too, or a tap during a browse in flight would
        // leave out from under the resolve it's waiting on.
        AnimatedVisibility(
            visible = showsBrowsingProgress && browsingNeighbor != null,
            enter = fadeIn(AnimationCurve.easeIn(0.15).spec()),
            exit = ExitTransition.None,
        ) {
            BrowsingOverlay(resolution = browsingNeighbor, cancel = cancelBrowsing)
        }
    }

    if (isConfirmingTrash) {
        AlertDialog(
            onDismissRequest = { isConfirmingTrash = false },
            title = { Text("Delete Draft?") },
            text = { Text("The video hasn't been saved to Gallery.") },
            confirmButton = {
                TextButton(onClick = {
                    isConfirmingTrash = false
                    deleteVideo()
                }) {
                    Text("Delete Draft", color = TurnipTheme.colors.red)
                }
            },
            dismissButton = {
                TextButton(onClick = { isConfirmingTrash = false }) { Text("Cancel") }
            },
        )
    }
    ErrorAlert(title = "Couldn't delete the video", message = trashFailure, onMessageChange = { trashFailure = it })
}

/**
 * A three-page strip with this video's page in the middle: the neighbors wait one window-width to either side and
 * move with the same drag, so the one being swiped toward enters as this one leaves, the way the root pager's pages
 * slide. While the trash deletes, both stay: the library drops the deleted video, and with it this page's
 * neighbors, before the delete returns the side to slide to, and a page mounted only then would appear already in
 * place rather than slide in.
 */
@Composable
private fun SwipeStrip(
    state: ProcessingViewModel.State,
    previous: BrowseNeighbor?,
    next: BrowseNeighbor?,
    screen: ProcessingScreen,
    swipe: ProcessingSwipeState,
    onRetry: () -> Unit,
    onBackHome: () -> Unit,
) {
    val offset = rememberSettledValue(value = { swipe.dragTranslation.toFloat() }, settle = { swipe.settle })
    Box(Modifier.fillMaxSize()) {
        // The full-window surface the swipe is measured against, black so it reads as the same backdrop the video
        // stage draws. Hidden while an expansion flight is in progress, like the stage's own backdrop: the
        // presenting container's scrim stands in, and a black fill here would dim the flying card underneath.
        Box(Modifier.fillMaxSize().expansionVideoSurface().background(Color.Black))
        val pageWidth = screen.pageSize.width.toFloat()
        if (previous != null || swipe.isTrashing || swipe.trashDirection == BrowseSwipe.Direction.previous) {
            NeighborPage(poster = screen.neighborPosters[BrowseSwipe.Direction.previous]) { offset() - pageWidth }
        }
        if (next != null || swipe.isTrashing || swipe.trashDirection == BrowseSwipe.Direction.next) {
            NeighborPage(poster = screen.neighborPosters[BrowseSwipe.Direction.next]) { offset() + pageWidth }
        }
        Box(Modifier.fillMaxSize().offset { IntOffset(offset().dp.roundToPx(), 0) }) {
            when (state) {
                ProcessingViewModel.State.Idle, is ProcessingViewModel.State.Processing -> VideoStage(
                    screen = screen,
                    progress = (state as? ProcessingViewModel.State.Processing)?.value,
                    onScrubbingChanged = swipe::scrubbingChanged,
                )
                is ProcessingViewModel.State.Failed -> ErrorState(
                    message = state.message,
                    onRetry = onRetry,
                    onBackHome = onBackHome,
                )
                // No completion page: `finish()` sets `succeeded` and pushes the clip-list destination in the same
                // tick, and every way off the destination pops to root, so this branch never stays on screen.
                ProcessingViewModel.State.Succeeded -> Unit
            }
        }
    }
}

/**
 * The video stage: the picked video fills the screen with no native playback chrome ([BareVideoPlayerView]) —
 * gallery-app look, black background, no title, no caption. This backs both idle (scrub bar over the bottom) and
 * processing (progress overlay over the bottom instead, [progress] non-null) — the video stays on screen and paused
 * behind the progress UI rather than the analysis replacing it with a separate page.
 */
@Composable
private fun VideoStage(screen: ProcessingScreen, progress: ProcessingProgress?, onScrubbingChanged: (Boolean) -> Unit) {
    val player = screen.player
    val displaySize = screen.displaySize
    val posterImage = screen.posterImage
    val reportPlayer = LocalProcessingPlayerReporter.current
    val reportFrame by rememberUpdatedState(LocalProcessingVideoFrameReporter.current)
    Box(Modifier.fillMaxSize()) {
        // The backdrop and the picture: an expansion flight's card draws both until it lands, so they stay hidden
        // until then while the controls above fade in over it.
        Box(Modifier.fillMaxSize().expansionVideoSurface().background(Color.Black)) {
            // Under the player, which is transparent until it has decoded a frame: the same letterbox fit, so the
            // first decoded frame lands exactly over it.
            if (posterImage != null) PosterImage(posterImage)
            if (player != null) {
                BareVideoPlayerView(player = player, modifier = Modifier.fillMaxSize())
                // Hands the player itself outward too, so the expansion transition's card can draw the same frames
                // this stage draws and scrub them on close.
                LaunchedEffect(player, reportPlayer) { reportPlayer(player) }
            }
        }
        if (player == null) {
            CircularProgressIndicator(
                modifier = Modifier.align(Alignment.Center).size(20.dp),
                color = Color.White,
                strokeWidth = 2.dp,
            )
        }
        if (displaySize != null) {
            // Reports the video's actual letterboxed rect (window space), not this stage's own full-screen bounds,
            // so an expansion transition flying in from Home can land its card exactly where the video's pixels are
            // instead of the surrounding black bars — the math the pose overlay below draws with, reported outward.
            Box(
                Modifier
                    .fillMaxSize()
                    .onNonZeroFrameChange { frame -> reportFrame(ProcessingView.aspectFitRect(displaySize, frame)) },
            )
        }
        if (progress != null) {
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.45f)))
            if (displaySize != null) PoseOverlay(skeletons = progress.skeletons, displaySize = displaySize)
        }
        // A full-width band at the bottom, above the system bars, reserving real width for the scrub bar and the
        // progress panel rather than letting them hug their content.
        Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth()) {
            if (progress != null) {
                ProcessingOverlay(progress)
            } else if (player != null) {
                // `onScrubbingChanged` feeds the swipe's scrub latch, so a drag on the track never also carries the
                // page — see `videoSwipeGesture`.
                VideoScrubBar(
                    player = player,
                    onScrubbingChanged = onScrubbingChanged,
                    modifier = Modifier.idleScrubBarPlacement(WindowInsets.safeDrawing),
                )
            }
        }
    }
}

/**
 * The current frame's skeletons, positioned over the exact letterboxed rect [BareVideoPlayerView]'s `resizeAspect`
 * gravity draws the video into — not a full-bleed canvas, which would misalign against the video's own aspect-fit
 * letterbox whenever the source isn't exactly screen-shaped.
 */
@Composable
private fun PoseOverlay(skeletons: List<List<PoseKeypoint>>, displaySize: CGSize) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val frame = ProcessingView.aspectFitRect(
            displaySize,
            CGRect(0.0, 0.0, maxWidth.value.toDouble(), maxHeight.value.toDouble()),
        )
        Box(Modifier.offset(frame.minX.dp, frame.minY.dp).size(frame.width.dp, frame.height.dp)) {
            skeletons.forEachIndexed { index, keypoints ->
                key(index) { PoseOverlayView(keypoints = keypoints, modifier = Modifier.fillMaxSize()) }
            }
        }
    }
}

/**
 * The progress panel drawn over the bottom of the still-visible, paused video — replaces the idle scrub bar in the
 * same bottom band rather than replacing the video stage itself. Its dim reaches down under the system bars.
 */
@Composable
private fun ProcessingOverlay(progress: ProcessingProgress) {
    Column(
        Modifier
            .fillMaxWidth()
            .background(Color.Black.copy(alpha = 0.55f))
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))
            .padding(16.dp)
            .padding(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        val fraction = progress.fraction
        if (fraction != null) {
            LinearProgressIndicator(
                progress = { fraction.toFloat() },
                modifier = Modifier
                    .fillMaxWidth()
                    .semantics {
                        contentDescription = "Analysis progress"
                        stateDescription = progress.label
                    }
                    .testTag("analysis-progress"),
                color = Color.White,
                trackColor = TurnipTheme.colors.systemFill,
                strokeCap = StrokeCap.Round,
                gapSize = 0.dp,
                drawStopIndicator = {},
            )
        } else {
            CircularProgressIndicator(
                modifier = Modifier
                    .size(20.dp)
                    .semantics {
                        contentDescription = "Analyzing video"
                        stateDescription = progress.label
                    }
                    .testTag("analysis-progress"),
                color = Color.White,
                strokeWidth = 2.dp,
            )
        }
        Text(progress.label, style = TurnipTheme.typography.headline, color = Color.White)
        Text(
            "This runs fully on-device and can take a while for long videos.",
            modifier = Modifier.padding(horizontal = 16.dp),
            style = TurnipTheme.typography.caption,
            color = Color.White.copy(alpha = 0.7f),
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun ErrorState(message: String, onRetry: () -> Unit, onBackHome: () -> Unit) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        StatusStateView(
            systemImage = Icons.Outlined.WarningAmber,
            title = "Couldn't analyze this video",
            // A runtime failure string, already in its final form.
            message = message,
        ) {
            Column(
                Modifier.padding(top = 8.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Button(onClick = onRetry, modifier = Modifier.testTag("processing-retry")) { Text("Retry") }
                TextButton(onClick = onBackHome, modifier = Modifier.testTag("processing-back-home")) {
                    Text("Back to Home")
                }
            }
        }
    }
}

/**
 * The page for the video one swipe away, laid out like the page in its idle state: the poster aspect-fit into the
 * full window exactly as [BareVideoPlayerView] fits the video itself, over the same resting scrub bar the arriving
 * screen will draw — so what slides in is the screen about to land, and landing changes nothing but the poster
 * giving way to the player. No chevron or "Clip it" of its own: the corner controls are fixed siblings of the whole
 * strip. Inert: nothing here takes a touch, and nothing here is an accessibility element — the real scrub bar
 * arrives with the real screen, and one a screen-width offstage would still be found by anything walking the tree.
 * [offset] is where the page sits, in dp, read at layout time.
 */
@Composable
private fun NeighborPage(poster: Bitmap?, offset: () -> Float) {
    Box(
        Modifier
            .fillMaxSize()
            .offset { IntOffset(offset().dp.roundToPx(), 0) }
            .clearAndSetSemantics {},
    ) {
        Box(Modifier.fillMaxSize().background(Color.Black))
        if (poster != null) PosterImage(poster)
        Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth()) {
            VideoScrubBar.Placeholder(Modifier.idleScrubBarPlacement(WindowInsets.safeDrawing))
        }
        // Over the stand-in bar's buttons, so a touch lands here rather than on them.
        TouchBlocker(Modifier.fillMaxSize())
    }
}

/**
 * A swipe-triggered browse reports the same way Home's first resolve does ([ResolutionProgressContent]), over a
 * full-screen dim that takes the touches meant for what's under it.
 */
@Composable
private fun BrowsingOverlay(resolution: VideoLibraryViewModel.Resolution?, cancel: (() -> Unit)?) {
    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.55f))
            .blocksTouchesBelow()
            .windowInsetsPadding(WindowInsets.safeDrawing),
        contentAlignment = Alignment.Center,
    ) {
        ResolutionProgressContent(resolution = resolution, cancel = cancel, cancelIdentifier = "cancel-browsing")
    }
}

/**
 * The corner controls along the top edge: back (or Cancel while a run is in flight) where a bar's leading item would
 * sit, and the trash, then "Clip it", across from it where its trailing items would. "Clip it" and the trash are idle
 * only: a run in flight leaves Cancel as the one control, and the error state has its own buttons.
 */
@Composable
private fun CornerControls(
    isAnalyzing: Boolean,
    isIdle: Boolean,
    hasTrash: Boolean,
    isTrashing: Boolean,
    backOrCancel: () -> Unit,
    clipIt: () -> Unit,
    trashTapped: () -> Unit,
) {
    Box(
        Modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)),
    ) {
        BackOrCancelButton(
            isAnalyzing = isAnalyzing,
            action = backOrCancel,
            modifier = Modifier.align(Alignment.TopStart).screenHeaderItemPlacement(),
        )
        if (isIdle) {
            Row(
                Modifier.align(Alignment.TopEnd).screenHeaderItemPlacement(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (hasTrash) TrashButton(isTrashing = isTrashing, action = trashTapped)
                ScrimTextButton("Clip it", modifier = Modifier.testTag("processing-clip-it"), action = clipIt)
            }
        }
    }
}

/**
 * Back to Home, or — while a run is in flight — cancel it, which also leaves. The same scrim-circle button the camera
 * floats over its preview, since with no top bar this screen's chrome sits over its media the same way. At the top
 * of the vertical bar where there is one.
 */
@Composable
private fun BackOrCancelButton(isAnalyzing: Boolean, action: () -> Unit, modifier: Modifier = Modifier) {
    if (isAnalyzing) {
        ScrimIconButton(
            systemImage = Icons.Filled.Close,
            accessibilityLabel = "Cancel",
            modifier = modifier.testTag("processing-cancel"),
            action = action,
        )
    } else {
        ScrimIconButton(
            systemImage = Icons.AutoMirrored.Filled.ArrowBackIos,
            accessibilityLabel = "Back to Home",
            modifier = modifier.testTag("processing-back"),
            action = action,
        )
    }
}

@Composable
private fun TrashButton(isTrashing: Boolean, action: () -> Unit) {
    ScrimIconButton(
        systemImage = Icons.Outlined.Delete,
        accessibilityLabel = "Delete Video",
        modifier = Modifier.testTag("processing-delete"),
        isBusy = isTrashing,
        action = action,
    )
}

@Composable
private fun PosterImage(bitmap: Bitmap) {
    val image = remember(bitmap) { bitmap.asImageBitmap() }
    Image(bitmap = image, contentDescription = null, modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
}

/** A transparent layer that takes the touches landing on it, so nothing under it acts on them. */
@Composable
private fun TouchBlocker(modifier: Modifier) {
    Box(modifier.blocksTouchesBelow())
}

/**
 * Takes the touches landing on this element away from the siblings drawn under it, as an opaque SwiftUI view does,
 * without consuming them: the screen's swipe, on an ancestor, still sees every one.
 */
private fun Modifier.blocksTouchesBelow(): Modifier = pointerInput(Unit) {
    awaitEachGesture { awaitFirstDown(requireUnconsumed = false) }
}

/**
 * Where the idle scrub bar sits at the bottom, shared by the real bar and a neighbor page's stand-in so the page that
 * slides in lands with its bar exactly where it was: above the system bars ([safeDrawing], the window's
 * `WindowInsets.safeDrawing`), 16 dp in from the sides, 8 dp up.
 */
private fun Modifier.idleScrubBarPlacement(safeDrawing: WindowInsets): Modifier =
    windowInsetsPadding(safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))
        .padding(horizontal = 16.dp)
        .padding(bottom = 8.dp)

/**
 * A right drag uncovers the previous video, a left drag the next, and a down drag leaves the screen the same way the
 * back control does: the whole strip follows a horizontal finger, springs back if it falls short, and at either end
 * of the grid gives only a little — [BrowseSwipe] owns that arithmetic, including the flick that commits a short
 * drag, and its commit distance and flick serve the down-swipe's fallback too.
 *
 * Attached once, on the element holding the whole page and its controls, and run in the [PointerEventPass.Initial]
 * pass — ahead of every control under it, and without consuming anything — so it runs alongside them rather than
 * competing for the touch, as SwiftUI's `simultaneousGesture` does:
 * - a control under the finger keeps its own tap: a drag that falls short and lifts on it is still its tap, while
 *   one that a committed swipe is carrying away finds `controlsWait` set by the time the control's click (later in
 *   the same lift) runs;
 * - the scrub bar's track claims its drags: its `onScrubbingChanged` reaches [ProcessingSwipeState] on the touch-down
 *   itself (its minimum distance is 0, this one's [ProcessingView.swipeMinimumDistance]), and the swipe latches it
 *   for the whole drag ([ProcessingSwipeState.dragWasScrub]); a report arriving after this has moved the page undoes
 *   that at once.
 *
 * The axis is locked in from the drag's first recognized movement. A lift that arrives already consumed is the
 * system cancelling the drag (Compose delivers a cancellation as a consumed lift): it ends the touch without acting.
 */
private fun Modifier.videoSwipeGesture(swipe: ProcessingSwipeState): Modifier = pointerInput(swipe) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        val velocityTracker = VelocityTracker()
        velocityTracker.addPosition(down.uptimeMillis, down.position)
        var isRecognized = false
        try {
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                val translation = translationInDp(change.position - down.position)
                if (!change.pressed) {
                    if (isRecognized && !change.isConsumed) {
                        val velocity = velocityTracker.calculateVelocity()
                        val predicted = CGSize(
                            BrowseSwipe.predictedEndTranslation(translation.width, velocity.x / density.toDouble()),
                            BrowseSwipe.predictedEndTranslation(translation.height, velocity.y / density.toDouble()),
                        )
                        swipe.dragEnded(translation, predicted)
                    }
                    break
                }
                velocityTracker.addPosition(change.uptimeMillis, change.position)
                if (!isRecognized &&
                    hypot(translation.width, translation.height) >= ProcessingView.swipeMinimumDistance
                ) {
                    isRecognized = true
                }
                if (isRecognized) swipe.dragChanged(translation)
            }
        } finally {
            if (isRecognized) swipe.dragTouchEnded()
        }
    }
}

private fun Density.translationInDp(offset: Offset): CGSize =
    CGSize(offset.x / density.toDouble(), offset.y / density.toDouble())

/** The navigation push the destination slides in with, and the pop that takes it away again. */
private fun AnimatedContentTransitionScope<Boolean>.navigationPush(): ContentTransform {
    val curve = AnimationCurve.default
    val transform = if (targetState) {
        slideInHorizontally(curve.spec()) { it } togetherWith slideOutHorizontally(curve.spec()) { -it / 3 }
    } else {
        slideInHorizontally(curve.spec()) { -it / 3 } togetherWith slideOutHorizontally(curve.spec()) { it }
    }
    // The pushed screen draws over the one under it, coming and going.
    transform.targetContentZIndex = if (targetState) 1f else 0f
    return transform using SizeTransform(clip = false)
}

/** The frame size the player shows, or null for a video whose track can't be read. */
private suspend fun loadDisplaySize(video: SelectedVideo): CGSize? = try {
    video.asset.loadVideoTrack()?.geometry?.displayedSize
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    null
}

/**
 * Requests this video's poster and both neighbors' at the window's pixel size, once the window has been measured.
 * Each loads independently; a neighbor whose poster hasn't arrived by the time a swipe starts slides in black until
 * it does.
 */
private suspend fun loadPosters(
    screen: ProcessingScreen,
    poster: PosterLoader?,
    previous: BrowseNeighbor?,
    next: BrowseNeighbor?,
    scale: Double,
) {
    val pageSize = screen.pageSize
    if (pageSize == CGSize.zero) return
    val pixelSize = ThumbnailLoader.pixelSize(pageSize, scale)
    coroutineScope {
        val own = async { poster?.invoke(pixelSize) }
        val previousPoster = async { previous?.poster?.invoke(pixelSize) }
        val nextPoster = async { next?.poster?.invoke(pixelSize) }
        if (screen.posterImage == null) {
            own.await()?.let { screen.posterImage = it }
        }
        previousPoster.await()?.let { screen.neighborPosters[BrowseSwipe.Direction.previous] = it }
        nextPoster.await()?.let { screen.neighborPosters[BrowseSwipe.Direction.next] = it }
    }
}

/**
 * One seek of the progress-driven scrub ([ProcessingView.progressSeekParameters]), returning once the player has a
 * frame there. Run through a [FlightScrubber]'s `request`, so only one is ever in flight: the pipeline reports up to
 * ten times a second, and a seek per report would queue decodes on the file the pipeline's own reader is reading,
 * slowing the very run the screen is showing. A report that lands mid-seek just replaces the pending target.
 */
private fun ExoPlayer.progressSeek(): suspend (TimeInterval) -> Unit = { time ->
    val player = this
    withTimeoutOrNull(PROGRESS_SEEK_TIMEOUT_MILLIS) {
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
            player.addListener(listener)
            player.seek(time, ProcessingView.progressSeekParameters)
            // A seek masks the state to buffering until the new position is ready; one that didn't has nothing to
            // wait for.
            if (player.playbackState != Player.STATE_BUFFERING) {
                player.removeListener(listener)
                if (continuation.isActive) continuation.resume(Unit)
            }
        }
    }
}

/** How long a progress seek is waited on before the next one goes ahead anyway, so a stalled decode can't hold it. */
private const val PROGRESS_SEEK_TIMEOUT_MILLIS = 1_000L

/**
 * The state behind `ProcessingView`'s one drag — browse sideways, dismiss downward — and the slides it and the trash
 * play: the Swift view's swipe `@State`s and the methods that change them, kept out of the composable so the
 * interplay of the axis lock, the scrub latch, a presenter's live dismiss and the committed slide can be exercised
 * without a running gesture. Main thread, like the view; [scope] runs the waits (the slide before a browse lands, the
 * trash's delete).
 */
internal class ProcessingSwipeState(private val scope: CoroutineScope, private val host: Host) {
    /** What the swipe reads from, and does to, the screen around it. */
    interface Host {
        val previous: BrowseNeighbor?
        val next: BrowseNeighbor?

        /** A run in flight, which no swipe — browse or dismiss — may abandon. */
        val isAnalyzing: Boolean

        /** `browsingNeighbor != null`: a browse is resolving the video a swipe landed on. */
        val isBrowsingNeighbor: Boolean
        val dismissGestureHooks: ProcessingView.DismissGestureHooks?

        fun pausePlayer()

        /** Cancels the run in flight. */
        fun cancelRun()

        /** Leaves the screen: the presenter's reverse transition, or a plain dismiss. */
        fun close()
    }

    /**
     * How far the page has been dragged from its resting position by a swipe in progress, and where a committed one
     * has parked it while the neighbor resolves, in dp. Reset by the drag's own end, or — when a committed browse is
     * cancelled rather than landing — by the browse settling with this screen still up ([browsingSettled]).
     */
    var dragTranslation: CGFloat by mutableDoubleStateOf(0.0)
        private set

    /** The slide that last settled the page, which the page animates its offset with ([rememberSettledValue]). */
    var settle: BrowseSwipe.Settle by mutableStateOf(BrowseSwipe.Settle())
        private set

    /**
     * The neighbor a finished swipe committed to. Set from the moment the page starts its slide off screen until the
     * browse lands (this screen is replaced) or falls through (the page springs back); further drags are ignored
     * meanwhile, so an impatient second swipe can't drag the departed video back onto the screen.
     */
    var committedDirection: BrowseSwipe.Direction? by mutableStateOf(null)
        private set

    /** Set once a swipe down commits to closing this screen, and never cleared: the screen is on its way out. */
    var isLeaving: Boolean by mutableStateOf(false)
        private set

    /** Set by the scrub bar while a drag on its track is in progress ([scrubbingChanged]). */
    var isScrubbingVideo: Boolean by mutableStateOf(false)
        private set

    /**
     * Latches [isScrubbingVideo] for the rest of the current drag, once the swipe has seen it true at least once. The
     * track clears [isScrubbingVideo] the instant the finger lifts, which can reach the swipe before its own end
     * does — reading the live flag there would let a scrub that just ended fall through to a browse commit on the
     * same lift. This stays true for that whole drag, and resets only once the drag has ended or been cancelled.
     * Whatever the swipe did before the latch is undone when it latches ([abandonSwipe]).
     */
    var dragWasScrub: Boolean by mutableStateOf(false)
        private set

    /**
     * Which axis a drag committed to on its first recognized movement — set once per drag and read instead of
     * re-deriving from the live translation on every update, so a drag that changes direction mid-flight (right,
     * then down) can't switch branches partway through and strand [dragTranslation] at whatever it last was.
     */
    var dragAxis: DragAxis? by mutableStateOf(null)
        private set

    /**
     * True from the moment a vertical drag locks in until the presenter's `onEnded` (or the cancellation path) has
     * handled it — not reset with [dragAxis], which the drag's end clears before a cancellation would check it.
     */
    private var isTrackingDismissDrag = false

    /** The window's width in dp: how far a committed swipe carries the page. */
    var pageWidth: CGFloat = 0.0

    /** From the trash's delete starting until it has come to something: the trash spins, and the swipe waits. */
    var isTrashing: Boolean by mutableStateOf(false)
        private set

    /**
     * The side the page is sliding away to after the trash deleted its video. That neighbor's page stays in the strip
     * for the slide, though the library, without the deleted video, no longer reports it beside this one.
     */
    var trashDirection: BrowseSwipe.Direction? by mutableStateOf(null)
        private set

    /**
     * Whether a swipe has the page: a drag recognized and not yet ended, a browse that a swipe committed to, still
     * carrying the page away or waiting on the neighbor, or a swipe down that committed to closing the screen. The
     * corner controls don't slide with the page, and a swipe can start on them, so their taps stand down meanwhile
     * rather than act on the video the swipe is leaving. A control's tap runs after the swipe's own end, so a quick
     * flick that lifts on the control relies on the committed state here, not on [dragAxis]. A drag that falls short
     * has already ended, and sprung back, by the time its lift reaches the control, so it still counts as a tap.
     */
    val isSwipeInFlight: Boolean
        get() = dragAxis != null || committedDirection != null || host.isBrowsingNeighbor || isLeaving

    /**
     * Whether the corner controls stand down: while a swipe has the page, and while the trash's delete is coming to
     * something, which can take the screen away from under them.
     */
    val controlsWait: Boolean get() = isSwipeInFlight || isTrashing

    /**
     * Whether a swipe can act right now: not while a run is in flight (a swipe must not abandon it; the back control
     * stays live as a Cancel button for that), and not from the moment one swipe commits until its browse lands or
     * falls through, nor while the trash deletes.
     */
    val canBrowse: Boolean
        get() = !host.isAnalyzing && !host.isBrowsingNeighbor && committedDirection == null && !isTrashing

    /**
     * What the back control does, and what letting go of a committed swipe down does too: cancel a run in flight,
     * then leave either way.
     */
    fun handleBackAction() {
        if (host.isAnalyzing) host.cancelRun()
        host.close()
    }

    /** Leaves the screen. */
    fun close() {
        host.close()
    }

    /** A recognized drag moved to [translation] (dp, from where the finger went down). */
    fun dragChanged(translation: CGSize) {
        if (isScrubbingVideo && !dragWasScrub) {
            dragWasScrub = true
            abandonSwipe()
        }
        if (dragWasScrub) return
        if (dragAxis == null) {
            val axis = if (ProcessingView.isDownwardTranslation(translation)) DragAxis.vertical else DragAxis.horizontal
            dragAxis = axis
            if (axis == DragAxis.vertical) isTrackingDismissDrag = true
        }
        if (dragAxis == DragAxis.vertical) {
            if (!canBrowse) return
            val hooks = host.dismissGestureHooks ?: return
            hooks.onChanged(translation.height)
            return
        }
        if (!canBrowse) return
        dragTranslation = BrowseSwipe.pageOffset(
            translation = translation.width,
            hasPrevious = host.previous != null,
            hasNext = host.next != null,
        )
    }

    /** A recognized drag lifted at [translation], heading for [predictedEndTranslation]. */
    fun dragEnded(translation: CGSize, predictedEndTranslation: CGSize) {
        try {
            if (dragWasScrub) {
                abandonSwipe()
                return
            }
            if (dragAxis == DragAxis.vertical) {
                try {
                    endDismiss(translation.height, predictedEndTranslation.height)
                } finally {
                    isTrackingDismissDrag = false
                }
                return
            }
            // A drag that was never allowed to move the strip has nothing to undo; one that started while browsing
            // was allowed and ended after it stopped being (the run started, say) springs back once its touch ends
            // ([dragTouchEnded]), like a drag that fell short.
            if (!canBrowse) return
            val direction = BrowseSwipe.commit(
                translation = translation.width,
                predictedTranslation = predictedEndTranslation.width,
                hasPrevious = host.previous != null,
                hasNext = host.next != null,
            )
            if (direction == null) {
                springBack()
                return
            }
            commit(direction)
        } finally {
            dragWasScrub = false
            dragAxis = null
        }
    }

    private fun endDismiss(translation: CGFloat, predictedTranslation: CGFloat) {
        if (!canBrowse) return
        val hooks = host.dismissGestureHooks
        if (hooks != null) {
            if (hooks.onEnded(translation, predictedTranslation)) isLeaving = true
            return
        }
        if (ProcessingView.dismissCommits(translation, predictedTranslation)) {
            isLeaving = true
            handleBackAction()
        }
    }

    /**
     * The drag's touch is over: after [dragEnded], which has already reset all of this, or without it when the
     * system cancelled the drag (an incoming call, the notification shade). Without this a cancelled drag would
     * leave the page parked mid-swipe, the next drag would inherit its axis and scrub latch, and a presenter driving
     * a live close flight off this screen's reports would stay stuck mid-close.
     */
    fun dragTouchEnded() {
        dragWasScrub = false
        dragAxis = null
        abandonSwipe()
    }

    /**
     * The scrub bar's report. The track's report can arrive after this screen's swipe has already moved the page:
     * the scrub takes the drag over, so the swipe lets go of it now rather than leaving the page parked mid-swipe
     * until the lift.
     */
    fun scrubbingChanged(scrubbing: Boolean) {
        isScrubbingVideo = scrubbing
        if (!scrubbing || dragAxis == null || dragWasScrub) return
        dragWasScrub = true
        abandonSwipe()
    }

    /**
     * Undoes whatever a drag has done so far without acting on it: the page springs back to rest, and a dismiss the
     * presenter is flying live is handed its cancellation. A no-op for a drag the swipe never moved, and for a swipe
     * already committed to a browse.
     */
    private fun abandonSwipe() {
        if (isTrackingDismissDrag) {
            isTrackingDismissDrag = false
            host.dismissGestureHooks?.onCancelled()
        }
        if (committedDirection == null && dragTranslation != 0.0) {
            springBack()
        }
    }

    /**
     * Carries the strip the rest of the way, so the neighbor's page sits where this one was, then browses. The browse
     * waits for the slide to finish: a local video resolves faster than the page moves, and landing mid-slide would
     * cut the motion short.
     */
    fun commit(direction: BrowseSwipe.Direction) {
        val neighbor = if (direction == BrowseSwipe.Direction.previous) host.previous else host.next
        commit(direction) { neighbor?.browse() == true }
    }

    /**
     * The slide a committed swipe plays, landing with [browse]: the swipe's own neighbor, or the one the trash names
     * once the library no longer has the deleted video to measure from. Stops the player first — nothing would pause
     * it once this screen is replaced underneath it. A browse that doesn't start brings the page back.
     */
    fun commit(direction: BrowseSwipe.Direction, browse: () -> Boolean) {
        committedDirection = direction
        host.pausePlayer()
        settle = settle.play(AnimationCurve.easeOut(ProcessingView.slideDuration).spec()) {
            dragTranslation = if (direction == BrowseSwipe.Direction.previous) pageWidth else -pageWidth
        }
        scope.launch {
            delay(ProcessingView.slideDuration.seconds)
            if (committedDirection != direction) return@launch
            if (!browse()) springBack()
        }
    }

    fun springBack() {
        committedDirection = null
        trashDirection = null
        settle = settle.play(AnimationCurve.easeOut(SPRING_BACK_DURATION).spec()) { dragTranslation = 0.0 }
    }

    /**
     * The browse a swipe started is no longer resolving, with this screen still up: it was cancelled or failed, so
     * the page parked off screen comes back — unless the trash deleted its video, which is gone to come back to.
     */
    fun browsingSettled() {
        if (committedDirection == null) return
        if (trashDirection != null) leaveDeletedVideo() else springBack()
    }

    /**
     * Deletes the video, then slides the video beside it into its place as a swipe would, or leaves when there is
     * none. A delete the user declined, or one that failed, leaves the screen as it was, the failure handed to
     * [onFailure] to say in an alert.
     */
    fun deleteVideo(trash: VideoTrash, onFailure: (String) -> Unit) {
        if (isTrashing) return
        isTrashing = true
        scope.launch {
            val outcome = try {
                trash.delete()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                VideoTrashOutcome.Failed(e.message ?: e.toString())
            }
            isTrashing = false
            when (outcome) {
                VideoTrashOutcome.Kept -> Unit
                is VideoTrashOutcome.Failed -> onFailure(outcome.value)
                is VideoTrashOutcome.Slide -> {
                    trashDirection = outcome.value
                    commit(outcome.value) {
                        if (!outcome.browse()) leaveDeletedVideo()
                        true
                    }
                }
                VideoTrashOutcome.Close -> leaveDeletedVideo()
            }
        }
    }

    /** Leaves a video the trash deleted: there is nothing to spring back to. */
    private fun leaveDeletedVideo() {
        isLeaving = true
        host.pausePlayer()
        host.close()
    }

    private companion object {
        /** How long the page takes to spring back to rest. */
        const val SPRING_BACK_DURATION: TimeInterval = 0.2
    }
}
