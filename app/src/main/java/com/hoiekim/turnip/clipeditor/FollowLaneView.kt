package com.hoiekim.turnip.clipeditor

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChevronLeft
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.hoiekim.turnip.designsystem.TurnipTheme
import com.hoiekim.turnip.designsystem.weight
import com.hoiekim.turnip.foundation.CGFloat
import com.hoiekim.turnip.foundation.CGSize
import com.hoiekim.turnip.foundation.TimeInterval
import com.hoiekim.turnip.media.ScrubCalculator
import com.hoiekim.turnip.trickdetection.ClipDurationFormatter
import com.hoiekim.turnip.trickdetection.TrickWindow
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * The follow lane (`docs/UIUX.md` § "Clip Detail / Editor"): the follow crop's keyframes over the trim window, between
 * the crop buttons and the trim timeline.
 *
 * It spans the window rather than the whole video, so a 4-second clip from a 3-minute take still gets the lane's whole
 * width. Each keyframe is a diamond, hollow while it is where Auto follow put it and filled once the user set or moved
 * it; one a trim has left outside the window is a marker at that end, since it still shapes the curve there. A drag
 * anywhere scrubs the playhead through the window with the trim timeline's vertical drag-to-slow precision
 * ([ScrubCalculator]), and pauses playback; tapping a diamond jumps to it. The button at the trailing end adds a
 * keyframe at the playhead or removes the one under it, and a long press on a diamond jumps to it and offers to remove
 * it or to give every keyframe its zoom and turn. For TalkBack the lane is adjustable, a tenth of a second a swipe, the
 * trim handles' step.
 */
@Composable
fun FollowLaneView(viewModel: ClipEditorViewModel, modifier: Modifier = Modifier) {
    /** The keyframe a long press is offering choices for. */
    var pressedKeyframe by remember { mutableStateOf<FollowKeyframe?>(null) }
    // No spacing: the button's own 44 dp width already sets its glyph off from the lane's end.
    Row(modifier.height(FollowLaneView.height.dp), verticalAlignment = Alignment.CenterVertically) {
        FollowLaneTrack(viewModel, onLongPress = { pressedKeyframe = it }, modifier = Modifier.weight(1f))
        FollowKeyframeButton(viewModel)
    }
    pressedKeyframe?.let { keyframe ->
        FollowKeyframeChoices(viewModel, keyframe, onDismiss = { pressedKeyframe = null })
    }
}

/**
 * The window the drag maps onto, frozen for the gesture, and the playhead time and drag translation the precision
 * scrub is measured from.
 */
private data class LaneDrag(
    val window: TrickWindow,
    val width: CGFloat,
    val startTime: TimeInterval,
    val startTranslation: CGSize,
)

