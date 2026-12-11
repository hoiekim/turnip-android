package com.hoiekim.turnip.clipeditor

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.hoiekim.turnip.foundation.CGFloat
import com.hoiekim.turnip.foundation.CGRect
import com.hoiekim.turnip.foundation.CGSize

/**
 * The trim window's frame on the editor's timeline (`docs/UIUX.md` § "Clip Detail / Editor"): a rounded band around
 * the clip's span with a thick cap at each end for the handle, open in the middle so the track shows through. Drawn
 * as a path rather than a stretched image so it tints with the accent color, scales with the window continuously,
 * and stays crisp at any display scale.
 *
 * Filled even-odd: the inner rounded rect is a second subpath, and even-odd filling leaves it empty. As a Compose
 * [Shape] (`Modifier.background(color, TrimWindowFrameShape)`), the outline carries the even-odd fill type itself.
 */
object TrimWindowFrameShape : Shape {
    /**
     * The width of each end cap. The caps sit outside the clip's own span, so the timeline's usable width is the
     * track minus one cap at either end.
     */
    const val capWidth: CGFloat = 12.0

    /** The thickness of the top and bottom bars. */
    const val barThickness: CGFloat = 4.0
    const val outerCornerRadius: CGFloat = 6.0
    const val innerCornerRadius: CGFloat = 2.0

    /**
     * The frame's open middle in `rect`, the subpath even-odd filling leaves empty (with [innerCornerRadius]
     * corners); `null` when the caps and bars fill the whole rect, which then draws as one rounded band.
     */
    fun innerRect(rect: CGRect): CGRect? {
        val inner = rect.insetBy(capWidth, barThickness)
        return if (inner.width > 0 && inner.height > 0) inner else null
    }

    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val scale = density.density
        val path = Path().apply {
            fillType = PathFillType.EvenOdd
            val outer = CornerRadius((outerCornerRadius * scale).toFloat())
            addRoundRect(RoundRect(0f, 0f, size.width, size.height, outer))
            // The geometry is in dp, so the caps and bars keep their widths at any density.
            val inner = innerRect(CGRect(0.0, 0.0, size.width / scale.toDouble(), size.height / scale.toDouble()))
            if (inner != null) {
                addRoundRect(
                    RoundRect(
                        (inner.minX * scale).toFloat(),
                        (inner.minY * scale).toFloat(),
                        (inner.maxX * scale).toFloat(),
                        (inner.maxY * scale).toFloat(),
                        CornerRadius((innerCornerRadius * scale).toFloat()),
                    ),
                )
            }
        }
        return Outline.Generic(path)
    }
}

/**
 * The glyph inside a handle cap: a filled triangle whose tip points away from the clip, so each cap reads as "pull
 * this way to widen." `TrimHandleGlyphShape(direction)` is the Compose [Shape], as Swift's
 * `TrimHandleGlyphShape(direction:)` is the SwiftUI one.
 */
object TrimHandleGlyphShape {
    enum class Direction {
        leading,
        trailing,
    }

    operator fun invoke(direction: Direction): Shape = object : Shape {
        override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline =
            Outline.Generic(path(direction, size))
    }

    /** The triangle in a `size` box: its base along one side, its tip at the middle of the other. */
    fun path(direction: Direction, size: Size): Path {
        val tipX = if (direction == Direction.leading) 0f else size.width
        val baseX = if (direction == Direction.leading) size.width else 0f
        return Path().apply {
            moveTo(baseX, 0f)
            lineTo(tipX, size.height / 2)
            lineTo(baseX, size.height)
            close()
        }
    }
}

/**
 * A handle cap's glyph, sized to the cap. The triangle's corners are softened by stroking its outline with round
 * joins in the same color as its fill.
 */
@Composable
fun TrimHandleGlyphView(direction: TrimHandleGlyphShape.Direction, modifier: Modifier = Modifier) {
    Canvas(
        modifier
            .padding((TrimHandleGlyphView.cornerSoftening / 2).dp)
            .size(TrimHandleGlyphView.size.width.dp, TrimHandleGlyphView.size.height.dp),
    ) {
        val path = TrimHandleGlyphShape.path(direction, size)
        drawPath(path, Color.White)
        drawPath(
            path,
            Color.White,
            style = Stroke(width = TrimHandleGlyphView.cornerSoftening.dp.toPx(), join = StrokeJoin.Round),
        )
    }
}

/** [TrimHandleGlyphView]'s statics. */
object TrimHandleGlyphView {
    val size = CGSize(4.0, 12.0)
    const val cornerSoftening: CGFloat = 2.0
}

/**
 * The playhead: a white pill taller than the window frame, drawn over it, so the current frame stays readable while
 * it crosses the frame's bars.
 */
@Composable
fun TrimPlayheadView(modifier: Modifier = Modifier) {
    Box(
        modifier
            .size(TrimPlayheadView.size.width.dp, TrimPlayheadView.size.height.dp)
            .background(Color.White, CircleShape)
            .border(0.5.dp, Color(0.5f, 0.5f, 0.5f), CircleShape),
    )
}

/** [TrimPlayheadView]'s size. */
object TrimPlayheadView {
    val size = CGSize(6.0, 36.0)
}
