package com.hoiekim.turnip.clipeditor

import android.annotation.SuppressLint
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.VectorConverter
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBackIos
import androidx.compose.material.icons.automirrored.filled.DirectionsRun
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.Straighten
import androidx.compose.material.icons.outlined.Warning
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.hoiekim.turnip.app.LocalVerticalBar
import com.hoiekim.turnip.app.VerticalBarColumnOverlay
import com.hoiekim.turnip.designsystem.AnimationCurve
import com.hoiekim.turnip.designsystem.AnyTransition
import com.hoiekim.turnip.designsystem.GlassNoticeView
import com.hoiekim.turnip.designsystem.LocalExpansionHasLanded
import com.hoiekim.turnip.designsystem.MuteButton
import com.hoiekim.turnip.designsystem.PlayPauseButton
import com.hoiekim.turnip.designsystem.PlaybackControlsPill
import com.hoiekim.turnip.designsystem.ScreenHeaderBand
import com.hoiekim.turnip.designsystem.ScrimIconButton
import com.hoiekim.turnip.designsystem.StatusStateView
import com.hoiekim.turnip.designsystem.SurfaceMaterial
import com.hoiekim.turnip.designsystem.TurnipTheme
import com.hoiekim.turnip.designsystem.expansionVideoSurface
import com.hoiekim.turnip.designsystem.onNonZeroFrameChange
import com.hoiekim.turnip.designsystem.surfaceMaterial
import com.hoiekim.turnip.designsystem.weight
import com.hoiekim.turnip.foundation.CGFloat
import com.hoiekim.turnip.foundation.CGPoint
import com.hoiekim.turnip.foundation.CGRect
import com.hoiekim.turnip.foundation.CGSize
import com.hoiekim.turnip.media.VideoTrackGeometry
import kotlin.math.max
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch

/**
 * The per-clip editor (`docs/UIUX.md` § "Clip Detail / Editor"): full-screen, one clip at a time — the trimmed clip
 * looping under a crop marker that is one rectangle of the clip's shape on screen, with the video laid out so the
 * clip's crop rect fills it and the rest of the frame showing frosted around it, edge to edge, and the crop following
 * the athlete (pinch to zoom, rotate with two fingers, drag to reposition the video at the playhead's moment), corner
 * handles that reshape the marker, the Auto follow and Auto rotate toggles in the top row that fit the video under the
 * marker for the user, the follow lane, plus a scrub bar with start/end drag handles.
 *
 * Back-navigation closes the editor via the top row's own action — [onCommit] fires synchronously from that tap,
 * before the enclosing presentation dismisses, rather than when the view leaves: mutating the presenting screen's
 * state while the dismiss transition is still animating would race the dismiss and swallow the back chevron's tap.
 *
 * This overload owns its view model, made from [source] once and closed when the editor leaves.
 *
 * @param onCommit The final editor state, committed on back-navigation — no separate save step, per the design doc.
 * @param onRequestClose Intercepts the back button's close instead of calling [onDismiss] directly, so a presenter can
 *   animate its own reverse transition before the cover actually goes away.
 * @param dismissGesture A presenter's own swipe-to-dismiss gesture (Swift's `AnyGesture<DragGesture.Value>?`), a
 *   pointer-input [Modifier] planted behind this view's content, on the strip above the crop marker (see
 *   `ClipExpansionContainer`); `null` for callers that don't need it.
 * @param onDismiss `@Environment(\.dismiss)`: closes the presentation.
 */
// The contract's signature (`dismissGesture` beside `modifier`, both after the required parameters).
@SuppressLint("ModifierParameter")
@Composable
fun ClipEditorView(
    source: ClipEditorSource,
    onCommit: (ClipEditorResult) -> Unit,
    onRequestClose: (() -> Unit)? = null,
    dismissGesture: Modifier? = null,
    onDismiss: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val viewModel = remember { ClipEditorViewModel(source = source) }
    DisposableEffect(viewModel) {
        onDispose { viewModel.close() }
    }
    ClipEditorView(
        viewModel = viewModel,
        onCommit = onCommit,
        onRequestClose = onRequestClose,
        dismissGesture = dismissGesture,
        onDismiss = onDismiss,
        modifier = modifier,
    )
}

/**
 * Renders a view model the presenter owns — `ClipExpansionContainer` keeps the same player on screen in its flying
 * card, so the editor and the card show the same frame at the instant one replaces the other. The presenter closes
 * the view model; this view prepares it when it appears and tears it down when it leaves.
 */
