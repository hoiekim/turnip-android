package com.hoiekim.turnip.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.exclude
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.hoiekim.turnip.designsystem.frameInWindow
import com.hoiekim.turnip.designsystem.screenHeaderItemPlacement
import com.hoiekim.turnip.foundation.CGFloat
import com.hoiekim.turnip.foundation.CGPoint
import com.hoiekim.turnip.foundation.CGRect
import com.hoiekim.turnip.foundation.CGSize
import java.util.UUID
import kotlin.math.max
import kotlin.math.min

/** SwiftUI's `HorizontalEdge`. */
enum class HorizontalEdge { leading, trailing }

/** SwiftUI's `EdgeInsets`, in dp, the sides named by reading direction. */
data class EdgeInsets(
    val top: CGFloat = 0.0,
    val leading: CGFloat = 0.0,
    val bottom: CGFloat = 0.0,
    val trailing: CGFloat = 0.0,
)

/**
 * A system bar along one side of the screen that holds the status bar and the app's own top controls. On iOS it is
 * iPhone Duo's vertical bar, which reaches an app as a safe-area inset on one side only. On Android the same shape is
 * a system bar inset on one side, as a phone's three-button navigation bar is in landscape, which Android 16 can put a
 * portrait-locked app in on a large screen; an upright phone has no side inset, so this is nil there.
 *
 * Turnip's tab bar and Home's filter and settings controls are its own views, so `RootTabView` lays them out in the
 * column itself, stacked as the system stacks its own column — the status bar at the top, the page's own controls
 * under it, the tab bar at the foot — and keeps the pager to the safe area beside it.
 */
data class VerticalBar(val edge: HorizontalEdge, val width: CGFloat) {
    companion object {
        /**
         * The narrowest side inset read as the vertical bar. A side inset that only rounds a corner or keeps clear of a
         * camera is a few points; the bar's is 84.
         */
        const val minimumWidth: CGFloat = 44.0

        /** The gap between the status UI's reserved region and the first control under it. */
        const val statusBarSpacing: CGFloat = 16.0

        /**
         * How much further down the column a screen that runs the camera starts its controls: the system's
         * camera-in-use indicator heads the column while the camera is on, and the status glyphs move down under it.
         */
        const val cameraIndicatorClearance: CGFloat = 32.0

        /**
         * The furthest down a column its controls start, as a share of its height. Regions reaching past this read as
         * covering the column rather than heading it, so the controls stop here, still on screen and clear of the tab
         * bar at the column's foot.
         */
        const val controlsTopMaximumShare: CGFloat = 1.0 / 2.0

        /**
         * The vertical bar the safe area reports, or nil without one: the side whose inset is at least [minimumWidth]
         * wider than the other's. Insets that match on both sides are a margin, not a bar, and the two sides are read
         * independently, never as one value doubled.
         */
        operator fun invoke(safeAreaInsets: EdgeInsets): VerticalBar? {
            val difference = safeAreaInsets.trailing - safeAreaInsets.leading
            return when {
                difference >= minimumWidth -> VerticalBar(HorizontalEdge.trailing, safeAreaInsets.trailing)
                -difference >= minimumWidth -> VerticalBar(HorizontalEdge.leading, safeAreaInsets.leading)
                else -> null
            }
        }

        /**
         * How far down a column [columnSize] big its controls start: [statusBarSpacing] under the occlusions that reach
         * down from its top, given in the column's own coordinate space, and never past [controlsTopMaximumShare] of
         * it. A region starting further down than the spacing under the ones above it leaves the controls room above
         * it, so it's no part of the top.
         */
        fun controlsTop(below: List<CGRect>, columnSize: CGSize): CGFloat {
            val crossing = below
                .filter { !it.isEmpty && it.minX < columnSize.width && it.maxX > 0 }
                .sortedBy { it.minY }
            var covered = 0.0
            for (region in crossing) {
                if (region.minY < covered + statusBarSpacing) covered = max(covered, region.maxY)
            }
            return min(covered + statusBarSpacing, columnSize.height * controlsTopMaximumShare)
        }
    }
}

