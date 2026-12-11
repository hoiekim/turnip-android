package com.hoiekim.turnip.designsystem

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * The system top bar's geometry, for the screens that draw their own top controls instead of showing a bar
 * (Processing, Camera, the clip editor). Every screen's header has to read as the same band — the editor flies open
 * from the clip list's titled bar and its chevron and title cross-fade over the list's, so a row that sits lower or
 * further in than the bar's items visibly jumps at the cut.
 *
 * On iOS these are the inline navigation bar's measured numbers. Android's bar is Material 3's small top app bar:
 * a 64 dp band below the status bar with its items centered in it, and 48 dp icon buttons inset 4 dp from the
 * screen's edges, which puts the leading glyph's center 28 dp in. A [ScrimIconButton] (a 48 dp box) laid out with
 * these lands exactly there.
 */
object ScreenHeaderMetrics {
    /** The height of the bar's whole band below the status bar. */
    val barHeight: Dp = 64.dp

    /** The row the bar's items are centered in, at the top of the band: the whole band, in Material's bar. */
    val itemRowHeight: Dp = 64.dp

    /** The inset from the screen's side edges that puts a 48 dp control's glyph where the bar's own leading glyph sits. */
    val horizontalInset: Dp = 4.dp

    /**
     * How far above the top safe-area inset the bar's band begins. iOS corrects for a status bar shorter than the
     * safe area on some devices before iOS 26; Android lays a bar out from the status bar's inset itself, so none.
     */
    val topOverhang: Dp = 0.dp
}

/**
 * A bar-less screen's own header row, laid out exactly where the system top bar would lay its items: [content] fills
 * a row of [ScreenHeaderMetrics.itemRowHeight] inset by [ScreenHeaderMetrics.horizontalInset], and the view as a
 * whole occupies the bar's full band, so content stacked below it starts where it would under a real bar. Lay it out
 * from the top of the safe area (below the status bar).
 */
@Composable
fun ScreenHeaderBand(modifier: Modifier = Modifier, content: @Composable RowScope.() -> Unit) {
    Row(
        modifier = modifier
            .padding(bottom = ScreenHeaderMetrics.barHeight - ScreenHeaderMetrics.itemRowHeight)
            .screenHeaderItemPlacement(),
        verticalAlignment = Alignment.CenterVertically,
        content = content,
    )
}

/**
 * Places a bar-less screen's own corner control(s) where the system top bar's items sit — for a control overlaid at a
 * top corner of the screen rather than stacked as a row ([ScreenHeaderBand] is the full-width row). Applied to a view
 * aligned to the top of the safe area. [hangsFromStatusBar] is iOS's pre-26 bar placement
 * ([ScreenHeaderMetrics.topOverhang]); `false` keeps the row at the safe-area top instead, for controls that share a
 * row with content laid out from there rather than with a bar.
 */
fun Modifier.screenHeaderItemPlacement(hangsFromStatusBar: Boolean = true): Modifier =
    offset(y = if (hangsFromStatusBar) -ScreenHeaderMetrics.topOverhang else 0.dp)
        .padding(horizontal = ScreenHeaderMetrics.horizontalInset)
        .height(ScreenHeaderMetrics.itemRowHeight)
        .wrapContentHeight(Alignment.CenterVertically)