// The contract's signature (`dismissGesture` beside `modifier`, both after the required parameters).
@SuppressLint("ModifierParameter")
@Composable
fun ClipEditorView(
    viewModel: ClipEditorViewModel,
    onCommit: (ClipEditorResult) -> Unit,
    onRequestClose: (() -> Unit)? = null,
    dismissGesture: Modifier? = null,
    onDismiss: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val verticalBar = LocalVerticalBar.current
    val expansionHasLanded = LocalExpansionHasLanded.current
    val reportMarkerFrame = LocalClipEditorCropMarkerFrameReporter.current
    val scope = rememberCoroutineScope()
    val gestures = remember(viewModel) { CropGestures(viewModel) }
    // Where the layout placeholder in the chrome sits (window space): the band between the header row and the bottom
    // controls, where the crop gestures are taken. Fixed per device — it never depends on the clip.
    var stageFrame by remember { mutableStateOf(CGRect.zero) }
    // This view's own frame (window space): the stage draws in this view's coordinates.
    var rootFrame by remember { mutableStateOf(CGRect.zero) }
    // The marker as a corner handle is dragging it (window space), drawn in place of the settled marker until the
    // drag ends and the clip takes its shape. `null` while no handle is held.
    var reshapedMarker by remember { mutableStateOf<CGRect?>(null) }
    val markers = remember { MarkerAnimations() }

    LaunchedEffect(viewModel) {
        viewModel.prepare()
    }
    DisposableEffect(viewModel) {
        onDispose { viewModel.teardown() }
    }

    // The crop marker's frame, in window space: the largest rectangle of the clip's shape centered in the stage, the
    // same for every clip of that shape. Reported to a presenting `ClipExpansionContainer` as the part of the screen
    // its flying card's window starts on — the settled marker, never one a handle is mid-drag on.
    val markerFrame = ClipEditorStage.markerRect(stageFrame, viewModel.targetAspectRatio)
    LaunchedEffect(markerFrame) {
        if (markerFrame != CGRect.zero) reportMarkerFrame(markerFrame)
        markers.settle(markerFrame, stageFrame)
    }
    val settledMarker = markers.settled
    // The marker as drawn: a handle's drag while one is held, its ease back after, the settled marker otherwise.
    val shownMarker = reshapedMarker ?: markers.released ?: settledMarker

    val close: () -> Unit = { onRequestClose?.invoke() ?: onDismiss() }

    // System Back is the back chevron's: it commits the edits and closes the same way (iOS has no Back of its own).
    BackHandler {
        onCommit(viewModel.result)
        close()
    }

    Box(
        modifier
            .fillMaxSize()
            .onNonZeroFrameChange { rootFrame = it },
    ) {
        // The presenter's swipe-to-dismiss surface, behind this view's own content, so it only ever sees the touches
        // this content doesn't already claim with its own gestures: the band above the crop marker only — the top
        // row and the status-bar band over it — never the controls below the marker or their margins, where a
        // downward drag reads as a slip off a button or the slider. Edge to edge, so the status-bar band counts too.
        if (dismissGesture != null) {
            Spacer(
                Modifier
                    .fillMaxWidth()
                    .height(max(markerFrame.minY - rootFrame.minY, 0.0).dp)
                    .then(dismissGesture),
            )
        }
        Stage(
            viewModel = viewModel,
            gestures = gestures,
            origin = rootFrame.origin,
            marker = settledMarker,
            shown = shownMarker,
            stageFrame = stageFrame,
            markerFrame = markerFrame,
            expansionHasLanded = expansionHasLanded,
            isReshaping = reshapedMarker != null,
            onReshape = { corner, translation ->
                // Touch-down pauses as the crop's own gestures do; ignored while a finger is already on the video.
                if (reshapedMarker != null || !gestures.progress.fingersDown) {
                    if (reshapedMarker == null) viewModel.beginFollowTouch()
                    reshapedMarker = ClipEditorStage.resizedMarker(markerFrame, corner, translation, stageFrame)
                }
            },
            onReshapeEnd = { previewScale, committed ->
                reshapedMarker?.let { drawn ->
                    // A drag that ended gives the clip the drawn shape; one the system took leaves nothing behind.
                    // Either way the marker eases from where it was drawn onto the settled one.
                    if (committed) viewModel.resizeCrop(markerFrame, drawn, previewScale)
                    val settled = ClipEditorStage.markerRect(stageFrame, viewModel.targetAspectRatio)
                    scope.launch(start = CoroutineStart.UNDISPATCHED) { markers.release(from = drawn, to = settled) }
                    reshapedMarker = null
                }
            },
        )
        VerticalBarColumnOverlay(
            bar = verticalBar,
            controls = {
                BackButton(viewModel, onCommit, close)
                FramingButtons(viewModel)
            },
        ) {
            Chrome(
                viewModel = viewModel,
                hasVerticalBar = verticalBar != null,
                onStageFrame = { stageFrame = it },
                backButton = { BackButton(viewModel, onCommit, close) },
                framingButtons = { FramingButtons(viewModel) },
            )
        }
    }
}

/**
 * The controls, stacked over the stage: the header row, the stage's own slot (a placeholder that only measures where
 * the stage is — the stage itself is drawn underneath, edge to edge, so the video can run under the header and the
 * controls), and the follow lane and trim timeline at the bottom, reaching down into the bottom safe area
 * ([ClipEditorView.controlsBottomPadding]) so the stage keeps the room. The placeholder takes no touches: they reach
 * the stage's crop gesture beneath it.
 */
@Composable
private fun Chrome(
    viewModel: ClipEditorViewModel,
    hasVerticalBar: Boolean,
    onStageFrame: (CGRect) -> Unit,
    backButton: @Composable () -> Unit,
    framingButtons: @Composable () -> Unit,
) {
    val density = LocalDensity.current
    val safeAreaBottom = WindowInsets.safeDrawing.getBottom(density) / density.density
    Column(
        Modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)),
    ) {
        ScreenHeaderBand {
            TopRow(hasVerticalBar, backButton, framingButtons)
        }
        // The notices sit over the placeholder: each keeps its own tap-to-dismiss.
        Box(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .onNonZeroFrameChange(onStageFrame),
            contentAlignment = Alignment.TopCenter,
        ) {
            Notices(viewModel)
        }
        Column(
            Modifier
                .padding(horizontal = 16.dp)
                .padding(top = controlsTopPadding.dp)
                .padding(bottom = ClipEditorView.controlsBottomPadding(safeAreaBottom.toDouble()).dp),
            verticalArrangement = Arrangement.spacedBy(laneToTimelineSpacing.dp),
        ) {
            FollowLaneView(viewModel)
            TrimSliderView(viewModel)
        }
    }
}

