package com.hoiekim.turnip.clipeditor

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import com.hoiekim.turnip.designsystem.TurnipTheme
import com.hoiekim.turnip.foundation.CGFloat
import com.hoiekim.turnip.foundation.CGSize
import com.hoiekim.turnip.foundation.TimeInterval
import com.hoiekim.turnip.media.ScrubCalculator
import com.hoiekim.turnip.trickdetection.ClipDurationFormatter
import com.hoiekim.turnip.trickdetection.TrickWindow
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * The editor's scrub bar: the whole source video's timeline, with drag handles on start/end and a playhead tracking
 * preview playback (`docs/UIUX.md` § "Clip Detail / Editor").
 *
 * The timeline spans the whole asset ([ClipEditorViewModel.visibleRange]), not a zoomed-in range around the window —
 * so the trim window's position always reads as "roughly this part of the video." That makes the handles
 * sub-pixel-precise on a multi-minute video, so dragging maps vertical drag distance to precision via
 * [ScrubCalculator] (`docs/SCRUB_DESIGN.md`): dragging straight horizontal moves the handle 1:1; dragging upward makes
 * the same horizontal movement move the handle a smaller amount, for fine control; dragging downward is neutral.
 * Dragging anywhere on the timeline grabs the nearer handle, and the drag's time mapping is frozen for the gesture so
 * the draft window's own growth can't shift the scale mid-drag. Handle drags report through the view model; they
 * move the window only, never the crop.
 *
 * The window is a frame straddling the track ([TrimWindowFrameShape]) whose end caps hold the handles. The caps sit
 * outside the clip's span, so time maps onto the track minus a cap's width at either end: a window at the video's
 * full extent still keeps both caps on the track.
 */
@Composable
fun TrimSliderView(viewModel: ClipEditorViewModel, modifier: Modifier = Modifier) {
    val range = viewModel.visibleRange
    if (range == null) {
        Box(modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            CircularProgressIndicator(
                modifier = Modifier
                    .size(20.dp)
                    .semantics { contentDescription = "Loading timeline" },
                color = TurnipTheme.colors.secondary,
                strokeWidth = 2.dp,
            )
        }
        return
    }
    // The in-flight drag, `@GestureState` on iOS: cleared when the gesture is over however it ended.
    var drag by remember { mutableStateOf<TrimSliderView.TimelineDrag?>(null) }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        // Frozen for the gesture's duration: the drag's time mapping is captured once in `TimelineDrag`, so the
        // drawing must use that same range — the live range tracks the growing window and would let the handles
        // drift out from under the finger mid-drag.
        TrimTimeline(
            viewModel = viewModel,
            range = drag?.range ?: range,
            drag = drag,
            onDragChange = { drag = it },
        )
        val window = viewModel.window
        val start = ClipDurationFormatter.accessibilityString(window.startTime)
        val end = ClipDurationFormatter.accessibilityString(window.endTime)
        Row(
            Modifier
                .fillMaxWidth()
                // The window the two handles currently bracket, read as one element rather than as two unlabeled
                // timestamps.
                .clearAndSetSemantics { contentDescription = "Trim range $start to $end" },
        ) {
            val style = TurnipTheme.typography.footnote
            val color = TurnipTheme.colors.secondary
            Text(ClipDurationFormatter.string(window.startTime), style = style, color = color)
            Spacer(Modifier.weight(1f))
            Text(viewModel.durationLabel, style = style, color = color)
            Spacer(Modifier.weight(1f))
            Text(ClipDurationFormatter.string(window.endTime), style = style, color = color)
        }
    }
}

/**
 * The timeline row: the track, the window's frame, its two handles and the playhead, and the drag that moves the
 * handles.
 *
 * The very first update of a drag jumps the grabbed handle straight to the touch (grab-anywhere-on-the-timeline).
 * Every update after that re-derives the handle's time from [ScrubCalculator], applied to the movement since that
 * jump: the grabbed handle's own time as of the jump is where the calculator is applied from, rather than
 * accumulating each tick's delta onto the last (`docs/SCRUB_DESIGN.md` "Gesture State").
 */
