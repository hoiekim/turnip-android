package com.hoiekim.turnip.cliplist

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import com.hoiekim.turnip.foundation.CGFloat
import com.hoiekim.turnip.foundation.TimeInterval
import com.hoiekim.turnip.trickdetection.ClipDurationFormatter
import com.hoiekim.turnip.trickdetection.TrickWindow
import kotlin.math.max
import kotlin.math.min

/**
 * A read-only indicator of where a clip's window sits within the full source video (`docs/UIUX.md` § "Clip List").
 * The track spans the whole asset (`0...duration`), not just the window plus local context, with the window drawn as
 * a highlighted segment — so a glance at the grid shows roughly which part of the video each clip is from.
 *
 * Not draggable: trimming lives in the editor (Name Clips' card opens it), so the timeline on a tile or a card can
 * show the whole video instead of a zoomed-in range that stays finger-sized.
 */
@Composable
fun ClipRangeTimelineView(window: TrickWindow, duration: TimeInterval, modifier: Modifier = Modifier) {
    val description = ClipRangeTimelineView.accessibilityDescription(window, duration)
    BoxWithConstraints(
        modifier
            .fillMaxWidth()
            .height(ClipRangeTimelineView.trackHeight.dp)
            .clearAndSetSemantics { contentDescription = description },
    ) {
        val width = maxWidth.value.toDouble()
        val span = max(duration, 0.01)
        val startX = ClipRangeTimelineView.position(window.startTime, span, width)
        val endX = ClipRangeTimelineView.position(window.endTime, span, width)
        Box(
            Modifier
                .fillMaxSize()
                .background(Color.White.copy(alpha = 0.3f), CircleShape),
        )
        Box(
            Modifier
                .offset(x = startX.dp)
                .width(max(endX - startX, 2.0).dp)
                .fillMaxHeight()
                .background(Color.White, CircleShape),
        )
    }
}

/** [ClipRangeTimelineView]'s statics. */
object ClipRangeTimelineView {
    const val trackHeight: CGFloat = 4.0

    /** Where the window sits in the video, in words: what the bar draws. */
    fun accessibilityDescription(window: TrickWindow, duration: TimeInterval): String =
        "Clip from ${ClipDurationFormatter.string(window.startTime)} to " +
            ClipDurationFormatter.string(window.endTime) +
            " of ${ClipDurationFormatter.string(duration)}"

    /** Where [time] lands along a track [width] wide spanning `0...span`, clamped onto the track. */
    fun position(time: TimeInterval, span: TimeInterval, width: CGFloat): CGFloat =
        min(max(time / span, 0.0), 1.0) * width
}