/**
 * The gap between the stage band and the follow lane: the lane's touch outset, so its touch region reaches the band's
 * edge and no further, leaving the crop area and the marker's corner handles their touches.
 */
private const val controlsTopPadding: CGFloat = FollowLaneView.touchOutset

/**
 * The gap between the follow lane and the trim timeline: the touch outsets they face each other with, so neither's
 * touch region reaches into the other's and both keep their full height.
 */
private const val laneToTimelineSpacing: CGFloat = FollowLaneView.touchOutset + TrimSliderView.touchOutset

/**
 * The screen's own top row in place of a navigation bar: the back chevron leading, at the same position as Name Clips'
 * bar this screen flies open from, and the framing toggles centered, or all of them down the vertical bar on a
 * vertical-bar device. The title stays as the screen's TalkBack heading, drawn clear, and the row keeps its height
 * either way, so the stage below it doesn't move.
 */
@Composable
private fun RowScope.TopRow(
    hasVerticalBar: Boolean,
    backButton: @Composable () -> Unit,
    framingButtons: @Composable () -> Unit,
) {
    Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
        Text(
            text = "Edit clip",
            style = TurnipTheme.typography.headline,
            color = Color.Transparent,
            modifier = Modifier
                .semantics { heading() }
                .testTag("clip-editor-title"),
        )
        if (!hasVerticalBar) {
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterStart) {
                backButton()
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                framingButtons()
            }
        }
    }
}

/**
 * Commits the current edits and closes — the back chevron's action. Runs synchronously with the tap, before the close
 * starts the cover's transition, so the presenting screen's state settles before the animation begins instead of
 * racing it. The same floating glass chevron `ProcessingView` draws over its video.
 */
@Composable
private fun BackButton(viewModel: ClipEditorViewModel, onCommit: (ClipEditorResult) -> Unit, close: () -> Unit) {
    ScrimIconButton(
        systemImage = Icons.AutoMirrored.Filled.ArrowBackIos,
        accessibilityLabel = "Back to clips",
        modifier = Modifier.testTag("clip-editor-back"),
    ) {
        onCommit(viewModel.result)
        close()
    }
}

/**
 * The two automatic fits, each a circle beside the other in the top row, or down the vertical bar: Auto follow frames
 * the athlete through the window, Auto rotate levels the clip by its roll track or its horizon. Each is a toggle that
 * shows its state by color alone, tinted while its fit is on screen, where a tap returns to the original video — the
 * whole frame, unturned — independently of the other; a change by hand to the follow crop turns both off
 * ([ClipEditorViewModel.isAutoFollowApplied] / [ClipEditorViewModel.isAutoRotateApplied]). A tap says for a moment
 * what it turned on or off ([ClipEditorViewModel.framingTip]). Both wait for media info — before it there is no stage
 * geometry to fit and no window to sample — and Auto rotate shows a spinner in place of its glyph while its detection
 * runs.
 */
@Composable
private fun FramingButtons(viewModel: ClipEditorViewModel) {
    FollowButton(viewModel)
    RotateButton(viewModel)
}

/**
 * The crop toggle: Auto follow, whose tap while it is on is Reset follow. A clip without pose analysis has nothing for
 * Auto follow to fit, so it has Reset follow alone: disabled while the framing is the whole frame, enabled once a
 * pinch, a drag or a keyframe has moved it.
 */
@Composable
private fun FollowButton(viewModel: ClipEditorViewModel) {
    if (viewModel.supportsAutoFollow) {
        val isOn = viewModel.isAutoFollowApplied
        val isEnabled = viewModel.previewOverlay != null
        ScrimIconButton(
            systemImage = Icons.AutoMirrored.Filled.DirectionsRun,
            accessibilityLabel = "Auto follow",
            modifier = Modifier
                .framingToggle(isEnabled = isEnabled, isFaded = !isEnabled, state = if (isOn) "On" else "Off")
                .testTag("auto-follow-button"),
            tint = if (isOn) TurnipTheme.colors.accent else null,
            action = { if (isEnabled) viewModel.toggleAutoFollow() },
        )
    } else {
        val isEnabled = viewModel.previewOverlay != null && viewModel.isFollowAdjusted
        ScrimIconButton(
            systemImage = Icons.AutoMirrored.Filled.Undo,
            accessibilityLabel = "Reset follow",
            modifier = Modifier
                .framingToggle(isEnabled = isEnabled, isFaded = !isEnabled, state = null)
                .testTag("reset-follow-button"),
            action = { if (isEnabled) viewModel.toggleAutoFollow() },
        )
    }
}

/** The level toggle: Auto rotate, whose tap while it is on is Reset rotate. */
@Composable
private fun RotateButton(viewModel: ClipEditorViewModel) {
    val isOn = viewModel.isAutoRotateApplied
    val isEnabled = viewModel.previewOverlay != null
    val isActive = isEnabled && !viewModel.isDetectingHorizon
    ScrimIconButton(
        systemImage = Icons.Filled.Straighten,
        accessibilityLabel = "Auto rotate",
        modifier = Modifier
            .framingToggle(isEnabled = isActive, isFaded = !isEnabled, state = if (isOn) "On" else "Off")
            .testTag("auto-rotate-button"),
        tint = if (isOn) TurnipTheme.colors.accent else null,
        isBusy = viewModel.isDetectingHorizon,
        action = { if (isActive) viewModel.toggleAutoRotate() },
    )
}

