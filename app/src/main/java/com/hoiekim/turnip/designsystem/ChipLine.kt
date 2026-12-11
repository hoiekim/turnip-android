package com.hoiekim.turnip.designsystem

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.Placeable
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.hoiekim.turnip.foundation.CGFloat
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Lays chips out on one line, left to right, and never wraps: each at its own width while the line has room for
 * it, the first that doesn't fit cut short to the room left, and the chips after it left out. A chip is cut by
 * being offered less width than it wants, so it has to cut its own text, as a one-line `Text` does with an
 * ellipsis at its tail (`maxLines = 1`, `overflow = TextOverflow.Ellipsis`).
 *
 * A left-out chip is not placed at all, so it never shows; the iOS layout parks it past the trailing edge and the
 * call site clips the line, which is harmless here too.
 *
 * [minimumCutWidth] is the least width a chip is cut to: its padding, a letter and the ellipsis. With less room
 * left than that, the chip before it is cut instead, so the line still ends in an ellipsis. The default fits a
 * caption-sized chip at the default text size; chips whose text follows the font scale pass one scaled with it.
 */
@Composable
fun ChipLine(
    modifier: Modifier = Modifier,
    spacing: Dp = 4.dp,
    minimumCutWidth: Dp = 32.dp,
    content: @Composable () -> Unit,
) {
    Layout(content, modifier) { measurables, constraints ->
        val ideal = measurables.map { it.maxIntrinsicWidth(Constraints.Infinity) }
        // Every chip whole, or the width offered when that is less.
        val spacingPx = spacing.toPx()
        val idealWidth = ceil(ideal.sum() + spacingPx * max(ideal.size - 1, 0)).toInt()
        val width = (if (constraints.hasBoundedWidth) min(constraints.maxWidth, idealWidth) else idealWidth)
            .coerceIn(constraints.minWidth, constraints.maxWidth)
        val lineHeight = measurables.indices.maxOfOrNull { measurables[it].maxIntrinsicHeight(ideal[it]) } ?: 0
        val height = lineHeight.coerceIn(constraints.minHeight, constraints.maxHeight)

        // The arithmetic runs in dp, the iOS points its tolerances are stated in.
        val offered = ChipLine.widths(
            ideal = ideal.map { it / density.toDouble() },
            spacing = spacing.value.toDouble(),
            available = width / density.toDouble(),
            minimumCutWidth = minimumCutWidth.value.toDouble(),
        )
        val placed = mutableListOf<Pair<Placeable, Int>>()
        for ((index, offer) in offered.withIndex()) {
            offer ?: continue
            val offeredPx = (offer * density).roundToInt().coerceAtLeast(0)
            placed += measurables[index].measure(Constraints(maxWidth = offeredPx, maxHeight = lineHeight)) to offeredPx
        }
        layout(width, height) {
            var x = 0f
            for ((placeable, offeredPx) in placed) {
                placeable.place(x.roundToInt(), (height - placeable.height) / 2)
                x += offeredPx + spacingPx
            }
        }
    }
}

object ChipLine {
    /**
     * The width each chip, [ideal] wide on its own, is offered on a line [available] wide; `null` for one left out.
     * Every chip that fits keeps its own width. The first that doesn't is offered the room left when that is at
     * least [minimumCutWidth]; otherwise it is left out and the chip before it is offered a point less than its own
     * width, which cuts it. The first chip, with nothing before it, is offered whatever room there is.
     */
    fun widths(ideal: List<CGFloat>, spacing: CGFloat, available: CGFloat, minimumCutWidth: CGFloat): List<CGFloat?> {
        val placed = mutableListOf<CGFloat>()
        var end = 0.0
        for (width in ideal) {
            val start = if (placed.isEmpty()) 0.0 else end + spacing
            if (start + width <= available + 0.5) {
                placed.add(width)
                end = start + width
                continue
            }
            val room = available - start
            if (room >= minimumCutWidth || placed.isEmpty()) {
                placed.add(max(room, 0.0))
            } else {
                placed[placed.size - 1] = max(placed[placed.size - 1] - 1, 0.0)
            }
            break
        }
        return placed + List(ideal.size - placed.size) { null }
    }
}
