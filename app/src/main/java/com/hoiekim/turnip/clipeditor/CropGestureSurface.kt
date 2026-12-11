package com.hoiekim.turnip.clipeditor

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.pointerInput
import com.hoiekim.turnip.foundation.CGFloat
import com.hoiekim.turnip.foundation.CGSize
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2

/**
 * The editor's crop gestures — pinch to zoom, two-finger rotate and one-finger drag, all able to run at once — as one
 * pointer-input loop that runs three recognizers side by side.
 *
 * On iOS this is a UIKit surface: SwiftUI's `MagnificationGesture` and `RotationGesture`, composed or attached side
 * by side, stop responding for the rest of the view's life once one of them recognizes a gesture the other didn't,
 * while UIKit's recognizers reset when the last finger lifts, whatever their siblings did. Compose's
 * `detectTransformGestures` reports the three as one stream, so this loop keeps UIKit's semantics instead: each
 * recognizer begins on its own once its own motion passes the touch slop, reports its own cumulative value, and all
 * three reset when the last finger lifts.
 *
 * Each callback reports one recognizer's cumulative value since its gesture began: live while the fingers move, final
 * when they lift, and [Phase.Cancelled] when the system takes the touches (the pointer stream is cancelled), where the
 * gesture must leave nothing behind. The drag only follows one finger (UIKit's `maximumNumberOfTouches = 1`): a
 * second finger landing before it has begun fails it until every finger lifts, so a two-finger gesture moves the
 * video through the pinch and turn alone; one that lands after it has begun is ignored by it.
 *
 * [onDrag]: the drag's translation in the surface's own dp. [onPinch]: the pinch's scale factor, 1 at its start.
 * [onRotate]: the turn in radians, clockwise positive — the sense a rotation draws in the y-down screen space.
 * [onTouchDown]: the first finger landing, before any of the three has recognized anything: where a gesture that has
 * to know about every finger it saw starts counting. [onTouchesUp]: the last finger lifting, or the system taking the
 * last touch: with the three's own ends, where such a gesture knows it is over.
 */
@Composable
fun CropGestureSurface(
    onDrag: (CropGestureSurface.Phase<CGSize>) -> Unit,
    onPinch: (CropGestureSurface.Phase<CGFloat>) -> Unit,
    onRotate: (CropGestureSurface.Phase<Double>) -> Unit,
    modifier: Modifier = Modifier,
    onTouchDown: () -> Unit = {},
    onTouchesUp: () -> Unit = {},
) {
    // The latest closures, so each report reaches the ones of the current composition: they capture the stage's
    // geometry as of that composition.
    val drag by rememberUpdatedState(onDrag)
    val pinch by rememberUpdatedState(onPinch)
    val rotate by rememberUpdatedState(onRotate)
    val touchDown by rememberUpdatedState(onTouchDown)
    val touchesUp by rememberUpdatedState(onTouchesUp)
    Box(
        modifier.pointerInput(Unit) {
            awaitEachGesture {
                val first = awaitFirstDown(requireUnconsumed = false)
                touchDown()
                val slop = viewConfiguration.touchSlop
                val recognizers = CropGestureRecognizers(first.id, first.position, slop, density)
                var finished = false
                try {
                    while (true) {
                        val event = awaitPointerEvent()
                        for (report in recognizers.update(event.changes)) {
                            when (report) {
                                is CropGestureReport.Drag -> drag(report.phase)
                                is CropGestureReport.Pinch -> pinch(report.phase)
                                is CropGestureReport.Rotate -> rotate(report.phase)
                            }
                        }
                        if (event.changes.none { it.pressed }) break
                    }
                    finished = true
                } finally {
                    if (!finished) {
                        // The system took the touches: every recognizer that had begun is cancelled.
                        if (recognizers.isDragging) drag(CropGestureSurface.Phase.Cancelled)
                        if (recognizers.isPinching) pinch(CropGestureSurface.Phase.Cancelled)
                        if (recognizers.isRotating) rotate(CropGestureSurface.Phase.Cancelled)
                    }
                    touchesUp()
                }
            }
        },
    )
}

/** [CropGestureSurface]'s nested types (docs/PORTING.md §5). */
object CropGestureSurface {
    /** One recognizer's report: its value while the fingers move, its final value, or that the system took it. */
    sealed class Phase<out Value> {
        data class Changed<Value>(val value: Value) : Phase<Value>()

        data class Ended<Value>(val value: Value) : Phase<Value>()

        data object Cancelled : Phase<Nothing>()
    }
}

/** What [CropGestureRecognizers.update] reports, by recognizer. */
private sealed class CropGestureReport {
    data class Drag(val phase: CropGestureSurface.Phase<CGSize>) : CropGestureReport()

    data class Pinch(val phase: CropGestureSurface.Phase<CGFloat>) : CropGestureReport()