/**
 * SwiftUI's `.accessibilityValue(state)`, `.disabled(!isEnabled)` and `.opacity(isFaded ? 0.4 : 1)` on a
 * [ScrimIconButton], which has no enabled state of its own: a disabled toggle takes no touches and reads as disabled.
 */
private fun Modifier.framingToggle(isEnabled: Boolean, isFaded: Boolean, state: String?): Modifier =
    alpha(if (isFaded) 0.4f else 1f)
        .semantics {
            if (state != null) stateDescription = state
            if (!isEnabled) disabled()
        }
        .then(if (isEnabled) Modifier else Modifier.swallowingTouches())

/** Takes every touch before the content under it sees it. */
private fun Modifier.swallowingTouches(): Modifier = pointerInput(Unit) {
    awaitPointerEventScope {
        while (true) {
            awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
        }
    }
}

/**
 * The automatic fits' answers, at the top of the stage, under the framing toggles: Auto rotate found no horizon in the
 * window (the rotation stays as it was), or Auto follow found an athlete who stays put (the crop holds one framing) —
 * else, for a moment after a tap, what the tap turned on or off.
 */
@Composable
private fun Notices(viewModel: ClipEditorViewModel) {
    val noHorizon = viewModel.isShowingNoHorizonNotice
    val nothingToFollow = viewModel.isShowingNothingToFollowNotice && !noHorizon
    GlassNoticeView(
        message = "No horizon found",
        isPresented = noHorizon,
        onIsPresentedChange = { viewModel.isShowingNoHorizonNotice = it },
        modifier = Modifier
            .padding(top = 8.dp)
            .testTag("no-horizon-notice"),
    )
    GlassNoticeView(
        message = "Nothing to follow",
        isPresented = nothingToFollow,
        onIsPresentedChange = { viewModel.isShowingNothingToFollowNotice = it },
        modifier = Modifier
            .padding(top = 8.dp)
            .testTag("nothing-to-follow-notice"),
    )
    val tip = viewModel.framingTip?.takeUnless { noHorizon || nothingToFollow }?.message
    // The last tip, still drawn while it leaves.
    val lastTip = remember { arrayOf("") }
    if (tip != null) lastTip[0] = tip
    val curve = AnimationCurve.easeOut(0.2)
    val transition = AnyTransition.scale(0.9f, TransformOrigin(0.5f, 0f), curve)
        .combined(AnyTransition.opacity(curve))
    AnimatedVisibility(
        visible = tip != null,
        modifier = Modifier.padding(top = 8.dp),
        enter = transition.enter,
        exit = transition.exit,
    ) {
        FramingTipView(message = tip ?: lastTip[0])
    }
}

/**
 * A framing toggle's tip ([ClipEditorViewModel.framingTip]): a compact glass capsule under the toggles, smaller than
 * a notice, that goes on its own. It takes no touches, so the crop area under it keeps them, and TalkBack hears it as
 * an announcement instead: it is gone before a swipe could reach it.
 */
@Composable
private fun FramingTipView(message: String) {
    Text(
        text = message,
        style = TurnipTheme.typography.footnote.weight(FontWeight.SemiBold),
        color = Color.White,
        modifier = Modifier
            .clearAndSetSemantics {}
            .surfaceMaterial(SurfaceMaterial.glass, CircleShape)
            .padding(horizontal = 14.dp, vertical = 8.dp),
    )
}

/**
 * The crop stage, edge to edge under the chrome: the video laid out so its crop rect fills the marker
 * ([ClipEditorStage]), the frosted surround marking what export cuts away, the marker's outline and corner handles,
 * and — over the stage's own band only — the pinch/rotate/drag gesture. The video and the overlays take no touches
 * themselves: the header band and the bottom controls' margins stay with the dismiss gesture behind this view, and the
 * handles and the playback pill sit on top of the gesture surface.
 *
 * Every rect handed in is in window space; `origin` is this view's own, which the stage draws from. `marker` is the
 * settled marker, which the video is laid out under; `shown` the marker as drawn.
 */