@Composable
private fun FollowLaneTrack(
    viewModel: ClipEditorViewModel,
    onLongPress: (FollowKeyframe) -> Unit,
    modifier: Modifier,
) {
    var drag by remember { mutableStateOf<LaneDrag?>(null) }
    val scope = rememberCoroutineScope()
    val pressed by rememberUpdatedState(onLongPress)
    val count = viewModel.followKeyframes.size
    val playhead = ClipDurationFormatter.accessibilityString(viewModel.playbackTime)
    val keyframes = if (count == 1) "1 keyframe" else "$count keyframes"
    val laneWindow = viewModel.window
    BoxWithConstraints(
        modifier
            .fillMaxHeight()
            .clearAndSetSemantics {
                contentDescription = "Follow keyframes"
                stateDescription = "$keyframes, playhead at $playhead"
                progressBarRangeInfo = ProgressBarRangeInfo(
                    current = viewModel.playbackTime.toFloat(),
                    range = laneWindow.startTime.toFloat()..max(laneWindow.endTime, laneWindow.startTime).toFloat(),
                    steps = TrimSliderView.accessibilitySteps(laneWindow.startTime..laneWindow.endTime),
                )
                setProgress { target ->
                    val step = if (target > viewModel.currentTime) 0.1 else -0.1
                    viewModel.scrubFollowLane(viewModel.currentTime + step)
                    true
                }
            }
            .testTag("follow-lane")
            // The row keeps a 48 dp target through the framework's own floor (`touchTarget`).
            .pointerInput(viewModel) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val scale = density.toDouble()
                    val width = size.width / scale
                    val startX = down.position.x / scale
                    // `DragGesture(minimumDistance: 0)`: its first change is the touch itself.
                    val window = viewModel.window
                    val touched = FollowLaneView.time(startX, window, width)
                    viewModel.scrubFollowLane(touched)
                    val laneDrag = LaneDrag(window, width, touched, CGSize.zero)
                    drag = laneDrag
                    var didLongPress = false
                    var longPress: Job? = null
                    FollowLaneView.diamond(viewModel.followKeyframes, startX, window, width)?.let { keyframe ->
                        // A still press on a diamond, held: the playhead goes to its keyframe, and a choice opens
                        // between removing it, as the trailing button would there, and giving every keyframe its
                        // zoom and turn.
                        longPress = scope.launch {
                            delay((FollowLaneView.longPressDuration * 1000).toLong())
                            didLongPress = true
                            viewModel.scrubFollowLane(keyframe.time)
                            pressed(keyframe)
                        }
                    }
                    var translation = CGSize.zero
                    try {
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            translation = CGSize(
                                (change.position.x - down.position.x) / scale,
                                (change.position.y - down.position.y) / scale,
                            )
                            if (!change.pressed) break
                            if (hypot(translation.width, translation.height) >= FollowLaneView.tapSlop) {
                                longPress?.cancel()
                            }
                            if (didLongPress) continue
                            val moved = CGSize(
                                translation.width - laneDrag.startTranslation.width,
                                translation.height - laneDrag.startTranslation.height,
                            )
                            val usable = max(laneDrag.width - 2 * FollowLaneView.inset, 1.0)
                            val result = ScrubCalculator.calculate(moved, CGSize(usable, FollowLaneView.height))
                            val span = laneDrag.window.endTime - laneDrag.window.startTime
                            viewModel.scrubFollowLane(laneDrag.startTime + result.timelineDelta / 2 * span)
                        }
                        longPress?.cancel()
                        if (!didLongPress && hypot(translation.width, translation.height) < FollowLaneView.tapSlop) {
                            // A tap on a diamond lands on its keyframe exactly.
                            FollowLaneView.diamond(viewModel.followKeyframes, startX, laneDrag.window, width)
                                ?.let { viewModel.scrubFollowLane(it.time) }
                        }
                    } finally {
                        longPress?.cancel()
                        drag = null
                    }
                }
            },
        contentAlignment = Alignment.CenterStart,
    ) {
        val width = maxWidth.value.toDouble()
        val window = drag?.window ?: viewModel.window
        // Translucent rather than a system gray: the lane sits on the frosted surround, which every dark gray all
        // but vanishes into. Edge to edge of the track, so its leading end lines up with the trim timeline's below,
        // and the markers past the window sit inside its rounded ends.
        Box(
            Modifier
                .fillMaxWidth()
                .height(FollowLaneView.trackHeight.dp)
                .background(Color.White.copy(alpha = 0.16f), CircleShape),
        )
        for (keyframe in viewModel.followKeyframes) {
            FollowLaneMarker(keyframe, window, width)
        }
        Box(
            Modifier
                .offset(x = (FollowLaneView.x(viewModel.playbackTime, window, width) - 1.5).dp)
                .size(3.dp, FollowLaneView.height.dp)
                .background(Color.White, CircleShape),
        )
    }
}

