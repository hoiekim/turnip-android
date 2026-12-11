package com.hoiekim.turnip.clipeditor

import com.hoiekim.turnip.foundation.CGFloat
import kotlin.math.max

/**
 * `ClipEditorView`'s static members (docs/PORTING.md §5): the layout rules its tests call. The composable itself is
 * the UI port's; it goes beside this object in this file.
 */
object ClipEditorView {
    /**
     * How far the controls reach into the bottom safe area: the trim timeline's time labels sit just clear of the
     * home indicator rather than a whole inset above it.
     */
    private const val bottomInsetOverlap: CGFloat = 12.0

    /** The least room under the controls, for a screen with little or no bottom inset. */
    private const val minimumBottomPadding: CGFloat = 8.0

    /**
     * The room under the controls, measured from the bottom of the screen, given the screen's bottom safe-area
     * inset.
     */
    fun controlsBottomPadding(safeAreaBottom: CGFloat): CGFloat =
        max(safeAreaBottom - bottomInsetOverlap, minimumBottomPadding)
}
