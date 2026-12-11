package com.hoiekim.turnip.clipeditor

import com.hoiekim.turnip.foundation.CGFloat
import com.hoiekim.turnip.foundation.CGRect
import com.hoiekim.turnip.foundation.CGSize

/**
 * The trim window's frame on the editor's timeline (`docs/UIUX.md` § "Clip Detail / Editor"): a rounded band around
 * the clip's span with a thick cap at each end for the handle, open in the middle so the track shows through. Drawn
 * as a path rather than a stretched image so it tints with the accent color, scales with the window continuously,
 * and stays crisp at any display scale.
 *
 * Filled even-odd: the inner rounded rect is a second subpath, and even-odd filling leaves it empty.
 *
 * The shape's geometry; the drawing (a Compose `Shape`) is the UI port's and goes beside this object.
 */
object TrimWindowFrameShape {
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
}

/** The glyph inside a handle cap: a filled triangle whose tip points away from the clip. */
object TrimHandleGlyphShape {
    enum class Direction {
        leading,
        trailing,
    }
}

/**
 * The playhead: a white pill taller than the window frame, drawn over it, so the current frame stays readable while
 * it crosses the frame's bars. Its size; the composable is the UI port's.
 */
object TrimPlayheadView {
    val size = CGSize(6.0, 36.0)
}