/** A diamond inside the window; past an end, a chevron at that end pointing the way it lies. */
@Composable
private fun FollowLaneMarker(keyframe: FollowKeyframe, window: TrickWindow, width: CGFloat) {
    if (keyframe.time < window.startTime || keyframe.time > window.endTime) {
        val isBefore = keyframe.time < window.startTime
        Box(
            Modifier
                .offset(x = if (isBefore) 0.dp else (width - FollowLaneView.inset / 2).dp)
                .size((FollowLaneView.inset / 2).dp, FollowLaneView.height.dp),
            contentAlignment = Alignment.Center,
        ) {
            // `.caption2.weight(.bold)`: the glyph a little larger than its slot, as the symbol is.
            Icon(
                imageVector = if (isBefore) Icons.Filled.ChevronLeft else Icons.Filled.ChevronRight,
                contentDescription = null,
                tint = TurnipTheme.colors.secondary,
                modifier = Modifier.requiredSize(14.dp * LocalDensity.current.fontScale),
            )
        }
    } else {
        FollowKeyframeDiamond(
            isUserSet = !keyframe.isAutoFollows,
            modifier = Modifier
                .offset(x = (FollowLaneView.x(keyframe.time, window, width) - FollowLaneView.diamondSize / 2).dp)
                .size(FollowLaneView.diamondSize.dp),
        )
    }
}

/**
 * Adds a keyframe at the playhead, or removes the one under it ([ClipEditorViewModel.keyframeReach]).
 */
@Composable
private fun FollowKeyframeButton(viewModel: ClipEditorViewModel) {
    val removes = viewModel.keyframeAtPlayhead != null
    Box(
        Modifier
            .width(FollowLaneView.buttonWidth.dp)
            .fillMaxHeight()
            .clickable(
                interactionSource = null,
                indication = ripple(bounded = false, radius = 22.dp),
                role = Role.Button,
                onClick = viewModel::toggleKeyframeAtPlayhead,
            )
            .semantics { contentDescription = if (removes) "Remove keyframe" else "Add keyframe" }
            .testTag("follow-keyframe-button"),
        contentAlignment = Alignment.Center,
    ) {
        DiamondGlyph(removes = removes, color = TurnipTheme.colors.yellow)
    }
}

/**
 * SF Symbols' `plus.diamond` / `minus.diamond` at `.title3`, which Material's icons have no counterpart for: a
 * diamond outline with a plus or a minus in it.
 */
@Composable
private fun DiamondGlyph(removes: Boolean, color: Color) {
    val fontScale = LocalDensity.current.fontScale
    Canvas(Modifier.size(24.dp * fontScale)) {
        val side = size.minDimension
        val center = Offset(size.width / 2, size.height / 2)
        val half = side * 0.46f
        val stroke = Stroke(width = 1.8.dp.toPx() * fontScale, cap = StrokeCap.Round, join = StrokeJoin.Round)
        val outline = Path().apply {
            moveTo(center.x, center.y - half)
            lineTo(center.x + half, center.y)
            lineTo(center.x, center.y + half)
            lineTo(center.x - half, center.y)
            close()
        }
        drawPath(outline, color, style = stroke)
        val arm = side * 0.18f
        val width = stroke.width
        drawLine(color, Offset(center.x - arm, center.y), Offset(center.x + arm, center.y), width, StrokeCap.Round)
        if (!removes) {
            drawLine(color, Offset(center.x, center.y - arm), Offset(center.x, center.y + arm), width, StrokeCap.Round)
        }
    }
}

/**
 * The long press's choices (iOS's confirmation dialog, titled "Keyframe" with the title hidden): give every keyframe
 * this one's zoom and turn, or remove it. A bottom sheet of the actions, Cancel last, as the action sheet reads.
 */
