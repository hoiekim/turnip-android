package com.hoiekim.turnip.app

import com.hoiekim.turnip.contribution.TrickVocabulary
import com.hoiekim.turnip.designsystem.GalleryGrid
import com.hoiekim.turnip.foundation.CGRect
import com.hoiekim.turnip.foundation.CGSize
import com.hoiekim.turnip.profile.ClipLibrary
import com.hoiekim.turnip.profile.LibrarySave
import com.hoiekim.turnip.trickdetection.TrickWindow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.Instant
import java.util.UUID

/**
 * The root screen's layout decisions, each a pure function of one input: the page the app opens on, whether the safe
 * area holds a vertical bar and on which side, and how many columns the gallery lays out across a width.
 */
class RootNavigationTests {
    // Landing page

    /** An in-memory library: nothing read from or written to disk. */
    private fun makeLibrary(): ClipLibrary =
        ClipLibrary(fileURL = null, vocabulary = { TrickVocabulary.seed }, announce = { })

    @Test
    fun testOpensOnTheGalleryBeforeAnyClipIsSaved() {
        assertEquals(MainTab.home, MainTab.landing(makeLibrary()))
    }

    @Test
    fun testOpensOnTheProfileOnceAClipIsSaved() {
        val library = makeLibrary()
        val clip = LibrarySave.Clip(
            id = UUID.randomUUID(),
            window = TrickWindow(startTime = 4.0, endTime = 5.5),
            exportAssetID = "export-1",
            names = emptyList(),
            isMe = true,
            isAutoDetected = true,
            proposal = null,
        )
        library.record(
            LibrarySave(sourceAssetID = "source-1", sourceDuration = 30.0, clips = listOf(clip)),
            sourceRecordedAt = Instant.now(),
        )
        assertEquals(MainTab.profile, MainTab.landing(library))
    }

    // Vertical bar

    @Test
    fun testNoSideInsetsIsNoVerticalBar() {
        assertNull(VerticalBar(safeAreaInsets = EdgeInsets(top = 59.0, leading = 0.0, bottom = 34.0, trailing = 0.0)))
    }

    @Test
    fun testEqualSideInsetsAreAMarginNotAVerticalBar() {
        assertNull(VerticalBar(safeAreaInsets = EdgeInsets(top = 0.0, leading = 59.0, bottom = 21.0, trailing = 59.0)))
    }

    @Test
    fun testANarrowOneSidedInsetIsNotAVerticalBar() {
        assertNull(VerticalBar(safeAreaInsets = EdgeInsets(top = 20.0, leading = 0.0, bottom = 20.0, trailing = 20.0)))
    }

    /** [VerticalBar.minimumWidth] is the line: an inset that much wider than the other side's is a bar. */
    @Test
    fun testAnInsetExactlyTheMinimumWidthWiderIsAVerticalBar() {
        val trailing = VerticalBar(safeAreaInsets = EdgeInsets(top = 20.0, leading = 0.0, bottom = 20.0, trailing = 44.0))
        assertEquals(VerticalBar(HorizontalEdge.trailing, 44.0), trailing)
        assertNull(VerticalBar(safeAreaInsets = EdgeInsets(top = 20.0, leading = 0.0, bottom = 20.0, trailing = 43.0)))

        val leading = VerticalBar(safeAreaInsets = EdgeInsets(top = 20.0, leading = 44.0, bottom = 20.0, trailing = 0.0))
        assertEquals(VerticalBar(HorizontalEdge.leading, 44.0), leading)
        assertNull(VerticalBar(safeAreaInsets = EdgeInsets(top = 20.0, leading = 43.0, bottom = 20.0, trailing = 0.0)))
    }

    @Test
    fun testAWideTrailingInsetIsATrailingVerticalBar() {
        val bar = VerticalBar(safeAreaInsets = EdgeInsets(top = 20.0, leading = 0.0, bottom = 20.0, trailing = 84.0))
        assertEquals(VerticalBar(HorizontalEdge.trailing, 84.0), bar)
    }