/**
 * The status UI as a block in the top trailing corner reaching down to the top of the safe area, beside the root
 * pages' bar items rather than above them: iPhone Duo's inner display held upright. Every phone that reports its status
 * bar as a strip spanning the window above the safe area — every Android phone — has none. In this shape `RootTabView`
 * lays the root pages' top controls out itself, outside the pager, and the Profile's pushed screens put their trailing
 * items in a row of their own under the bar ([StatusCornerRow]).
 */
data class StatusCorner(val width: CGFloat) {
    companion object {
        /** The widest share of the window read as the block. */
        const val maximumShare: CGFloat = 1.0 / 2.0

        /**
         * The block among the occlusions given in the window's coordinate space, or nil without one: a region inside
         * the window touching its top and trailing edges, no wider than [maximumShare] of it, and reaching down to
         * [safeAreaTop].
         */
        operator fun invoke(occlusions: List<CGRect>, windowSize: CGSize, safeAreaTop: CGFloat): StatusCorner? {
            val tolerance = 0.5
            val blocks = occlusions.filter {
                !it.isEmpty && it.minY <= tolerance && it.minX < windowSize.width &&
                    it.maxX >= windowSize.width - tolerance &&
                    it.width <= windowSize.width * maximumShare && it.maxY >= safeAreaTop - tolerance
            }
            val leadingEdge = blocks.minOfOrNull { it.minX } ?: return null
            return StatusCorner(windowSize.width - leadingEdge)
        }
    }
}

/**
 * Whether the root pages' tab bar sits in the vertical bar beside the pager rather than over the page: a page reads it
 * to leave out the room it would keep clear for the floating tab bar.
 */
val LocalRootControlsInVerticalBar = compositionLocalOf { false }

/**
 * Whether `RootTabView` draws the root pages' top controls, Home's filter and the settings gear, itself, outside the
 * pager: down the vertical bar, or beside the status UI's corner block. A page reads it to leave its own out.
 */
val LocalRootTopControlsOutsidePages = compositionLocalOf { false }

/**
 * The vertical bar a screen past the root lays its top controls down, or nil anywhere else. Provided where the bar is
 * measured: by `RootTabView` for the pages and the camera, and by the expansion containers for the screens they
 * present ([MeasuresVerticalBar]).
 */
val LocalVerticalBar = compositionLocalOf<VerticalBar?> { null }

/**
 * The regions the system reserves over the window for what covers it, in dp in the window's coordinate space: the
 * status bar's strip and the display cutout's bounding rectangles (iOS's `reservedRegions(kind: .occlusion)`).
 */
@Composable
internal fun rememberWindowOcclusions(): List<CGRect> {
    val view = LocalView.current
    val density = LocalDensity.current
    val statusBarTop = WindowInsets.statusBars.getTop(density)
    val width = view.rootView.width
    val cutouts = view.rootWindowInsets?.displayCutout?.boundingRects.orEmpty()
    return remember(statusBarTop, width, cutouts) {
        val scale = density.density.toDouble()
        val strip = CGRect(0.0, 0.0, width / scale, statusBarTop / scale)
        listOf(strip) + cutouts.map {
            CGRect(it.left / scale, it.top / scale, it.width() / scale, it.height() / scale)
        }
    }
}

/** The safe area's insets at this point of the window, in dp, the keyboard's left out: it is never at a side. */
@Composable
internal fun rememberSafeAreaInsets(): EdgeInsets {
    val density = LocalDensity.current
    val direction = LocalLayoutDirection.current
    val insets = WindowInsets.safeDrawing.exclude(WindowInsets.ime)
    val left = insets.getLeft(density, direction).toDp(density)
    val right = insets.getRight(density, direction).toDp(density)
    return EdgeInsets(
        top = insets.getTop(density).toDp(density),
        leading = if (direction == LayoutDirection.Ltr) left else right,
        bottom = insets.getBottom(density).toDp(density),
        trailing = if (direction == LayoutDirection.Ltr) right else left,
    )
}

