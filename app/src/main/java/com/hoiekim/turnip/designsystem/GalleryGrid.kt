package com.hoiekim.turnip.designsystem

import androidx.compose.foundation.lazy.grid.GridCells
import com.hoiekim.turnip.foundation.CGFloat
import kotlin.math.floor

/**
 * The square-tile grid Home's gallery and a trick's clips on the Profile share: as many columns as fit tiles of at
 * least [minimumTileWidth], three to six, [spacing] apart. Each screen reads its own width (in dp) and asks for its
 * columns here, so a wider screen widens both grids the same way.
 */
object GalleryGrid {
    /** The gap between tiles, in dp, across and down (`Arrangement.spacedBy(GalleryGrid.spacing.dp)`). */
    const val spacing: CGFloat = 2.0

    /**
     * The narrowest a tile gets before the grid drops a column. A fourth column fits from 518 dp across, wider than
     * any phone held upright, so every one of them keeps the three columns it has always shown.
     */
    const val minimumTileWidth: CGFloat = 128.0
    val columnRange = 3..6

    /**
     * How many columns fit across [width]: as many tiles of at least [minimumTileWidth] as fit, never fewer than
     * three — the grid every phone has always shown, even where the tiles come out a little narrower — and never
     * more than six, so a wide screen shows bigger tiles rather than ever-smaller ones.
     */
    fun columnCount(width: CGFloat): Int {
        val fitting = floor((width + spacing) / (minimumTileWidth + spacing)).toInt()
        return minOf(maxOf(fitting, columnRange.first), columnRange.last)
    }

    /** [columnCount]'s columns for a `LazyVerticalGrid`; its arrangements space them by [spacing]. */
    fun columns(width: CGFloat): GridCells = GridCells.Fixed(columnCount(width))
}
