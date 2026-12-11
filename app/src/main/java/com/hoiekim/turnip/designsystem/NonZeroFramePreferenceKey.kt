package com.hoiekim.turnip.designsystem

import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.node.GlobalPositionAwareModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.requireDensity
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.unit.Density
import com.hoiekim.turnip.foundation.CGRect

/**
 * A view's on-screen frame reported outward, reducing to the latest non-zero report.
 *
 * SwiftUI gathers a frame through a `PreferenceKey`, where a plain `value = nextValue()` lets any sibling that never
 * reports — it contributes the `.zero` default — overwrite a real measurement when it reduces last, and the frame
 * then stays `.zero` with nothing failing. Compose reports a frame through a callback instead
 * ([onNonZeroFrameChange]), which applies the same guard; a type that gathers several reports reduces them with
 * [reduce].
 */
interface NonZeroFramePreferenceKey {
    val defaultValue: CGRect get() = CGRect.zero

    /** [value] after [nextValue] reports: the report, unless it is the zero frame. */
    fun reduce(value: CGRect, nextValue: CGRect): CGRect = if (nextValue != CGRect.zero) nextValue else value
}

/**
 * Calls [onFrame] with this element's frame ([frameInWindow]) whenever it changes, never with the zero frame an
 * element reports before it is laid out — the Compose side of a `NonZeroFramePreferenceKey` and its
 * `onPreferenceChange`.
 */
fun Modifier.onNonZeroFrameChange(onFrame: (CGRect) -> Unit): Modifier = this then NonZeroFrameElement(onFrame)

/**
 * This element's frame in its window, in dp: the coordinate space every frame the app passes between views uses, as
 * SwiftUI's `.global` space is on iOS. Unclipped (an element half scrolled out reports its whole frame), with any
 * layer transforms applied. For the app's edge-to-edge activity and its [FullScreenCover]s, the window's
 * coordinates are the screen's.
 */
fun LayoutCoordinates.frameInWindow(density: Density): CGRect {
    val root = findRootCoordinates()
    val bounds = root.localBoundingBoxOf(this, clipBounds = false)
    val origin = root.localToWindow(Offset.Zero)
    val px = density.density.toDouble()
    return CGRect(
        (bounds.left + origin.x) / px,
        (bounds.top + origin.y) / px,
        bounds.width / px,
        bounds.height / px,
    )
}

private data class NonZeroFrameElement(val onFrame: (CGRect) -> Unit) : ModifierNodeElement<NonZeroFrameNode>() {
    override fun create() = NonZeroFrameNode(onFrame)

    override fun update(node: NonZeroFrameNode) {
        node.onFrame = onFrame
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "onNonZeroFrameChange"
    }
}

private class NonZeroFrameNode(var onFrame: (CGRect) -> Unit) : Modifier.Node(), GlobalPositionAwareModifierNode {
    private var reported: CGRect = CGRect.zero

    override fun onGloballyPositioned(coordinates: LayoutCoordinates) {
        if (!coordinates.isAttached) return
        val frame = coordinates.frameInWindow(requireDensity())
        if (frame == CGRect.zero || frame == reported) return
        reported = frame
        onFrame(frame)
    }
}