@Composable
private fun TrimTimeline(
    viewModel: ClipEditorViewModel,
    range: ClosedFloatingPointRange<TimeInterval>,
    drag: TrimSliderView.TimelineDrag?,
    onDragChange: (TrimSliderView.TimelineDrag?) -> Unit,
) {
    val currentRange by rememberUpdatedState(range)
    val currentDrag by rememberUpdatedState(drag)
    val setDrag by rememberUpdatedState(onDragChange)
    BoxWithConstraints(
        Modifier
            .fillMaxWidth()
            .height(TrimSliderView.rowHeight.dp)
            // The row keeps a 48 dp target through the framework's own floor (`touchTarget`).
            .pointerInput(viewModel) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val minimumDistance = TrimSliderView.minimumDragDistance.dp.toPx()
                    // SwiftUI's `DragGesture()` reports nothing until the finger has moved its minimum distance;
                    // a touch that lifts first is no drag.
                    var change = down
                    while (true) {
                        val event = awaitPointerEvent()
                        change = event.changes.firstOrNull { it.id == down.id } ?: return@awaitEachGesture
                        if (!change.pressed) return@awaitEachGesture
                        if ((change.position - down.position).getDistance() >= minimumDistance) break
                    }
                    val scale = density.toDouble()
                    val width = size.width / scale
                    // The calculator's 1:1 branch means "one span of the timeline per span of drag," and the
                    // timeline's span is the track minus the two caps.
                    val scrubViewport = CGSize(width - 2 * TrimSliderView.capWidth, size.height / scale)
                    var dragStartTime: TimeInterval? = null
                    var dragStartTranslation = CGSize.zero
                    var ended = false
                    try {
                        while (true) {
                            val location = change.position.x / scale
                            val translation = CGSize(
                                (change.position.x - down.position.x) / scale,
                                (change.position.y - down.position.y) / scale,
                            )
                            var timeline = currentDrag
                            if (timeline == null) {
                                val touched = TrimSliderView.time(location, currentRange, width)
                                timeline = TrimSliderView.TimelineDrag(
                                    handle = TrimSliderView.nearestHandle(viewModel.window, touched),
                                    range = currentRange,
                                    width = width,
                                )
                                setDrag(timeline)
                            }
                            val startTime = dragStartTime
                            if (startTime == null) {
                                // First sample of this drag: grab-anywhere jumps straight to the touch;
                                // ScrubCalculator governs movement after this, relative to the handle's resulting
                                // (possibly clamped) time.
                                val touched = TrimSliderView.time(location, timeline.range, timeline.width)
                                apply(viewModel, touched, timeline.handle)
                                dragStartTime = if (timeline.handle == TrimSliderView.ActiveHandle.start) {
                                    viewModel.window.startTime
                                } else {
                                    viewModel.window.endTime
                                }
                                dragStartTranslation = translation
                            } else {
                                val sinceJump = CGSize(
                                    translation.width - dragStartTranslation.width,
                                    translation.height - dragStartTranslation.height,
                                )
                                val result = ScrubCalculator.calculate(sinceJump, scrubViewport)
                                val span = timeline.range.endInclusive - timeline.range.start
                                apply(viewModel, startTime + result.timelineDelta / 2 * span, timeline.handle)
                            }
                            var next: PointerInputChange? = null
                            while (next == null) {
                                val event = awaitPointerEvent()
                                val update = event.changes.firstOrNull { it.id == down.id }
                                if (update == null || !update.pressed) {
                                    ended = true
                                    viewModel.finishTrim()
                                    return@awaitEachGesture
                                }
                                if (update.position != change.position) next = update
                            }
                            change = next
                        }
                    } finally {
                        setDrag(null)
                        // A drag the system cancelled never reports its end: if the trim latch is still set,
                        // `finishTrim()` never ran, so the player would stay paused and the loop-back would stay
                        // suppressed for the rest of the session. The call is idempotent (clear + seek + play).
                        if (!ended && viewModel.isTrimming) viewModel.finishTrim()
                    }
                }
            },
        contentAlignment = Alignment.CenterStart,
    ) {
        val width = maxWidth.value.toDouble()
        val window = viewModel.window
        val startX = TrimSliderView.position(window.startTime, range, width)
        val endX = TrimSliderView.position(window.endTime, range, width)
        val cap = TrimSliderView.capWidth
        // An opaque mid gray, not a background tone or a translucent fill: the track sits on the editor's frosted
        // surround, which both all but vanish into.
        Box(
            Modifier
                .fillMaxWidth()
                .height(TrimSliderView.trackHeight.dp)
                .background(TrimSliderView.trackColor, RoundedCornerShape(TrimSliderView.trackCornerRadius.dp)),
        )
        Box(
            Modifier
                .offset(x = (startX - cap).dp)
                .size((max(endX - startX, 0.0) + 2 * cap).dp, TrimSliderView.frameHeight.dp)
                .background(TurnipTheme.colors.accent, TrimWindowFrameShape),
        )
        TrimHandle(viewModel, TrimSliderView.ActiveHandle.start, window.startTime, range, width)
        TrimHandle(viewModel, TrimSliderView.ActiveHandle.end, window.endTime, range, width)
        val playhead = TrimSliderView.position(viewModel.playbackTime, range, width)
        TrimPlayheadView(Modifier.offset(x = (playhead - TrimPlayheadView.size.width / 2).dp))
    }
}

/**
 * One handle's glyph, centered on its cap, which sits just outside the handle's own time. 44 dp wide, the frame
 * TalkBack draws its focus on, and adjustable in tenth-second steps.
 */