@Composable
private fun Stage(
    viewModel: ClipEditorViewModel,
    gestures: CropGestures,
    origin: CGPoint,
    marker: CGRect,
    shown: CGRect,
    stageFrame: CGRect,
    markerFrame: CGRect,
    expansionHasLanded: Boolean,
    isReshaping: Boolean,
    onReshape: (ClipEditorStage.Corner, CGSize) -> Unit,
    onReshapeEnd: (previewScale: CGFloat, committed: Boolean) -> Unit,
) {
    val local = marker.offsetBy(-origin.x, -origin.y)
    val shownLocal = shown.offsetBy(-origin.x, -origin.y)
    val band = stageFrame.offsetBy(-origin.x, -origin.y)
    val overlay = viewModel.previewOverlay
    val placement = overlay?.let { ClipEditorStage.videoPlacement(it.videoSize, it.cropRect, local) }
    val previewScale = placement?.pointsPerDisplayedPixel ?: 0.0
    Box(Modifier.fillMaxSize()) {
        ClipEditorVideoSurface(
            frames = viewModel.previewFrames,
            track = viewModel.trackGeometry,
            geometry = overlay?.let { it.videoSize to it.cropRect },
            marker = local,
            pan = viewModel.previewPan,
            gestureScale = gestures.scale,
            gestureRotation = gestures.rotation,
            gestureOffset = gestures.offset,
            // Hidden until an expansion flight's card — the same player, same placement — has landed here; the
            // marker and controls fade in over it.
            modifier = Modifier.expansionVideoSurface(),
        )
        if (expansionHasLanded) {
            // The same thin material as `PrimaryActionBar`'s bottom bar, with a hole at the marker: everything export
            // cuts away shows frosted, only the crop stays sharp. Not drawn while an expansion flight has this view
            // under partial opacity: the flying card shows the crop alone, and the frosted frame around it appears
            // with the landing.
            Canvas(Modifier.fillMaxSize()) {
                val path = Path().apply {
                    fillType = PathFillType.EvenOdd
                    addRect(Rect(Offset.Zero, size))
                    addRect(shownLocal.toPxRect(density))
                }
                drawPath(path, SurfaceMaterial.thin.fill)
            }
            // The marker's outline comes and goes with the frost, in the same frame, rather than cross-fading with the
            // rest of the chrome. Lets a UI test read the marker's frame. Not a control: the gesture surface below
            // carries the stage's label and hint.
            Box(
                Modifier
                    .place(shownLocal)
                    .drawBehind { drawRect(Color.White, style = Stroke(2.dp.toPx())) }
                    .testTag("crop-marker"),
            )
        }
        LoadingState(viewModel, local)
        CropGestureSurface(
            onDrag = { gestures.handleDrag(it, previewScale) },
            onPinch = { gestures.handlePinch(it, previewScale) },
            onRotate = { gestures.handleRotate(it, previewScale) },
            modifier = Modifier
                .place(band)
                .semantics {
                    contentDescription = "Clip preview with crop area"
                    // Android has no accessibility hint: the hint follows the value.
                    stateDescription = viewModel.cropAdjustmentDescription +
                        ". Pinch to zoom, rotate with two fingers, or drag to reposition"
                    customActions = cropAdjustmentActions(
                        viewModel = viewModel,
                        videoSize = overlay?.videoSize ?: CGSize.zero,
                        marker = markerFrame,
                        previewScale = previewScale,
                    )
                }
                .testTag("clip-editor-crop-surface"),
            onTouchDown = { gestures.touchDown(previewScale) },
            onTouchesUp = { gestures.touchesUp(previewScale) },
        )
        // A reshape and a drag, pinch or turn of the video never run at once: the surface lets go of its touches
        // while a handle is held.
        if (isReshaping) {
            Box(Modifier.place(band).swallowingTouches())
        }
        if (expansionHasLanded && placement != null) {
            MarkerHandles(shownLocal, band, previewScale, onReshape, onReshapeEnd)
        }
        Box(Modifier.place(shownLocal), contentAlignment = Alignment.BottomCenter) {
            PlaybackControls(viewModel)
        }
    }
}

/**
 * What the marker holds before the video can: a spinner while media info loads, or the load-failure message in its
 * place.
 */
@Composable
private fun LoadingState(viewModel: ClipEditorViewModel, marker: CGRect) {
    if (viewModel.failedToLoad) {
        Box(
            Modifier
                .place(marker)
                .clearAndSetSemantics {
                    contentDescription = "Couldn't load this clip. The video file couldn't be read."
                },
            contentAlignment = Alignment.Center,
        ) {
            StatusStateView(
                systemImage = Icons.Outlined.Warning,
                title = "Couldn't load this clip",
                message = "The video file couldn't be read.",
            )
        }
    } else if (viewModel.previewOverlay == null) {
        Box(Modifier.place(marker), contentAlignment = Alignment.Center) {
            CircularProgressIndicator(color = Color.White)
        }
    }
}

/**
 * Stands in for the default player chrome this editor doesn't show: play/pause and mute, alongside [TrimSliderView]'s
 * own timeline below — the three controls this screen needs, no more.
 */
@Composable
private fun PlaybackControls(viewModel: ClipEditorViewModel) {
    PlaybackControlsPill(Modifier.padding(bottom = 12.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(20.dp), verticalAlignment = Alignment.CenterVertically) {
            PlayPauseButton(isPlaying = viewModel.isPlaying, action = viewModel::togglePlayback)
            MuteButton(isMuted = viewModel.isMuted, action = viewModel::toggleMute)
        }
    }
}

/**
 * The marker's four corner handles. Dragging one reshapes the marker with the corner across from it held still
 * ([ClipEditorStage.resizedMarker]), drawn live as the marker's outline and frost while the video stays put; letting
 * go gives the clip that shape, and the video eases so what the drawn rectangle held fills the marker as it settles
 * centered at its new shape ([ClipEditorViewModel.resizeCrop]). TalkBack reaches the same through the crop area's
 * Make crop wider and Make crop taller actions. Each handle's touch target stays inside the stage `band`
 * ([ClipEditorStage.handleTarget]), so a downward drag above the band still closes the editor right up to the band's
 * edge, beside the top corners too.
 */
