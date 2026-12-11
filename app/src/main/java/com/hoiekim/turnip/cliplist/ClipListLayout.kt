package com.hoiekim.turnip.cliplist

import com.hoiekim.turnip.foundation.CGFloat
import kotlin.math.floor

/**
 * The Clip List grid's geometry (`ClipListView`'s `ClipListLayout`): two tiles across any phone held upright and
 * more across a wider screen, each a whole number of points (dp), the row always inside the grid's insets.
 */
object ClipListLayout {
    const val inset: CGFloat = 16.0
    const val spacing: CGFloat = 12.0

    /** Room for the caption under a row of tiles, as well as the gap. */
    const val rowSpacing: CGFloat = 16.0
    const val minimumTileSide: CGFloat = 160.0

    /** How many tiles fit across a grid [width] points wide. */
    fun columnCount(width: CGFloat): Int {
        val room = width - 2 * inset + spacing
        return maxOf(2, (room / (minimumTileSide + spacing)).toInt())
    }

    /** The side of each of [columns] tiles across [width], whole points. */
    fun tileSide(width: CGFloat, columns: Int): CGFloat {
        val room = width - 2 * inset - (columns - 1) * spacing
        return maxOf(floor(room / columns), 0.0)
    }
}