private fun Int.toDp(density: Density): CGFloat = this / density.density.toDouble()

/**
 * A screen's top controls laid down the vertical bar instead: stacked from under the status bar. Fills its container
 * and reaches past the safe area into the bar's side, so it goes over a screen whose own frame spans the window; only
 * the controls take touches.
 *
 * [extraTop] is room kept under [VerticalBar.controlsTop] before the first control: the camera's
 * [VerticalBar.cameraIndicatorClearance], none elsewhere.
 */
@Composable
fun VerticalBarColumn(bar: VerticalBar, extraTop: CGFloat = 0.0, content: @Composable ColumnScope.() -> Unit) {
    val density = LocalDensity.current
    val occlusions = rememberWindowOcclusions()
    var origin by remember { mutableStateOf(CGPoint.zero) }
    Box(
        Modifier.fillMaxSize(),
        contentAlignment = if (bar.edge == HorizontalEdge.leading) Alignment.TopStart else Alignment.TopEnd,
    ) {
        BoxWithConstraints(
            Modifier
                .width(bar.width.dp)
                .onGloballyPositioned { origin = it.frameInWindow(density).origin },
        ) {
            val columnSize = CGSize(maxWidth.value.toDouble(), maxHeight.value.toDouble())
            val local = occlusions.map { it.offsetBy(-origin.x, -origin.y) }
            val top = VerticalBar.controlsTop(below = local, columnSize = columnSize) + extraTop
            Column(
                Modifier
                    .fillMaxWidth()
                    .wrapContentSize(Alignment.TopCenter)
                    .padding(top = top.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                content = content,
            )
        }
    }
}

/**
 * Where a screen pushed from the Profile hands its top controls, for `RootTabView` to lay down the vertical bar. The
 * root draws them for whichever screen still up appeared last, and the screen hands its controls over again whenever
 * they change. Every screen up holds its controls here, not only the last: a screen that appears and disappears again
 * with no appearance of the one above it, as the one under a cancelled swipe back does, hands the column back to that
 * one.
 */
class VerticalBarSlot {
    var controls: (@Composable () -> Unit)? by mutableStateOf(null)
        private set

    /** The screens up, each with its controls, in the order they appeared. */
    private val holders = mutableListOf<Pair<UUID, @Composable () -> Unit>>()

    /** The screen whose controls the column draws: the last of those up to appear. */
    val owner: UUID? get() = holders.lastOrNull()?.first

    /** [owner]'s controls take the column: the screen has just appeared. */
    fun show(controls: @Composable () -> Unit, owner: UUID) {
        holders.removeAll { it.first == owner }
        holders.add(owner to controls)
        this.controls = controls
    }

    /**
     * [owner]'s controls changed: redrawn only while they hold the column, so a screen still under a pushed one can't
     * take it back, and kept for when they hold it again.
     */
    fun update(controls: @Composable () -> Unit, owner: UUID) {
        val index = holders.indexOfFirst { it.first == owner }
        if (index < 0) return
        holders[index] = owner to controls
        if (index == holders.lastIndex) this.controls = controls
    }

    /** [owner] disappeared, and the screen that appeared last of those still up takes the column. */
    fun clear(owner: UUID) {
        val held = this.owner == owner
        holders.removeAll { it.first == owner }
        if (held) controls = holders.lastOrNull()?.second
    }
}

/**
 * The phone's shape as the screens the Profile pushes read it, written by `RootTabView`: the vertical bar and the
 * status UI's corner block, each nil outside its shape, and the slot they hand their top controls to for the bar's
 * column.
 */
class ProfileScreenShape {
    data class Value(val verticalBar: VerticalBar? = null, val statusCorner: StatusCorner? = null)

    var value by mutableStateOf(Value())
        private set

    /** Where the screen hands its top controls, which `RootTabView` lays down the vertical bar while there is one. */
    val controls = VerticalBarSlot()

    val verticalBar: VerticalBar? get() = value.verticalBar
    val statusCorner: StatusCorner? get() = value.statusCorner

    /** The shape changed, or the window was first measured. */
    fun update(newValue: Value) {
        if (newValue != value) value = newValue
    }
}

/**
 * SwiftUI's `.statusCornerRow(corner) { controls }`: with the status UI's corner block ([corner] set), a pushed
 * screen's trailing bar items in a row of the screen's own, directly under the bar and at its trailing edge. Nothing
 * without the block, where the items stay in the bar.
 */
@Composable
fun StatusCornerRow(
    corner: StatusCorner?,
    controls: @Composable RowScope.() -> Unit,
    content: @Composable () -> Unit,
) {
    Column(Modifier.fillMaxSize()) {
        if (corner != null) {
            Row(
                Modifier.fillMaxWidth().screenHeaderItemPlacement(hangsFromStatusBar = false),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Spacer(Modifier.weight(1f))
                controls()
            }
        }
        Box(Modifier.weight(1f)) { content() }
    }
}

/**
 * SwiftUI's `.measuresVerticalBar()`: hands [content] the vertical bar as [LocalVerticalBar], read from the safe area
 * around it, for a view whose own frame reaches past the safe area, as the expansion containers' do.
 */
@Composable
fun MeasuresVerticalBar(content: @Composable () -> Unit) {
    val bar = VerticalBar(safeAreaInsets = rememberSafeAreaInsets())
    CompositionLocalProvider(LocalVerticalBar provides bar, content = content)
}

/**
 * SwiftUI's `.verticalBarColumn(bar, extraTop:) { controls }`: with a vertical bar ([bar] set), lays a screen's top
 * controls down it over the screen, for a screen whose frame spans the window: the camera, and the screens the
 * expansion containers present. Nothing anywhere else, where the screen keeps them along its top edge itself.
 */
@Composable
fun VerticalBarColumnOverlay(
    bar: VerticalBar?,
    extraTop: CGFloat = 0.0,
    controls: @Composable ColumnScope.() -> Unit,
    content: @Composable () -> Unit,
) {
    Box(Modifier.fillMaxSize()) {
        content()
        if (bar != null) VerticalBarColumn(bar = bar, extraTop = extraTop, content = controls)
    }
}

/**
 * SwiftUI's `.verticalBarSlotControls(in:refreshingOn:_:)`: hands a screen the Profile pushed's top controls to
 * [slot], which `RootTabView` lays down the vertical bar while there is one. Handed over in every shape, so the bar
 * arriving while the screen is up finds them there. [key] is everything the controls show, and they are built from
 * it: a change hands them over again, built from the new value. Place it anywhere in the screen; it draws nothing.
 */
@Composable
fun <K> VerticalBarSlotControls(slot: VerticalBarSlot, key: K, controls: @Composable (K) -> Unit) {
    val owner = remember { UUID.randomUUID() }
    val latest by rememberUpdatedState(controls)
    DisposableEffect(slot) {
        slot.show({ latest(key) }, owner)
        onDispose { slot.clear(owner) }
    }
    var first by remember { mutableStateOf(true) }
    LaunchedEffect(key) {
        if (first) {
            first = false
        } else {
            slot.update({ latest(key) }, owner)
        }
    }
}

/** [VerticalBarSlotControls] for controls that show nothing that changes. */
@Composable
fun VerticalBarSlotControls(slot: VerticalBarSlot, controls: @Composable () -> Unit) {
    VerticalBarSlotControls(slot = slot, key = true) { _ -> controls() }
}