@Composable
private fun MarkerHandles(
    shown: CGRect,
    band: CGRect,
    previewScale: CGFloat,
    onReshape: (ClipEditorStage.Corner, CGSize) -> Unit,
    onReshapeEnd: (previewScale: CGFloat, committed: Boolean) -> Unit,
) {
    val scale by rememberUpdatedState(previewScale)
    val reshape by rememberUpdatedState(onReshape)
    val end by rememberUpdatedState(onReshapeEnd)
    for (corner in ClipEditorStage.Corner.entries) {
        key(corner) {
            val point = corner.point(shown)
            val target = ClipEditorStage.handleTarget(point, handleTarget, band)
            val vertex = CGPoint(point.x - target.minX, point.y - target.minY)
            val coordinates = remember { arrayOfNulls<LayoutCoordinates>(1) }
            Canvas(
                Modifier
                    .place(target)
                    .onPlaced { coordinates[0] = it }
                    .pointerInput(corner) {
                        reshapeGesture(
                            coordinates = { coordinates[0] },
                            onChanged = { reshape(corner, it) },
                            onEnded = { committed -> end(scale, committed) },
                        )
                    },
            ) {
                val center = Offset(vertex.x.toFloat() * density, vertex.y.toFloat() * density)
                val arm = handleArmLength.dp.toPx()
                val leading = corner == ClipEditorStage.Corner.topLeading ||
                    corner == ClipEditorStage.Corner.bottomLeading
                val top = corner == ClipEditorStage.Corner.topLeading || corner == ClipEditorStage.Corner.topTrailing
                val across = if (leading) 1f else -1f
                val down = if (top) 1f else -1f
                val bracket = Path().apply {
                    moveTo(center.x + across * arm, center.y)
                    lineTo(center.x, center.y)
                    lineTo(center.x, center.y + down * arm)
                }
                drawPath(
                    bracket,
                    Color.White,
                    style = Stroke(width = 4.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
                )
            }
        }
    }
}

/** Each handle's touch target, a square over its corner. */
private const val handleTarget: CGFloat = 44.0

/** One corner handle's bracket arm, along the marker's edge from the corner. */
private const val handleArmLength: CGFloat = 18.0

/** How far a finger moves on a handle before the drag reshapes the marker. */
private const val reshapeMinimumDistance: CGFloat = 2.0

/**
 * One corner handle's drag: the marker follows the finger, measured in window space (the handle moves with the marker
 * it draws), and the shape is the clip's once the finger lifts. `onEnded(false)` when the system takes the touch.
 */
private suspend fun PointerInputScope.reshapeGesture(
    coordinates: () -> LayoutCoordinates?,
    onChanged: (CGSize) -> Unit,
    onEnded: (committed: Boolean) -> Unit,
) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        val start = coordinates()?.localToWindow(down.position) ?: return@awaitEachGesture
        var started = false
        var finished = false
        try {
            while (true) {
                val event = awaitPointerEvent()
                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                if (!change.pressed) {
                    finished = true
                    if (started) onEnded(true)
                    break
                }
                val now = coordinates()?.localToWindow(change.position) ?: continue
                val translation = now - start
                if (!started && translation.getDistance() >= reshapeMinimumDistance.dp.toPx()) started = true
                if (started) {
                    change.consume()
                    onChanged(CGSize(translation.x / density.toDouble(), translation.y / density.toDouble()))
                }
            }
        } finally {
            if (started && !finished) onEnded(false)
        }
    }
}

/**
 * The video under the editor's crop marker: the player laid out at [ClipEditorStage.videoPlacement]'s frame — the
 * whole displayed frame, placed so the crop rect fills the marker — and drawn by [EditorPlayerView] with the follow
 * crop about the crop rect's center, frame by frame: its center, zoom and turn at each frame ([PreviewPanBlend]).
 * Never clipped: whatever the framing pushes outside the frame's own rect stays visible, the way the export and the
 * tile show it. Shared by the editor's stage and by `ClipExpansionContainer`'s flying card, so the card shows exactly
 * the picture the editor will show — the same player, the same placement — and the cut between the two is invisible.
 * Lays out to whatever size it is given; `marker` is in that space, in dp. Until `geometry` is known the player sits
 * hidden at the marker: it has to exist for its first frame to decode ([onReadyForDisplay]), but has no right place
 * yet.
 *
 * [geometry]: Swift's `(videoSize: CGSize, cropRect: CGRect)?` ([ClipEditorViewModel.previewOverlay]): the displayed
 * frame's size and the crop rect in it, both in displayed pixels; `null` until media info has loaded. [track]:
 * [ClipEditorViewModel.trackGeometry]. [pan]: [ClipEditorViewModel.previewPan]. [gestureRotation]: radians (Swift's
 * `Angle`).
 */
// The contract's signature: `modifier` last, after the optional parameters.
@SuppressLint("ModifierParameter")
@Composable
fun ClipEditorVideoSurface(
    frames: PreviewFrames,
    track: VideoTrackGeometry?,
    geometry: Pair<CGSize, CGRect>?,
    marker: CGRect,
    pan: PreviewPanBlend,
    gestureScale: CGFloat = 1.0,
    gestureRotation: Double = 0.0,
    gestureOffset: CGSize = CGSize.zero,
    onReadyForDisplay: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val placement = geometry?.let { ClipEditorStage.videoPlacement(it.first, it.second, marker) }
    val frame = placement?.frame ?: marker
    // In displayed pixels, the zoom and turn's anchor `ClipExportTransform.make` uses.
    val cropCenter = geometry?.let { CGPoint(it.second.midX, it.second.midY) } ?: CGPoint.zero
    Box(modifier.fillMaxSize()) {
        EditorPlayerView(
            frames = frames,
            track = track,
            cropCenter = cropCenter,
            pan = pan,
            modifier = Modifier
                .place(frame)
                .offset(gestureOffset)
                .graphicsLayer { alpha = if (placement == null) 0f else 1f },
            gestureScale = gestureScale,
            gestureRotation = gestureRotation,
            onReadyForDisplay = onReadyForDisplay,
        )
    }
}

/**
 * SwiftUI's `.frame(width:height:).position(x:y:)` for a child of a full-size box: lays the content out at `rect` (dp,
 * in the box's space), whatever its size — larger than the box included — while the element itself fills the box, so
 * the content's touches and drawing reach wherever the rect does.
 */
