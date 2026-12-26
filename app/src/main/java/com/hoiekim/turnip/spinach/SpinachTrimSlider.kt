package com.hoiekim.turnip.spinach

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
import com.hoiekim.turnip.clipeditor.TrimHandleGlyphShape
import com.hoiekim.turnip.clipeditor.TrimHandleGlyphView
import com.hoiekim.turnip.clipeditor.TrimPlayheadView
import com.hoiekim.turnip.clipeditor.TrimSliderView
import com.hoiekim.turnip.clipeditor.TrimWindowFrameShape
import com.hoiekim.turnip.designsystem.TurnipTheme
import com.hoiekim.turnip.foundation.CGFloat
import com.hoiekim.turnip.foundation.CGSize
import com.hoiekim.turnip.foundation.TimeInterval
import com.hoiekim.turnip.media.ScrubCalculator
import com.hoiekim.turnip.trickdetection.ClipDurationFormatter
import com.hoiekim.turnip.trickdetection.TrickWindow
import kotlin.math.max

/**
 * Range trim bar used by the Spinach editor for both individual-clip trimming and shared all-clips trimming. Reuses
 * [TrimWindowFrameShape], [TrimHandleGlyphView], [TrimPlayheadView], and [ScrubCalculator] so vertical precision
 * scrubbing matches Turnip's clip editor.
 */
@Composable
fun SpinachTrimSlider(
    range: ClosedFloatingPointRange<TimeInterval>,
    window: TrickWindow,
    playbackTime: TimeInterval?,
    centerLabel: String,
    accentColor: Color,
    isTrimming: Boolean,
    onTrimStart: (TimeInterval) -> TimeInterval,
    onTrimEnd: (TimeInterval) -> TimeInterval,
    onFinishTrim: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var drag by remember { mutableStateOf<TrimSliderView.TimelineDrag?>(null) }
    val drawRange = drag?.range ?: range
    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        SpinachTrimTimeline(
            range = drawRange,
            window = window,
            playbackTime = playbackTime,
            accentColor = accentColor,
            isTrimming = isTrimming,
            drag = drag,
            onDragChange = { drag = it },
            onTrimStart = onTrimStart,
            onTrimEnd = onTrimEnd,
            onFinishTrim = onFinishTrim,
        )
        val startSpoken = ClipDurationFormatter.accessibilityString(window.startTime)
        val endSpoken = ClipDurationFormatter.accessibilityString(window.endTime)
        Row(
            Modifier
                .fillMaxWidth()
                .clearAndSetSemantics { contentDescription = "Trim range $startSpoken to $endSpoken" },
        ) {
            val style = TurnipTheme.typography.footnote.copy(fontFeatureSettings = "tnum")
            val color = TurnipTheme.colors.secondary
            Text(ClipDurationFormatter.string(window.startTime), style = style, color = color)
            Spacer(Modifier.weight(1f))
            Text(centerLabel, style = style, color = color)
            Spacer(Modifier.weight(1f))
            Text(ClipDurationFormatter.string(window.endTime), style = style, color = color)
        }
    }
}