@Composable
private fun FollowKeyframeChoices(viewModel: ClipEditorViewModel, keyframe: FollowKeyframe, onDismiss: () -> Unit) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    fun choose(action: () -> Unit) {
        action()
        scope.launch { sheetState.hide() }.invokeOnCompletion { onDismiss() }
    }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .padding(bottom = 16.dp)
                .navigationBarsPadding(),
        ) {
            TextButton(
                onClick = { choose { viewModel.applyZoomAndTurnToAllKeyframes(keyframe) } },
                modifier = Modifier.fillMaxWidth().testTag("follow-apply-to-all-button"),
            ) {
                Text("Apply zoom and turn to all keyframes", style = TurnipTheme.typography.body)
            }
            TextButton(
                onClick = { choose { viewModel.removeKeyframe(keyframe) } },
                modifier = Modifier.fillMaxWidth().testTag("follow-remove-keyframe-button"),
            ) {
                Text("Remove keyframe", style = TurnipTheme.typography.body, color = TurnipTheme.colors.red)
            }
            TextButton(onClick = { choose {} }, modifier = Modifier.fillMaxWidth()) {
                Text("Cancel", style = TurnipTheme.typography.body.weight(FontWeight.SemiBold))
            }
        }
    }
}

/** [FollowLaneView]'s statics (docs/PORTING.md §5): its layout and the pure time ↔ position mapping. */
object FollowLaneView {
    /**
     * The lane's row: the playhead's height, the tallest thing drawn on it. Its touches reach [touchOutset] past it
     * above and below, so a drag on it or a tap on its button still has a full-size target.
     */
    const val height: CGFloat = 28.0
    const val touchOutset: CGFloat = 8.0

    /** The translucent track the diamonds sit on. */
    const val trackHeight: CGFloat = 18.0

    /**
     * The keyframe button's width: the touch-target floor, which also sets the lane's trailing end in from the trim
     * timeline's.
     */
    const val buttonWidth: CGFloat = 44.0

    /** Room inside each end of the lane for a diamond on the window's edge and the markers past it. */
    const val inset: CGFloat = 22.0
    const val diamondSize: CGFloat = 14.0
    const val longPressDuration: TimeInterval = 0.5

    /** How far a touch may sit from a diamond's center and still be on it. */
    const val diamondReach: CGFloat = 22.0

    /** How far a touch may travel and still be a tap, or a long press. */
    const val tapSlop: CGFloat = 6.0

    /** The keyframe whose diamond is under `locationX`, the nearest if two are. */
    fun diamond(
        keyframes: List<FollowKeyframe>,
        locationX: CGFloat,
        window: TrickWindow,
        width: CGFloat,
    ): FollowKeyframe? = keyframes
        .filter { it.time >= window.startTime && it.time <= window.endTime }
        .map { it to abs(x(it.time, window, width) - locationX) }
        .filter { it.second <= diamondReach }
        .minByOrNull { it.second }
        ?.first

    fun x(time: TimeInterval, window: TrickWindow, width: CGFloat): CGFloat {
        val span = window.endTime - window.startTime
        val usable = width - 2 * inset
        if (!(span > 0 && usable > 0)) return inset
        val fraction = min(max((time - window.startTime) / span, 0.0), 1.0)
        return inset + fraction * usable
    }

    fun time(x: CGFloat, window: TrickWindow, width: CGFloat): TimeInterval {
        val usable = width - 2 * inset
        if (!(usable > 0)) return window.startTime
        val fraction = min(max((x - inset) / usable, 0.0), 1.0)
        return window.startTime + fraction * (window.endTime - window.startTime)
    }
}

/**
 * A keyframe's mark: hollow while it is where Auto follow put it, filled yellow once the user has set or moved it —
 * the split Photos' Cinematic editor draws between automatic and manual focus points.
 */
@Composable
fun FollowKeyframeDiamond(isUserSet: Boolean, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        // A square of the frame's size turned 45° and scaled to 0.72 about its center.
        val side = size.minDimension * 0.72f
        val topLeft = Offset((size.width - side) / 2, (size.height - side) / 2)
        val square = Size(side, side)
        rotate(45f) {
            if (isUserSet) {
                drawRect(TurnipTheme.colors.yellow, topLeft, square)
            } else {
                drawRect(Color.White, topLeft, square, style = Stroke(width = 2.dp.toPx()))
            }
        }
    }
}