    data class Rotate(val phase: CropGestureSurface.Phase<Double>) : CropGestureReport()
}

/**
 * The three recognizers of one gesture, from its first finger down to its last one up. Positions are the surface's
 * local pixels; the drag reports dp.
 */
private class CropGestureRecognizers(
    private val dragPointer: PointerId,
    private val dragStart: Offset,
    private val slop: Float,
    private val density: Float,
) {
    var isDragging = false
        private set
    var isPinching = false
        private set
    var isRotating = false
        private set

    /** A second finger landed before the drag began, or the drag's finger lifted: no drag until every finger is up. */
    private var dragDone = false
    private var dragPosition = dragStart

    /** The two fingers the pinch and the turn follow, the first two down, once both are. */
    private var pair: Pair<PointerId, PointerId>? = null
    private var pairDone = false
    private val positions = mutableMapOf(dragPointer to dragStart)
    private var initialSpan = 0f
    private var lastAngle = 0.0
    private var rotation = 0.0
    private var scale = 1.0

    fun update(changes: List<PointerInputChange>): List<CropGestureReport> {
        val reports = mutableListOf<CropGestureReport>()
        for (change in changes) {
            if (change.pressed) positions[change.id] = change.position
        }
        val down = changes.filter { it.pressed && !it.previousPressed }
        for (change in down) {
            if (change.id == dragPointer) continue
            if (!isDragging) dragDone = true
            if (pair == null && !pairDone) {
                val other = positions.keys.firstOrNull { it != change.id && positions.containsKey(it) }
                if (other != null) {
                    pair = other to change.id
                    val a = positions.getValue(other)
                    initialSpan = (change.position - a).getDistance()
                    lastAngle = angle(a, change.position)
                }
            }
        }
        updateDrag(changes, reports)
        updatePair(changes, reports)
        for (change in changes) {
            if (!change.pressed) positions.remove(change.id)
        }
        return reports
    }

    private fun updateDrag(
        changes: List<PointerInputChange>,
        reports: MutableList<CropGestureReport>,
    ) {
        if (dragDone && !isDragging) return
        val change = changes.firstOrNull { it.id == dragPointer } ?: return
        if (change.pressed) dragPosition = change.position
        val moved = dragPosition - dragStart
        val translation = CGSize((moved.x / density).toDouble(), (moved.y / density).toDouble())
        if (!change.pressed) {
            if (isDragging) reports += CropGestureReport.Drag(CropGestureSurface.Phase.Ended(translation))
            isDragging = false
            dragDone = true
            return
        }
        if (!isDragging) {
            if (dragDone || moved.getDistance() < slop) return
            isDragging = true
            reports += CropGestureReport.Drag(CropGestureSurface.Phase.Changed(translation))
        } else if (change.position != change.previousPosition) {
            reports += CropGestureReport.Drag(CropGestureSurface.Phase.Changed(translation))
        }
    }

    private fun updatePair(
        changes: List<PointerInputChange>,
        reports: MutableList<CropGestureReport>,
    ) {
        val (firstId, secondId) = pair ?: return
        val lifted = changes.any { (it.id == firstId || it.id == secondId) && !it.pressed }
        if (lifted) {
            if (isPinching) reports += CropGestureReport.Pinch(CropGestureSurface.Phase.Ended(scale))
            if (isRotating) reports += CropGestureReport.Rotate(CropGestureSurface.Phase.Ended(rotation))
            isPinching = false
            isRotating = false
            pair = null
            pairDone = true
            return
        }
        val a = positions[firstId] ?: return
        val b = positions[secondId] ?: return
        val moved = changes.any { (it.id == firstId || it.id == secondId) && it.position != it.previousPosition }
        if (!moved) return
        val span = (b - a).getDistance()
        val current = angle(a, b)
        var delta = current - lastAngle
        if (delta > PI) delta -= 2 * PI
        if (delta < -PI) delta += 2 * PI
        rotation += delta
        lastAngle = current
        if (initialSpan > 0) scale = (span / initialSpan).toDouble()
        // Each begins on its own motion, as Compose's transform detector measures it: the change of the fingers'
        // distance from their centroid for the pinch, the arc they've swept for the turn.
        if (!isPinching && initialSpan > 0 && abs(span - initialSpan) / 2 >= slop) isPinching = true
        if (!isRotating && abs(rotation) * span / 2 >= slop) isRotating = true
        if (isPinching) reports += CropGestureReport.Pinch(CropGestureSurface.Phase.Changed(scale))
        if (isRotating) reports += CropGestureReport.Rotate(CropGestureSurface.Phase.Changed(rotation))
    }

    /** The direction from `a` to `b`, clockwise positive in the y-down space. */
    private fun angle(a: Offset, b: Offset): Double = atan2((b.y - a.y).toDouble(), (b.x - a.x).toDouble())
}