private fun Modifier.place(rect: CGRect): Modifier = layout { measurable, constraints ->
    val width = max(rect.width, 0.0).dp.roundToPx()
    val height = max(rect.height, 0.0).dp.roundToPx()
    val placeable = measurable.measure(Constraints.fixed(width, height))
    layout(constraints.maxWidth, constraints.maxHeight) {
        placeable.place(rect.minX.dp.roundToPx(), rect.minY.dp.roundToPx())
    }
}

/** SwiftUI's `.offset(_:)`: moves the content by `offset` (dp) without changing its layout. */
private fun Modifier.offset(offset: CGSize): Modifier = layout { measurable, constraints ->
    val placeable = measurable.measure(constraints)
    layout(placeable.width, placeable.height) {
        placeable.place(IntOffset(offset.width.dp.roundToPx(), offset.height.dp.roundToPx()))
    }
}

private fun CGRect.toPxRect(density: Float): Rect = Rect(
    left = (minX * density).toFloat(),
    top = (minY * density).toFloat(),
    right = (maxX * density).toFloat(),
    bottom = (maxY * density).toFloat(),
)

/**
 * The marker's eases: onto a new shape when the clip's aspect ratio changes ([settled], which the video is laid out
 * under), and from where a handle let go of it onto the settled marker ([released], drawn while it runs). SwiftUI
 * animates both with the change's own `withAnimation(fitAnimation)`; a change of the stage itself (the first layout,
 * a rotation) moves the marker at once.
 */
private class MarkerAnimations {
    private val settledAnimation = Animatable(Rect.Zero, Rect.VectorConverter)
    private val releaseAnimation = Animatable(Rect.Zero, Rect.VectorConverter)
    private var settledStage: CGRect? = null
    private var isReleasing by mutableStateOf(false)

    val settled: CGRect get() = settledAnimation.value.toCGRect()
    val released: CGRect? get() = if (isReleasing) releaseAnimation.value.toCGRect() else null

    suspend fun settle(marker: CGRect, stage: CGRect) {
        val animates = settledStage == stage && settledAnimation.value != Rect.Zero
        settledStage = stage
        if (animates) {
            settledAnimation.animateTo(marker.toRect(), spec())
        } else {
            settledAnimation.snapTo(marker.toRect())
        }
    }

    suspend fun release(from: CGRect, to: CGRect) {
        releaseAnimation.snapTo(from.toRect())
        isReleasing = true
        try {
            releaseAnimation.animateTo(to.toRect(), spec())
        } finally {
            isReleasing = false
        }
    }

    private fun spec() = AnimationCurve.easeInOut(ClipEditorViewModel.fitDuration).spec<Rect>()

    private fun CGRect.toRect(): Rect = Rect(minX.toFloat(), minY.toFloat(), maxX.toFloat(), maxY.toFloat())

    private fun Rect.toCGRect(): CGRect = CGRect(left.toDouble(), top.toDouble(), width.toDouble(), height.toDouble())
}

/**
 * The crop gestures' in-flight deltas, drawn on top of the follow crop until the gesture commits into the view model
 * ([CropGestureSurface]), and where the gesture has got to: a gesture on the crop area, from its first finger down to
 * its last one up, writes the playhead's keyframe once, when both are over ([commit]).
 */
private class CropGestures(private val viewModel: ClipEditorViewModel) {
    var scale by mutableDoubleStateOf(1.0)
        private set
    var rotation by mutableDoubleStateOf(0.0)
        private set
    var offset by mutableStateOf(CGSize.zero)
        private set
    val progress = FollowGestureProgress()

    /**
     * The first finger down pauses. A gesture whose last touch never reported its end still commits before the next
     * begins, rather than leaving its live delta on the picture.
     */
    fun touchDown(previewScale: CGFloat) {
        if (progress.active.isEmpty()) commit(previewScale)
        progress.reset(fingersDown = true)
        viewModel.beginFollowTouch()
    }

    fun touchesUp(previewScale: CGFloat) {
        progress.fingersDown = false
        commit(previewScale)
    }

    fun handleDrag(phase: CropGestureSurface.Phase<CGSize>, previewScale: CGFloat) {
        when (phase) {
            is CropGestureSurface.Phase.Changed -> {
                offset = phase.value
                progress.active += FollowGestureProgress.Recognizer.drag
            }
            is CropGestureSurface.Phase.Ended -> {
                offset = phase.value
                progress.active -= FollowGestureProgress.Recognizer.drag
                commit(previewScale)
            }
            CropGestureSurface.Phase.Cancelled -> cancel()
        }
    }

    fun handlePinch(phase: CropGestureSurface.Phase<CGFloat>, previewScale: CGFloat) {
        when (phase) {
            is CropGestureSurface.Phase.Changed -> {
                scale = phase.value
                progress.active += FollowGestureProgress.Recognizer.pinch
            }
            is CropGestureSurface.Phase.Ended -> {
                scale = phase.value
                progress.active -= FollowGestureProgress.Recognizer.pinch
                commit(previewScale)
            }
            CropGestureSurface.Phase.Cancelled -> cancel()
        }
    }

    fun handleRotate(phase: CropGestureSurface.Phase<Double>, previewScale: CGFloat) {
        when (phase) {
            is CropGestureSurface.Phase.Changed -> {
                rotation = phase.value
                progress.active += FollowGestureProgress.Recognizer.rotate
            }
            is CropGestureSurface.Phase.Ended -> {
                rotation = phase.value
                progress.active -= FollowGestureProgress.Recognizer.rotate
                commit(previewScale)
            }
            CropGestureSurface.Phase.Cancelled -> cancel()
        }
    }