    @Test
    fun testAWideLeadingInsetIsALeadingVerticalBar() {
        val bar = VerticalBar(safeAreaInsets = EdgeInsets(top = 20.0, leading = 84.0, bottom = 20.0, trailing = 0.0))
        assertEquals(VerticalBar(HorizontalEdge.leading, 84.0), bar)
    }

    /** The bar is the whole inset on its side, not the difference from the other side. */
    @Test
    fun testTheBarIsAsWideAsItsWholeInset() {
        val bar = VerticalBar(safeAreaInsets = EdgeInsets(top = 20.0, leading = 20.0, bottom = 20.0, trailing = 84.0))
        assertEquals(VerticalBar(HorizontalEdge.trailing, 84.0), bar)
    }

    // Where the column's controls start

    /** The iOS outer display's column, as measured in the iOS 27.2 simulator. */
    private val column = CGSize(84.0, 678.0)

    /** Nothing reserved over the column: the spacing alone. */
    @Test
    fun testNoOcclusionLeavesOnlyTheSpacing() {
        assertEquals(VerticalBar.statusBarSpacing, VerticalBar.controlsTop(below = emptyList(), columnSize = column), 0.0)
    }

    /** The status UI's 174 pt region down the column, with the camera cutout inside it. */
    @Test
    fun testTheControlsStartUnderTheStatusRegion() {
        val status = CGRect(0.0, 0.0, 84.0, 174.0)
        val cutout = CGRect(17.67, 29.33, 37.0, 37.0)
        assertEquals(
            174 + VerticalBar.statusBarSpacing,
            VerticalBar.controlsTop(below = listOf(cutout, status), columnSize = column),
            0.0,
        )
    }

    /** The status UI grows while it shows more, and the controls follow. */
    @Test
    fun testAGrownStatusRegionMovesTheControlsDown() {
        val grown = CGRect(0.0, 0.0, 84.0, 260.0)
        assertEquals(
            260 + VerticalBar.statusBarSpacing,
            VerticalBar.controlsTop(below = listOf(grown), columnSize = column),
            0.0,
        )
    }

    /** A region starting within the spacing under the status UI joins it; one further down leaves room above it. */
    @Test
    fun testOnlyRegionsChainedDownFromTheTopCount() {
        val status = CGRect(0.0, 0.0, 84.0, 124.0)
        val touching = CGRect(0.0, 130.0, 84.0, 20.0)
        assertEquals(
            150 + VerticalBar.statusBarSpacing,
            VerticalBar.controlsTop(below = listOf(status, touching), columnSize = column),
            0.0,
        )
        val apart = CGRect(0.0, 400.0, 84.0, 20.0)
        assertEquals(
            124 + VerticalBar.statusBarSpacing,
            VerticalBar.controlsTop(below = listOf(status, apart), columnSize = column),
            0.0,
        )
    }

    /** A region covering the column is no head of it: the controls stop half the column down, on screen. */
    @Test
    fun testARegionCoveringTheColumnIsBoundedToHalfOfIt() {
        val whole = CGRect(0.0, 0.0, 84.0, 678.0)
        assertEquals(339.0, VerticalBar.controlsTop(below = listOf(whole), columnSize = column), 0.0)
    }

    /** A camera cutout over the pages, beside the column. */
    @Test
    fun testARegionBesideTheColumnIsIgnored() {
        val beside = CGRect(-190.0, 0.0, 58.0, 60.0)
        assertEquals(
            VerticalBar.statusBarSpacing,
            VerticalBar.controlsTop(below = listOf(beside), columnSize = column),
            0.0,
        )
    }

    // The status UI's corner block

    /** iPhone Duo's inner display held upright, as measured in the iOS 27.2 simulator. */
    @Test
    fun testABlockInTheTopTrailingCornerIsTheStatusCorner() {
        val block = CGRect(525.0, 0.0, 144.0, 82.0)
        val corner = StatusCorner(occlusions = listOf(block), windowSize = CGSize(669.0, 951.0), safeAreaTop = 82.0)
        assertEquals(144.0, corner!!.width, 0.0)
    }

    /** Every phone's status bar: a strip spanning the window, above the safe area. */
    @Test
    fun testAStatusBarStripIsNoCorner() {
        val strip = CGRect(0.0, 0.0, 402.0, 54.0)
        assertNull(StatusCorner(occlusions = listOf(strip), windowSize = CGSize(402.0, 874.0), safeAreaTop = 62.0))
    }

