package com.hoiekim.turnip.designsystem

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.Placeable
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Lays chips out in rows, left to right, wrapping to a new row when the next one wouldn't fit. Wrapping rather than
 * scrolling sideways: Name Clips' pager owns every horizontal drag. Each chip keeps its own (ideal) size.
 */
@Composable
fun ChipFlow(modifier: Modifier = Modifier, spacing: Dp = 8.dp, content: @Composable () -> Unit) {
    Layout(content, modifier) { measurables, constraints ->
        val spacingPx = spacing.toPx()
        val placeables = measurables.map { it.measure(Constraints()) }
        val available = if (constraints.hasBoundedWidth) constraints.maxWidth.toFloat() else Float.POSITIVE_INFINITY
        val rows = chipRows(placeables, spacingPx, available)
        val contentHeight = rows.fold(0f) { sum, row -> sum + row.height } + spacingPx * max(rows.size - 1, 0)
        val contentWidth = rows.maxOfOrNull { it.width } ?: 0f
        val width = if (constraints.hasBoundedWidth) constraints.maxWidth else contentWidth.roundToInt()
        layout(
            width.coerceIn(constraints.minWidth, constraints.maxWidth),
            contentHeight.roundToInt().coerceIn(constraints.minHeight, constraints.maxHeight),
        ) {
            var y = 0f
            for (row in rows) {
                var x = 0f
                for (index in row.indices) {
                    val placeable = placeables[index]
                    placeable.place(x.roundToInt(), y.roundToInt())
                    x += placeable.width + spacingPx
                }
                y += row.height + spacingPx
            }
        }
    }
}

private class ChipRow {
    val indices = mutableListOf<Int>()
    var width = 0f
    var height = 0f
}

private fun chipRows(placeables: List<Placeable>, spacing: Float, width: Float): List<ChipRow> {
    val rows = mutableListOf<ChipRow>()
    var current = ChipRow()
    for ((index, placeable) in placeables.withIndex()) {
        val size = placeable.width.toFloat()
        val needed = if (current.indices.isEmpty()) size else current.width + spacing + size
        if (needed > width && current.indices.isNotEmpty()) {
            rows.add(current)
            current = ChipRow()
        }
        current.width = if (current.indices.isEmpty()) size else current.width + spacing + size
        current.height = max(current.height, placeable.height.toFloat())
        current.indices.add(index)
    }
    if (current.indices.isNotEmpty()) rows.add(current)
    return rows
}

/**
 * A capsule chip (iOS's `ChipButtonStyle`): filled for a name a clip has, outlined for a suggestion. [content] is
 * its label — a `Text`, or a [TrailingIconLabel] — in the chip's font and color.
 */
@Composable
fun ChipButton(
    isProminent: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable RowScope.() -> Unit,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()
    val background = if (isProminent) {
        Modifier.background(TurnipTheme.colors.accent, CircleShape)
    } else {
        val secondary = TurnipTheme.colors.secondary
        Modifier.border(1.dp, secondary.copy(alpha = secondary.alpha * 0.6f), CircleShape)
    }
    Row(
        modifier = modifier
            .alpha(if (isPressed) 0.6f else 1f)
            .clickable(interactionSource = interactionSource, indication = null, role = Role.Button, onClick = onClick)
            // Up to the 48 dp floor vertically; sideways the next chip is only 8 dp away.
            .touchTarget(insetBy = 5.dp, axes = setOf(Orientation.Vertical))
            .then(background)
            .padding(horizontal = 12.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CompositionLocalProvider(
            LocalTextStyle provides TurnipTheme.typography.subheadline.weight(
                if (isProminent) FontWeight.SemiBold else FontWeight.Normal,
            ),
            LocalContentColor provides if (isProminent) Color.White else TurnipTheme.colors.primary,
        ) {
            content()
        }
    }
}

/**
 * Title first, icon after (iOS's `TrailingIconLabelStyle` on a `Label`): a chip's remove mark sits at its end.
 * [systemImage] is the SF Symbol's nearest Material icon, drawn at a bold caption's size.
 */
@Composable
fun TrailingIconLabel(title: String, systemImage: ImageVector, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title)
        Icon(
            imageVector = systemImage,
            contentDescription = null,
            modifier = Modifier.size(glyphSize(TurnipTheme.typography.caption.weight(FontWeight.Bold))),
        )
    }
}

/**
 * The full-screen spinner a save to the gallery runs under, on Clip List and on Name Clips. It takes every touch
 * meant for the screen under it until the save ends.
 */
@Composable
fun SavingOverlay(modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(TurnipTheme.colors.scrim)
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) {
                        awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            CircularProgressIndicator(color = Color.White)
            Text("Saving to Gallery…", color = Color.White)
        }
    }
}