@Composable
private fun TrimHandle(
    viewModel: ClipEditorViewModel,
    which: TrimSliderView.ActiveHandle,
    time: TimeInterval,
    range: ClosedFloatingPointRange<TimeInterval>,
    width: CGFloat,
) {
    val cap = TrimSliderView.capWidth
    val capCenter = TrimSliderView.position(time, range, width) +
        (if (which == TrimSliderView.ActiveHandle.start) -cap else cap) / 2
    val label = if (which == TrimSliderView.ActiveHandle.start) "Trim start" else "Trim end"
    Box(
        Modifier
            .offset(x = (capCenter - 22).dp)
            .width(44.dp)
            .height(TrimSliderView.rowHeight.dp)
            .semantics {
                contentDescription = label
                stateDescription = ClipDurationFormatter.accessibilityString(time)
                progressBarRangeInfo = ProgressBarRangeInfo(
                    current = time.toFloat(),
                    range = range.start.toFloat()..range.endInclusive.toFloat(),
                    steps = TrimSliderView.accessibilitySteps(range),
                )
                setProgress { target ->
                    // Tenth-second steps for TalkBack: the step the range info asks for.
                    apply(viewModel, time + if (target > time) 0.1 else -0.1, which)
                    viewModel.finishTrim()
                    true
                }
            }
            .testTag(if (which == TrimSliderView.ActiveHandle.start) "trim-start-handle" else "trim-end-handle"),
        contentAlignment = Alignment.Center,
    ) {
        TrimHandleGlyphView(
            if (which == TrimSliderView.ActiveHandle.start) {
                TrimHandleGlyphShape.Direction.leading
            } else {
                TrimHandleGlyphShape.Direction.trailing
            },
        )
    }
}

private fun apply(viewModel: ClipEditorViewModel, time: TimeInterval, handle: TrimSliderView.ActiveHandle) {
    when (handle) {
        TrimSliderView.ActiveHandle.start -> viewModel.trimStart(time)
        TrimSliderView.ActiveHandle.end -> viewModel.trimEnd(time)
    }
}

/** [TrimSliderView]'s statics and nested types (docs/PORTING.md §5). */
object TrimSliderView {
    enum class ActiveHandle { start, end }

    /** The in-flight drag: which handle it grabbed plus the frozen time mapping. */
    data class TimelineDrag(
        val handle: ActiveHandle,
        val range: ClosedFloatingPointRange<TimeInterval>,
        val width: CGFloat,
    )

    /**
     * The timeline row's height: the playhead's, the tallest element. Its touches reach [touchOutset] past it above
     * and below, so the timeline keeps a full-size target.
     */
    val rowHeight: CGFloat = TrimPlayheadView.size.height
    const val touchOutset: CGFloat = 4.0
    const val trackHeight: CGFloat = 26.0
    const val trackCornerRadius: CGFloat = 4.0

    /** The window frame extends past the track by a few points top and bottom. */
    const val frameHeight: CGFloat = 32.0
    const val capWidth: CGFloat = TrimWindowFrameShape.capWidth

    /** SwiftUI's `DragGesture()` default minimum distance. */
    const val minimumDragDistance: CGFloat = 10.0

    /** `Color(.systemGray3)` in dark mode. */
    val trackColor = Color(0xFF48484A)

    /**
     * Time maps onto the track inset by a cap at either end (see the type's doc), so `width` is the whole track's and
     * the usable span is derived here.
     */
    fun position(time: TimeInterval, range: ClosedFloatingPointRange<TimeInterval>, width: CGFloat): CGFloat {
        val span = range.endInclusive - range.start
        val usable = width - 2 * capWidth
        if (!(span > 0 && usable > 0)) return capWidth
        return capWidth + (time - range.start) / span * usable
    }

    fun time(x: CGFloat, range: ClosedFloatingPointRange<TimeInterval>, width: CGFloat): TimeInterval {
        val span = range.endInclusive - range.start
        val usable = width - 2 * capWidth
        if (!(usable > 0)) return range.start
        return range.start + (x - capWidth) / usable * span
    }

    /**
     * The handle nearer to a touch, so a drag anywhere on the timeline grabs something sensible instead of requiring
     * a hit on the handle's cap.
     */
    fun nearestHandle(window: TrickWindow, time: TimeInterval): ActiveHandle =
        if (abs(time - window.startTime) <= abs(time - window.endTime)) ActiveHandle.start else ActiveHandle.end

    /**
     * The steps a TalkBack adjustment of a control over `range` takes so each moves a tenth of a second, the step
     * VoiceOver's adjustable action takes on iOS.
     */
    fun accessibilitySteps(range: ClosedFloatingPointRange<TimeInterval>): Int =
        max(((range.endInclusive - range.start) / 0.1).roundToInt() - 1, 0)
}
