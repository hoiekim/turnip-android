package com.hoiekim.turnip.designsystem

import androidx.compose.foundation.gestures.Orientation
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp

/**
 * Grows the region a finger has to find out to the 48 dp floor — Android's minimum touch target, the counterpart of
 * the iOS app's 44 pt (docs/ACCESSIBILITY.md) — without changing what the view lays out.
 *
 * Not a size: a size re-centers the drawn glyph inside the larger box and moves it — off a tile's corner, or by
 * stretching the pill around it — while the whole point is to leave the drawing where it is. On Android the growth
 * itself is the framework's: Compose hit-tests every pointer-input element smaller than the minimum touch target
 * (`ViewConfiguration.minimumTouchTargetSize`, 48 dp) as if it were that large on each short axis, centered on it,
 * and reports the same enlarged bounds to TalkBack, so its focus rectangle grows too. A touch that lands squarely on
 * a neighbor goes to the neighbor, so a control laid out beside another one ([axes] on iOS) never takes its taps.
 *
 * So this changes nothing on the node; it states the floor at the call site, as iOS does, and puts the requirement on
 * where it is applied: on the element that carries the gesture (the `clickable` or `pointerInput` itself, laid out at
 * the glyph's own size), not on a parent that is already larger. [insetBy] and [axes] record the iOS growth; the
 * framework's floor is at least as large wherever the iOS one reaches 44 pt.
 */
@Suppress("UNUSED_PARAMETER")
fun Modifier.touchTarget(
    insetBy: Dp,
    axes: Set<Orientation> = setOf(Orientation.Horizontal, Orientation.Vertical),
): Modifier = this