    /** A phone without a sensor housing: the strip reaches the safe area, but spans the window. */
    @Test
    fun testAStripReachingTheSafeAreaIsStillNoCorner() {
        val strip = CGRect(0.0, 0.0, 375.0, 20.0)
        assertNull(StatusCorner(occlusions = listOf(strip), windowSize = CGSize(375.0, 667.0), safeAreaTop = 20.0))
    }

    /** A block too wide to leave the row room beside it is no corner: the bar keeps its items. */
    @Test
    fun testABlockWiderThanHalfTheWindowIsNoCorner() {
        val block = CGRect(300.0, 0.0, 369.0, 82.0)
        assertNull(StatusCorner(occlusions = listOf(block), windowSize = CGSize(669.0, 951.0), safeAreaTop = 82.0))
    }

    /** A camera cutout in the middle of the top edge leaves the bar's trailing items alone. */
    @Test
    fun testARegionAwayFromTheTrailingEdgeIsNoCorner() {
        val cutout = CGRect(300.0, 0.0, 69.0, 82.0)
        assertNull(StatusCorner(occlusions = listOf(cutout), windowSize = CGSize(669.0, 951.0), safeAreaTop = 82.0))
    }

    /** A region in the corner that stops short of the safe area leaves the bar's items clear of it. */
    @Test
    fun testABlockAboveTheSafeAreaIsNoCorner() {
        val block = CGRect(525.0, 0.0, 144.0, 40.0)
        assertNull(StatusCorner(occlusions = listOf(block), windowSize = CGSize(669.0, 951.0), safeAreaTop = 82.0))
    }

    /** A region at the trailing edge that starts below the top isn't the status UI's block. */
    @Test
    fun testABlockBelowTheTopEdgeIsNoCorner() {
        val block = CGRect(525.0, 20.0, 144.0, 82.0)
        assertNull(StatusCorner(occlusions = listOf(block), windowSize = CGSize(669.0, 951.0), safeAreaTop = 82.0))
    }

    /** A region wholly past the trailing edge covers nothing in the window. */
    @Test
    fun testABlockPastTheTrailingEdgeIsNoCorner() {
        val block = CGRect(669.0, 0.0, 144.0, 82.0)
        assertNull(StatusCorner(occlusions = listOf(block), windowSize = CGSize(669.0, 951.0), safeAreaTop = 82.0))
    }

    /** A grown block keeps reaching the safe area, and the controls move further in with it. */
    @Test
    fun testAWiderBlockMovesTheControlsIn() {
        val block = CGRect(469.0, 0.0, 200.0, 82.0)
        val corner = StatusCorner(occlusions = listOf(block), windowSize = CGSize(669.0, 951.0), safeAreaTop = 82.0)
        assertEquals(200.0, corner!!.width, 0.0)
    }

    // Gallery columns

    @Test
    fun testEveryPhoneHeldUprightKeepsThreeColumns() {
        for (width in listOf(320.0, 375.0, 393.0, 402.0, 430.0, 440.0)) {
            assertEquals("at $width dp", 3, GalleryGrid.columnCount(width))
        }
    }

    /** Beside a vertical bar the grid is narrower than any phone's, and still three columns. */
    @Test
    fun testANarrowGridKeepsThreeColumns() {
        assertEquals(3, GalleryGrid.columnCount(374.0))
        assertEquals(3, GalleryGrid.columnCount(0.0))
    }

    @Test
    fun testWiderGridsGainColumnsUpToSix() {
        assertEquals(3, GalleryGrid.columnCount(517.0))
        assertEquals(4, GalleryGrid.columnCount(518.0))
        assertEquals(4, GalleryGrid.columnCount(647.0))
        assertEquals(5, GalleryGrid.columnCount(648.0))
        assertEquals(5, GalleryGrid.columnCount(777.0))
        assertEquals(6, GalleryGrid.columnCount(778.0))
    }

    @Test
    fun testAVeryWideGridStopsAtSixColumns() {
        assertEquals(6, GalleryGrid.columnCount(1_366.0))
    }
}