    /**
     * Writes a gesture into the playhead's keyframe once its fingers are up and its drag, pinch and turn have all
     * ended, taking their live deltas off in the same update, so the keyframe lands on the picture already on screen.
     */
    private fun commit(previewScale: CGFloat) {
        if (progress.active.isNotEmpty() || progress.fingersDown) return
        if (!progress.isCancelled) {
            viewModel.applyFollowGesture(
                translation = offset,
                previewScale = previewScale,
                scale = scale,
                rotation = rotation,
            )
        }
        offset = CGSize.zero
        scale = 1.0
        rotation = 0.0
        progress.isCancelled = false
    }

    /** The system took a gesture's touches: nothing it did is kept. */
    private fun cancel() {
        progress.isCancelled = true
        progress.active.clear()
        offset = CGSize.zero
        scale = 1.0
        rotation = 0.0
    }
}

/**
 * Where a gesture on the crop area has got to: which of its recognizers are still reporting, whether a finger is still
 * down, and whether the system took it.
 */
private class FollowGestureProgress {
    @Suppress("EnumEntryName")
    enum class Recognizer { drag, pinch, rotate }

    val active = mutableSetOf<Recognizer>()
    var fingersDown = false
    var isCancelled = false

    /** Swift's `FollowGestureProgress(fingersDown:)`: a fresh gesture. */
    fun reset(fingersDown: Boolean) {
        active.clear()
        this.fingersDown = fingersDown
        isCancelled = false
    }
}

/**
 * The non-visual path to the follow crop. Framing a clip is pinch, two-finger rotate and drag — three gestures a
 * TalkBack user cannot perform, which would leave the editor's whole purpose unreachable without sight. The zooms,
 * turns and moves set the keyframe at the playhead, as the gestures do; the keyframe actions step the playhead between
 * keyframes and add or remove the one at it, "Apply zoom and turn to all keyframes" gives every keyframe the zoom and
 * turn at the playhead, and Reset follow returns to the whole frame. Make crop wider and Make crop taller reshape the
 * marker about its center, as the corner handles do by touch.
 *
 * [marker]: the settled marker on screen (window space), and [previewScale] on-screen points per displayed pixel
 * under it: what a reshape is measured from ([ClipEditorViewModel.resizeCrop]).
 */
private fun cropAdjustmentActions(
    viewModel: ClipEditorViewModel,
    videoSize: CGSize,
    marker: CGRect,
    previewScale: CGFloat,
): List<CustomAccessibilityAction> {
    val step = CGSize(
        videoSize.width * CropAdjustmentStep.offsetFraction,
        videoSize.height * CropAdjustmentStep.offsetFraction,
    )

    // The marker stretched about its center by a factor across or down.
    fun reshape(widthFactor: CGFloat, heightFactor: CGFloat) {
        val size = CGSize(marker.width * widthFactor, marker.height * heightFactor)
        val drawn = CGRect(marker.midX - size.width / 2, marker.midY - size.height / 2, size.width, size.height)
        viewModel.resizeCrop(marker, drawn, previewScale)
    }

    fun action(label: String, perform: () -> Unit) = CustomAccessibilityAction(label) {
        perform()
        true
    }
    return listOf(
        action("Zoom in") { viewModel.applyCropScale(CropAdjustmentStep.zoomFactor) },
        action("Zoom out") { viewModel.applyCropScale(1 / CropAdjustmentStep.zoomFactor) },
        action("Rotate clockwise") { viewModel.applyCropRotation(CropAdjustmentStep.rotationRadians) },
        action("Rotate counterclockwise") { viewModel.applyCropRotation(-CropAdjustmentStep.rotationRadians) },
        action("Move left") { viewModel.moveFollow(CGSize(-step.width, 0.0)) },
        action("Move right") { viewModel.moveFollow(CGSize(step.width, 0.0)) },
        action("Move up") { viewModel.moveFollow(CGSize(0.0, -step.height)) },
        action("Move down") { viewModel.moveFollow(CGSize(0.0, step.height)) },
        action("Previous keyframe") { viewModel.seekToKeyframe(after = false) },
        action("Next keyframe") { viewModel.seekToKeyframe(after = true) },
        action("Add keyframe") { viewModel.addKeyframeAtPlayhead() },
        action("Remove keyframe") { viewModel.keyframeAtPlayhead?.let(viewModel::removeKeyframe) },
        action("Apply zoom and turn to all keyframes") { viewModel.applyZoomAndTurnAtPlayheadToAllKeyframes() },
        action("Reset follow") { viewModel.resetFollow() },
        action("Make crop wider") { reshape(CropAdjustmentStep.reshapeFactor, 1.0) },
        action("Make crop taller") { reshape(1.0, CropAdjustmentStep.reshapeFactor) },
    )
}

/** `ClipEditorView`'s static members (docs/PORTING.md §5): the layout rules its tests call. */
object ClipEditorView {
    /**
     * How far the controls reach into the bottom safe area: the trim timeline's time labels sit just clear of the
     * home indicator rather than a whole inset above it.
     */
    private const val bottomInsetOverlap: CGFloat = 12.0

    /** The least room under the controls, for a screen with little or no bottom inset. */
    private const val minimumBottomPadding: CGFloat = 8.0

    /**
     * The room under the controls, measured from the bottom of the screen, given the screen's bottom safe-area
     * inset.
     */
    fun controlsBottomPadding(safeAreaBottom: CGFloat): CGFloat =
        max(safeAreaBottom - bottomInsetOverlap, minimumBottomPadding)
}