@Composable
private fun SpinachTrimTimeline(
    range: ClosedFloatingPointRange<TimeInterval>,
    window: TrickWindow,
    playbackTime: TimeInterval?,
    accentColor: Color,
    isTrimming: Boolean,
    drag: TrimSliderView.TimelineDrag?,
    onDragChange: (TrimSliderView.TimelineDrag?) -> Unit,
    onTrimStart: (TimeInterval) -> TimeInterval,
    onTrimEnd: (TimeInterval) -> TimeInterval,
    onFinishTrim: () -> Unit,
) {
    val currentRange by rememberUpdatedState(range)
    val currentWindow by rememberUpdatedState(window)
    val currentTrimming by rememberUpdatedState(isTrimming)
    val currentDrag by rememberUpdatedState(drag)
    val setDrag by rememberUpdatedState(onDragChange)
    val trimStart by rememberUpdatedState(onTrimStart)
    val trimEnd by rememberUpdatedState(onTrimEnd)
    val finishTrim by rememberUpdatedState(onFinishTrim)

    BoxWithConstraints(
        Modifier
            .fillMaxWidth()
            .height(TrimSliderView.rowHeight.dp)
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val minimumDistance = TrimSliderView.minimumDragDistance.dp.toPx()
                    var change = down
                    while (true) {
                        val event = awaitPointerEvent()
                        change = event.changes.firstOrNull { it.id == down.id } ?: return@awaitEachGesture
                        if (!change.pressed) return@awaitEachGesture
                        if ((change.position - down.position).getDistance() >= minimumDistance) break
                    }
                    val scale = density.toDouble()
                    val width = size.width / scale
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
                                    handle = TrimSliderView.nearestHandle(currentWindow, touched),
                                    range = currentRange,
                                    width = width,
                                )
                                setDrag(timeline)
                            }
                            val startTime = dragStartTime
                            if (startTime == null) {
                                val touched = TrimSliderView.time(location, timeline.range, timeline.width)
                                // Capture the clamped post-jump time directly rather than reading `currentWindow`,
                                // which still reflects the pre-jump composition snapshot until recomposition lands.
                                dragStartTime = if (timeline.handle == TrimSliderView.ActiveHandle.start) {
                                    trimStart(touched)
                                } else {
                                    trimEnd(touched)
                                }
                                dragStartTranslation = translation
                            } else {
                                val sinceJump = CGSize(
                                    translation.width - dragStartTranslation.width,
                                    translation.height - dragStartTranslation.height,
                                )
                                val result = ScrubCalculator.calculate(sinceJump, scrubViewport)
                                val span = timeline.range.endInclusive - timeline.range.start
                                val target = startTime + result.timelineDelta / 2 * span
                                if (timeline.handle == TrimSliderView.ActiveHandle.start) {
                                    trimStart(target)
                                } else {
                                    trimEnd(target)
                                }
                            }
                            var next: PointerInputChange? = null
                            while (next == null) {
                                val event = awaitPointerEvent()
                                val update = event.changes.firstOrNull { it.id == down.id }
                                if (update == null || !update.pressed) {
                                    ended = true
                                    finishTrim()
                                    return@awaitEachGesture
                                }
                                if (update.position != change.position) next = update
                            }
                            change = next
                        }
                    } finally {
                        setDrag(null)
                        if (!ended && currentTrimming) finishTrim()
                    }
                }
            },
        contentAlignment = Alignment.CenterStart,
    ) {
        val width = maxWidth.value.toDouble()
        val startX = TrimSliderView.position(
            window.startTime.coerceIn(range.start, range.endInclusive), range, width,
        )
        val endX = TrimSliderView.position(
            window.endTime.coerceIn(range.start, range.endInclusive), range, width,
        )
        val cap = TrimSliderView.capWidth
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
                .background(accentColor, TrimWindowFrameShape),
        )
        SpinachTrimHandle(
            which = TrimSliderView.ActiveHandle.start,
            time = window.startTime,
            range = range,
            width = width,
            onAdjust = { target ->
                onTrimStart(target)
                onFinishTrim()
            },
        )
        SpinachTrimHandle(
            which = TrimSliderView.ActiveHandle.end,
            time = window.endTime,
            range = range,
            width = width,
            onAdjust = { target ->
                onTrimEnd(target)
                onFinishTrim()
            },
        )
        if (playbackTime != null) {
            val clamped = playbackTime.coerceIn(range.start, range.endInclusive)
            val playhead = TrimSliderView.position(clamped, range, width)
            TrimPlayheadView(Modifier.offset(x = (playhead - TrimPlayheadView.size.width / 2).dp))
        }
    }
}

@Composable
private fun SpinachTrimHandle(
    which: TrimSliderView.ActiveHandle,
    time: TimeInterval,
    range: ClosedFloatingPointRange<TimeInterval>,
    width: CGFloat,
    onAdjust: (TimeInterval) -> Unit,
) {
    val cap = TrimSliderView.capWidth
    val clamped = time.coerceIn(range.start, range.endInclusive)
    val capCenter = TrimSliderView.position(clamped, range, width) +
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
                    onAdjust(time + if (target > time) 0.1 else -0.1)
                    true
                }
            }
            .testTag(
                if (which == TrimSliderView.ActiveHandle.start) {
                    "spinach-trim-start-handle"
                } else {
                    "spinach-trim-end-handle"
                },
            ),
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
