package com.hoiekim.turnip.cliplist

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridItemInfo
import androidx.compose.foundation.lazy.grid.LazyGridLayoutInfo
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBackIos
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FilterAlt
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.FilterAlt
import androidx.compose.material.icons.outlined.VideoLibrary
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.hoiekim.turnip.app.LocalVerticalBar
import com.hoiekim.turnip.app.VerticalBarColumnOverlay
import com.hoiekim.turnip.contribution.ContributionOutbox
import com.hoiekim.turnip.contribution.ContributionPlan
import com.hoiekim.turnip.contribution.ContributionSheet
import com.hoiekim.turnip.contribution.FarmAccount
import com.hoiekim.turnip.contribution.VocabularyStore
import com.hoiekim.turnip.designsystem.AnimationCurve
import com.hoiekim.turnip.designsystem.ChipLine
import com.hoiekim.turnip.designsystem.ErrorAlert
import com.hoiekim.turnip.designsystem.PrimaryActionBar
import com.hoiekim.turnip.designsystem.SavingOverlay
import com.hoiekim.turnip.designsystem.ScreenHeaderBand
import com.hoiekim.turnip.designsystem.ScrimIconButton
import com.hoiekim.turnip.designsystem.ScrimIconGlyph
import com.hoiekim.turnip.designsystem.ScrimTextButton
import com.hoiekim.turnip.designsystem.StatusStateView
import com.hoiekim.turnip.designsystem.SurfaceMaterial
import com.hoiekim.turnip.designsystem.TurnipTheme
import com.hoiekim.turnip.designsystem.surfaceMaterial
import com.hoiekim.turnip.designsystem.weight
import com.hoiekim.turnip.foundation.AppEnvironment
import com.hoiekim.turnip.foundation.CGFloat
import com.hoiekim.turnip.foundation.TimeInterval
import com.hoiekim.turnip.media.AVURLAsset
import com.hoiekim.turnip.nameclips.NameClipsView
import com.hoiekim.turnip.pose.PoseFrameResult
import com.hoiekim.turnip.pose.PoseTrack
import com.hoiekim.turnip.trickmodel.WindowEmbeddings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.util.UUID
import kotlin.math.max
import kotlin.math.min

/**
 * Clip List (`docs/UIUX.md` § "Clip List"): where an analysis lands, where Processing's "Clip it" goes, and where a
 * camera take live inference fully covered lands. A grid with a tile per clip ([ClipCard]), each looping its window
 * with the framing it exports with, carrying the timeline of where it sits in the video, over its length and the
 * names it has been given as chips.
 *
 * Tapping a tile pushes Name Clips ([NameClipsView]) on that clip, which pages through the rest from there; the push
 * is this screen's own, sliding over the grid as a navigation push does, and system Back on Name Clips does what its
 * back chevron does. Both screens work on this screen's [ClipListViewModel], so a name, an edit, a clip added or
 * removed there is on the grid on the way back.
 *
 * "Save Clips" saves every clip, as Name Clips' does on its last clip. "Select" turns the grid into a selection, as
 * the gallery does: a tile tap marks or unmarks it, the back chevron and "+" stand down until "Cancel", and a bar
 * along the bottom deletes the marked clips together. With no clip, the screen offers "Analyze clips" ([analyze]) and
 * "Clip manually". The back chevron pops to Home ([popToRoot]); system Back does the same, or leaves a selection as
 * "Cancel" does while selecting.
 *
 * The filter button opens [ClipFilterSheet], which hides clips by detection's confidence and by the colour of the top
 * their person wears ([ClipFilter]). A hidden clip is left off the grid, Name Clips and Save Clips; a line over the
 * grid says how many show, with "Clear" beside it.
 *
 * [showsNoTricksFound]: a run that found nothing says so; a video that arrived by "Clip it" wasn't looked at.
 * [analyze] leaves for Processing to analyze the video: the empty state's "Analyze clips". `null` where no Processing
 * screen sits under this one (a camera take live inference fully covered, which has been analyzed), and the empty
 * state then offers "Clip manually" alone.
 *
 * The parameters are the UI contract's: the Swift init's, in order, then `modifier`, as the porting rule for screens
 * has it, rather than Compose's modifier-first convention (hence the `ModifierParameter` suppression). The app shell
 * calls it with named arguments.
 */
@Suppress("ModifierParameter")
@Composable
fun ClipListView(
    items: List<ClipListItem>,
    poseFrames: List<PoseFrameResult> = emptyList(),
    people: List<PoseTrack> = emptyList(),
    windowEmbeddings: List<WindowEmbeddings> = emptyList(),
    asset: AVURLAsset,
    assetIdentifier: String,
    duration: TimeInterval,
    draft: ClipListDraft? = null,
    loader: ClipThumbnailLoader = ClipThumbnailLoader(),
    showsNoTricksFound: Boolean = false,
    vocabulary: VocabularyStore = VocabularyStore.shared,
    account: FarmAccount = FarmAccount.shared,
    outbox: ContributionOutbox = ContributionOutbox.shared,
    popToRoot: () -> Unit = {},
    analyze: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val viewModel = remember {
        ClipListViewModel(
            items = items,
            poseFrames = poseFrames,
            people = people,
            windowEmbeddings = windowEmbeddings,
            asset = asset.url,
            assetIdentifier = assetIdentifier,
            duration = duration,
            draft = draft,
            loader = loader,
        )
    }
    val scope = rememberCoroutineScope()
    // Whether Name Clips is pushed over the grid, and the clip it opened on.
    var isNaming by remember { mutableStateOf(false) }
    var namingStart by remember { mutableIntStateOf(0) }
    // Counts the pushes, so a tile tapped while the last pop is still sliding out opens a Name Clips of its own.
    var namingSession by remember { mutableIntStateOf(0) }
    // The clip "+" or "Clip manually" just added, which the grid scrolls to.
    var addedClipID by remember { mutableStateOf<UUID?>(null) }
    var isSelecting by remember { mutableStateOf(false) }
    var selection by remember { mutableStateOf(emptySet<UUID>()) }
    // Counts the deletes that cut to the grid's end, each of which the grid answers by scrolling there at once.
    var endJumps by remember { mutableIntStateOf(0) }
    // Off for the one change a delete makes when it cuts to the grid's end: the tiles land without sliding.
    var gridAnimates by remember { mutableStateOf(true) }
    var contribution by remember { mutableStateOf<ContributionPlan?>(null) }
    // Whether the contribution sheet opens on the offer to contribute (`ContributionSheet`'s `invites`).
    var invitesToContribute by remember { mutableStateOf(false) }
    var isShowingContribution by remember { mutableStateOf(false) }
    var isFiltering by remember { mutableStateOf(false) }
    val gridState = rememberLazyGridState()
    // How many tiles the grid lays across, for a delete to tell which row a tile lands in.
    val gridColumns = remember { intArrayOf(2) }
    var topInset by remember { mutableStateOf(0.dp) }
    var bottomInset by remember { mutableStateOf(0.dp) }
    // The side system bar (iOS's iPhone Duo vertical bar), which the header's items go down instead.
    val verticalBar = LocalVerticalBar.current
    val density = LocalDensity.current

    val clips = viewModel.clipsToName
    // The marked clips still on the grid, in grid order.
    val selectedIDs = clips.map { it.id }.filter { it in selection }
    // The filter button shows once detection has proposed a clip, which is what the filters hide.
    val offersFilter = viewModel.filterableClips.isNotEmpty()
    val isSaving = viewModel.isSaving

    /** "+" and "Clip manually": a new clip over the first seconds of the video, which the editor trims. */
    fun addClip() {
        scope.launch {
            viewModel.addClip()
            addedClipID = viewModel.clipsToName.lastOrNull()?.id
        }
    }

    fun toggleSelecting() {
        isSelecting = !isSelecting
        selection = emptySet()
    }

    fun clearFilter() {
        viewModel.clearFilter()
    }

    /** A tile's tap: Name Clips on its clip, or, while selecting, a mark on or off it. */
    fun tapped(item: ClipListItem) {
        if (!isSelecting) {
            val start = viewModel.clipsToName.indexOfFirst { it.id == item.id }
            if (start < 0) return
            namingStart = start
            namingSession += 1
            isNaming = true
            return
        }
        selection = if (item.id in selection) selection - item.id else selection + item.id
    }

    /**
     * Removes every marked clip at once, as Name Clips' "Remove this clip" removes one, and leaves selecting. A clip
     * already in the gallery stays there, as it does from Name Clips.
     *
     * The tiles left slide up over the gaps, and a grid scrolled past where it now ends slides back to its end. When
     * a whole emptied row would lie between the last tile left and the screen, that is a cut to the end instead: the
     * slide would cross rows with nothing in them, a blank screen on the way.
     */
    fun deleteSelected() {
        val removed = selectedIDs
        val firstOnScreen = ClipListView.firstClipOnScreen(clips.map { it.id }, gridState.layoutInfo)
        val cutsToEnd = ClipListView.emptiesRowsAboveScreen(
            leadingSlots = if (viewModel.isDraft) 1 else 0,
            clipCount = clips.size,
            removedCount = removed.size,
            firstOnScreen = firstOnScreen,
            gridColumns = gridColumns[0],
        )
        if (cutsToEnd) gridAnimates = false
        for (id in removed) viewModel.delete(id)
        if (cutsToEnd) endJumps += 1
        isSelecting = false
        selection = emptySet()
    }

    /**
     * The save, then back to Home, by way of the contribution sheet when it asks or offers first
     * ([ClipListViewModel.saveClips]).
     */
    fun save() {
        scope.launch {
            when (val outcome = viewModel.saveClips(account, outbox)) {
                SaveClipsOutcome.Failed -> Unit
                SaveClipsOutcome.Finished -> popToRoot()
                is SaveClipsOutcome.AsksToContribute -> {
                    contribution = outcome.value
                    invitesToContribute = false
                    isShowingContribution = true
                }
                is SaveClipsOutcome.InvitesToContribute -> {
                    contribution = outcome.value
                    invitesToContribute = true
                    isShowingContribution = true
                }
            }
        }
    }

    LaunchedEffect(addedClipID) {
        val id = addedClipID ?: return@LaunchedEffect
        val position = gridItemIndex(id, viewModel)
        if (position >= 0) gridState.animateScrollToItem(position)
    }
    OnValueChange(endJumps) {
        gridState.scrollToItem(max(gridItemCount(viewModel) - 1, 0))
        withFrameNanos {}
        gridAnimates = true
    }
    BackHandler(enabled = !isNaming) {
        when {
            isSaving -> Unit
            isSelecting -> toggleSelecting()
            else -> popToRoot()
        }
    }

    // The pushed Name Clips' slide over the grid: 0 with the grid alone, 1 with Name Clips fully over it.
    val push = remember { Animatable(0f) }
    LaunchedEffect(isNaming) {
        push.animateTo(if (isNaming) 1f else 0f, ClipListView.pushCurve.spec())
    }

    BoxWithConstraints(modifier.fillMaxSize().background(TurnipTheme.colors.background).clipToBounds()) {
        val screenWidth = maxWidth.value
        Box(
            Modifier
                .fillMaxSize()
                .graphicsLayer {
                    translationX = -ClipListView.pushParallax * screenWidth * density.density * push.value
                }
                // Under a pushed Name Clips the grid is out of TalkBack's reach, as a screen under a push is.
                .then(if (isNaming) Modifier.clearAndSetSemantics {} else Modifier),
        ) {
            VerticalBarColumnOverlay(
                bar = verticalBar,
                // Back, add, the filter, then Select, as the bar reads from its leading item.
                controls = {
                    if (!isSelecting) {
                        ClipBackButton(
                            label = "Back to Home",
                            tag = "clip-list-back",
                            isEnabled = !isSaving,
                            action = popToRoot,
                        )
                        ClipHeaderIconButton(
                            icon = Icons.Filled.Add,
                            label = "Add clip",
                            tag = "add-clip",
                            isEnabled = !isSaving,
                            action = ::addClip,
                        )
                        if (offersFilter) {
                            FilterButton(viewModel.filter.isActive, isEnabled = !isSaving) { isFiltering = true }
                        }
                    }
                    if (clips.isNotEmpty()) {
                        // A glyph here, as the column is too narrow for the bar's words at larger text.
                        ClipHeaderIconButton(
                            icon = if (isSelecting) Icons.Filled.Close else Icons.Outlined.CheckCircle,
                            label = if (isSelecting) "Cancel" else "Select",
                            tag = "clip-list-select",
                            isEnabled = !isSaving,
                            action = ::toggleSelecting,
                        )
                    }
                },
            ) {
                Box(Modifier.fillMaxSize()) {
                    when {
                        clips.isNotEmpty() -> Grid(
                            viewModel = viewModel,
                            clips = clips,
                            state = gridState,
                            contentPadding = PaddingValues(top = topInset, bottom = bottomInset),
                            isSelecting = isSelecting,
                            selection = selection,
                            // Paused, not playing, under Name Clips, a save and either sheet: the filter sheet decodes
                            // frames to read shirt colours.
                            isPlaying = !isNaming && !isSaving && !isShowingContribution && !isFiltering,
                            animates = gridAnimates,
                            onColumns = { gridColumns[0] = it },
                            onTap = ::tapped,
                        )
                        viewModel.allClips.isEmpty() -> EmptyState(
                            viewModel = viewModel,
                            showsNoTricksFound = showsNoTricksFound,
                            modifier = Modifier.padding(top = topInset, bottom = bottomInset),
                        )
                        else -> FilteredEmptyState(
                            isEnabled = !isSaving,
                            clear = ::clearFilter,
                            modifier = Modifier.padding(top = topInset, bottom = bottomInset),
                        )
                    }
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .onSizeChanged { topInset = with(density) { it.height.toDp() } },
                    ) {
                        ClipScreenHeader(
                            title = ClipListView.title(isSelecting, selectedIDs.size),
                            // None with a vertical bar, where the items go down it. While selecting, the back chevron,
                            // the filter button and "+" stand down: "Cancel" is the way out of a selection.
                            leading = {
                                if (verticalBar == null && !isSelecting) {
                                    ClipBackButton(
                                        label = "Back to Home",
                                        tag = "clip-list-back",
                                        isEnabled = !isSaving,
                                        action = popToRoot,
                                    )
                                }
                            },
                            trailing = {
                                if (verticalBar == null) {
                                    if (!isSelecting) {
                                        if (offersFilter) {
                                            FilterButton(viewModel.filter.isActive, isEnabled = !isSaving) {
                                                isFiltering = true
                                            }
                                            Spacer(Modifier.width(8.dp))
                                        }
                                        ClipHeaderIconButton(
                                            icon = Icons.Filled.Add,
                                            label = "Add clip",
                                            tag = "add-clip",
                                            isEnabled = !isSaving,
                                            action = ::addClip,
                                        )
                                    }
                                    if (clips.isNotEmpty()) {
                                        // "+" and Select as two pieces of glass rather than one shared capsule.
                                        if (!isSelecting) Spacer(Modifier.width(8.dp))
                                        ClipHeaderTextButton(
                                            title = if (isSelecting) "Cancel" else "Select",
                                            tag = "clip-list-select",
                                            isEnabled = !isSaving,
                                            action = ::toggleSelecting,
                                        )
                                    }
                                }
                            },
                        )
                        if (clips.isNotEmpty() && viewModel.filter.isActive && !isSelecting) {
                            FilterStatus(
                                shown = clips.size,
                                total = viewModel.allClips.size,
                                isEnabled = !isSaving,
                                clear = ::clearFilter,
                                modifier = Modifier.align(Alignment.CenterHorizontally),
                            )
                        }
                    }
                    Box(
                        Modifier
                            .align(Alignment.BottomCenter)
                            .fillMaxWidth()
                            .onSizeChanged { bottomInset = with(density) { it.height.toDp() } },
                    ) {
                        ActionBar(
                            viewModel = viewModel,
                            isSelecting = isSelecting,
                            hasClips = clips.isNotEmpty(),
                            selectedCount = selectedIDs.size,
                            analyze = analyze,
                            addClip = ::addClip,
                            save = ::save,
                            delete = ::deleteSelected,
                        )
                    }
                }
            }
            if (isSaving) SavingOverlay()
        }

        if (isNaming || push.value > 0f) {
            Box(
                Modifier
                    .fillMaxSize()
                    .graphicsLayer { translationX = screenWidth * density.density * (1 - push.value) }
                    .background(TurnipTheme.colors.background)
                    // Every touch on Name Clips is its own, even where nothing of it takes one: none reaches the grid.
                    .pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent() } },
            ) {
                key(namingSession) {
                    NameClipsView(
                        viewModel = viewModel,
                        startIndex = namingStart,
                        vocabulary = vocabulary,
                        account = account,
                        outbox = outbox,
                        popToRoot = popToRoot,
                        onDismiss = { isNaming = false },
                    )
                }
            }
        }
    }

    // Name Clips, pushed over the grid, puts up the failure of a save it started itself.
    ErrorAlert(
        title = "Couldn't save clips",
        message = if (isNaming) null else viewModel.saveFailureMessage,
        onMessageChange = { viewModel.saveFailureMessage = it },
    )
    val plan = contribution
    if (isShowingContribution && plan != null) {
        ContributionSheetHost(
            plan = plan,
            account = account,
            invites = invitesToContribute,
            viewModel = viewModel,
            outbox = outbox,
            onDismissed = {
                isShowingContribution = false
                popToRoot()
            },
        )
    }
    if (isFiltering) {
        ClipFilterSheet(viewModel = viewModel, onDismiss = { isFiltering = false })
    }
}

/** [ClipListView]'s statics, beside [ClipListLayout]'s grid geometry. */
object ClipListView {
    /** The test tag of the grid, whose bottom edge a cut to the grid's end lines up with the screen's. */
    const val gridID: String = "clip-grid"

    /** The push of Name Clips over the grid, and its pop: a navigation push's slide. */
    val pushCurve: AnimationCurve get() = AnimationCurve.easeInOut(0.35)

    /** How far the grid slides back under a pushed Name Clips, as a share of the screen's width. */
    const val pushParallax: Float = 0.3f

    /** The header's title: "Clips", or while selecting "Select Clips" until a clip is marked, then "2 Selected". */
    fun title(isSelecting: Boolean, selectedCount: Int): String {
        if (!isSelecting) return "Clips"
        return if (selectedCount == 0) "Select Clips" else "$selectedCount Selected"
    }

    /**
     * Whether removing [removedCount] of the [clipCount] clips shown leaves at least one whole row, emptied, between
     * the row of the last clip left and the first row on screen. A slot (a place in the grid's order, the Original
     * first, [leadingSlots] of them) keeps its place on screen, and the clips left fill the first of the clips' slots.
     * [firstOnScreen] is the index, among the clips, of the first clip at least half on screen; `null` when none is.
     * Removing every clip leaves the empty state, which fades in over the grid instead.
     */
    fun emptiesRowsAboveScreen(
        leadingSlots: Int,
        clipCount: Int,
        removedCount: Int,
        firstOnScreen: Int?,
        gridColumns: Int,
    ): Boolean {
        val keptCount = clipCount - removedCount
        if (keptCount <= 0 || firstOnScreen == null || gridColumns <= 0) return false
        val lastKeptRow = (leadingSlots + keptCount - 1) / gridColumns
        val firstRowOnScreen = (leadingSlots + firstOnScreen) / gridColumns
        return firstRowOnScreen > lastKeptRow + 1
    }

    /**
     * Whether a tile spanning `[itemStart, itemEnd)` is at least half inside the viewport `[viewportStart,
     * viewportEnd)`: iOS's `onScrollVisibilityChange(threshold: 0.5)`.
     */
    fun isHalfOnScreen(itemStart: Int, itemEnd: Int, viewportStart: Int, viewportEnd: Int): Boolean {
        val height = itemEnd - itemStart
        if (height <= 0) return false
        val visible = min(itemEnd, viewportEnd) - max(itemStart, viewportStart)
        return visible * 2 >= height
    }

    /** The index among [clipIDs] of the first clip whose tile is at least half on screen, from the grid's layout. */
    internal fun firstClipOnScreen(clipIDs: List<UUID>, layout: LazyGridLayoutInfo): Int? {
        val onScreen = layout.visibleItemsInfo
            .filter { isHalfOnScreen(it, layout) }
            .mapNotNull { it.key as? UUID }
            .toSet()
        return clipIDs.indexOfFirst { it in onScreen }.takeIf { it >= 0 }
    }

    private fun isHalfOnScreen(item: LazyGridItemInfo, layout: LazyGridLayoutInfo): Boolean =
        isHalfOnScreen(
            itemStart = item.offset.y,
            itemEnd = item.offset.y + item.size.height,
            viewportStart = layout.viewportStartOffset,
            viewportEnd = layout.viewportEndOffset,
        )
}

/** The grid's key for a draft's Original tile, which comes before every clip. */
private const val originalTileKey = "original"

/** Where the clip with [id] sits in the grid's items, the Original tile counted; -1 when it isn't there. */
private fun gridItemIndex(id: UUID, viewModel: ClipListViewModel): Int {
    val offset = viewModel.clipsToName.indexOfFirst { it.id == id }
    if (offset < 0) return -1
    return offset + if (viewModel.isDraft) 1 else 0
}

private fun gridItemCount(viewModel: ClipListViewModel): Int =
    viewModel.clipsToName.size + if (viewModel.isDraft) 1 else 0

// Grid

@Composable
private fun Grid(
    viewModel: ClipListViewModel,
    clips: List<ClipListItem>,
    state: androidx.compose.foundation.lazy.grid.LazyGridState,
    contentPadding: PaddingValues,
    isSelecting: Boolean,
    selection: Set<UUID>,
    isPlaying: Boolean,
    animates: Boolean,
    onColumns: (Int) -> Unit,
    onTap: (ClipListItem) -> Unit,
) {
    // Clear of a display cutout or the navigation bar along a side, as iOS's horizontal safe area keeps the grid.
    BoxWithConstraints(
        Modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)),
    ) {
        val width = maxWidth.value.toDouble()
        val columns = ClipListLayout.columnCount(width)
        val side = ClipListLayout.tileSide(width, columns)
        onColumns(columns)
        val label = if (viewModel.filter.isActive) {
            ClipListAccessibility.shownClips(shown = clips.size, total = viewModel.allClips.size)
        } else {
            ClipListAccessibility.gridLabel(clips.size)
        }
        val placement = if (animates) AnimationCurve.easeInOut(0.3).spec<androidx.compose.ui.unit.IntOffset>() else null
        val fade = if (animates) AnimationCurve.easeInOut(0.3).spec<Float>() else null
        LazyVerticalGrid(
            columns = GridCells.FixedSize(side.dp),
            state = state,
            contentPadding = PaddingValues(
                start = ClipListLayout.inset.dp,
                end = ClipListLayout.inset.dp,
                top = contentPadding.calculateTopPadding() + 8.dp,
                bottom = contentPadding.calculateBottomPadding() + 8.dp,
            ),
            horizontalArrangement = Arrangement.spacedBy(ClipListLayout.spacing.dp, Alignment.CenterHorizontally),
            verticalArrangement = Arrangement.spacedBy(ClipListLayout.rowSpacing.dp),
            // The grid states its count when TalkBack enters it: a run that found clips otherwise announces its
            // result only as the screen changing.
            modifier = Modifier
                .fillMaxSize()
                .semantics {
                    contentDescription = label
                    isTraversalGroup = true
                }
                .testTag(ClipListView.gridID),
        ) {
            if (viewModel.isDraft) {
                item(key = originalTileKey) {
                    OriginalTakeTile(
                        viewModel = viewModel,
                        side = side,
                        isSelecting = isSelecting,
                        modifier = Modifier.animateItem(fade, placement, fade),
                    )
                }
            }
            items(clips, key = { it.id }) { item ->
                // One card whichever the mode, so a tile keeps its loop as the grid goes in and out of selecting.
                Column(
                    Modifier.animateItem(fade, placement, fade),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    ClipCard(
                        item = item,
                        side = side,
                        placement = ClipCard.Placement.tile,
                        viewModel = viewModel,
                        isPlaying = isPlaying,
                        selection = if (isSelecting) item.id in selection else null,
                        onOpen = { _, _, _ -> onTap(item) },
                    )
                    ClipTileCaption(item = item, width = side)
                }
            }
        }
    }
}

/**
 * A tile's caption: the clip's length, then each name it has been given as a chip in Name Clips' filled style, cut
 * down to the length's own size, all on one line ([ChipLine]): names that don't fit beside the length are cut short
 * with an ellipsis. TalkBack skips it: the card's label reads the length and every name.
 */
@Composable
private fun ClipTileCaption(item: ClipListItem, width: CGFloat) {
    // The chips' padding above and below their text, given to the length too, so the two sit on one line at one
    // height.
    val verticalPadding = 1.dp
    // `ChipLine`'s least cut width at the chips' text size: a cut chip keeps room for a letter and the ellipsis however
    // large the text is set.
    val minimumCutWidth = 32.dp * LocalDensity.current.fontScale
    Row(
        Modifier
            .width(width.dp)
            .clearAndSetSemantics {},
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            item.durationLabel,
            style = TurnipTheme.typography.caption,
            color = TurnipTheme.colors.secondary,
            maxLines = 1,
            softWrap = false,
            modifier = Modifier.padding(vertical = verticalPadding),
        )
        // The names left out sit just past the line's end.
        ChipLine(
            modifier = Modifier
                .weight(1f)
                .clipToBounds(),
            spacing = 4.dp,
            minimumCutWidth = minimumCutWidth,
        ) {
            for (name in item.names) {
                Text(
                    name.name,
                    style = TurnipTheme.typography.caption.weight(FontWeight.SemiBold),
                    color = Color.White,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .background(TurnipTheme.colors.accent, CircleShape)
                        .padding(horizontal = 6.dp, vertical = verticalPadding),
                )
            }
        }
    }
}

/** What the filters leave, over the grid while one is on, with the way to turn them off. */
@Composable
private fun FilterStatus(shown: Int, total: Int, isEnabled: Boolean, clear: () -> Unit, modifier: Modifier = Modifier) {
    Row(
        modifier
            .padding(vertical = 4.dp)
            .surfaceMaterial(SurfaceMaterial.thin, CircleShape)
            .padding(horizontal = 14.dp, vertical = 8.dp)
            .semantics { isTraversalGroup = true },
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            ClipListAccessibility.shownClips(shown, total),
            style = TurnipTheme.typography.subheadline.weight(FontWeight.SemiBold),
        )
        Text(
            "Clear",
            style = TurnipTheme.typography.subheadline,
            color = if (isEnabled) TurnipTheme.colors.accent else TurnipTheme.colors.tertiary,
            modifier = Modifier
                .clickable(enabled = isEnabled, role = Role.Button, onClick = clear)
                .testTag("clip-list-clear-filter"),
        )
    }
}

// Bars and states

@Composable
private fun ActionBar(
    viewModel: ClipListViewModel,
    isSelecting: Boolean,
    hasClips: Boolean,
    selectedCount: Int,
    analyze: (() -> Unit)?,
    addClip: () -> Unit,
    save: () -> Unit,
    delete: () -> Unit,
) {
    when {
        isSelecting -> DeleteBar(selectedCount, delete)
        !hasClips -> when {
            // Every clip is filtered out: the empty state offers Clear Filters instead.
            viewModel.allClips.isNotEmpty() -> Unit
            // A draft with no clip whose take is kept: saving it is the way to finish. Discard brings "Analyze clips"
            // back where there is one.
            viewModel.savesOriginal -> PrimaryActionBar(
                title = "Save Video",
                isEnabled = !viewModel.isSaving,
                secondary = PrimaryActionBar.SecondaryAction("Clip manually", addClip),
                modifier = Modifier.testTag("clip-list-save-video"),
                action = save,
            )
            analyze != null -> PrimaryActionBar(
                title = "Analyze clips",
                secondary = PrimaryActionBar.SecondaryAction("Clip manually", addClip),
                modifier = Modifier.testTag("start-analysis"),
                action = analyze,
            )
            else -> PrimaryActionBar(
                title = "Clip manually",
                modifier = Modifier.testTag("clip-list-clip-manually"),
                action = addClip,
            )
        }
        else -> {
            // What the tap commits to, read after the label: how many clips it writes.
            val value = ClipListAccessibility.saveClipsValue(viewModel.unsavedClipCount, viewModel.savesOriginal)
            PrimaryActionBar(
                title = "Save Clips",
                isEnabled = !viewModel.isSaving,
                modifier = Modifier
                    .semantics { stateDescription = value }
                    .testTag("clip-list-save"),
                action = save,
            )
        }
    }
}

/** The selection's one action: the marked clips go at once, with no restore. */
@Composable
private fun DeleteBar(count: Int, delete: () -> Unit) {
    // `PrimaryActionBar`'s backing, which the bar stands in for while selecting.
    val hairline = SurfaceMaterial.thin.hairline
    Box(
        Modifier
            .fillMaxWidth()
            .background(SurfaceMaterial.thin.fill)
            .drawBehind { drawLine(hairline, Offset.Zero, Offset(size.width, 0f), strokeWidth = 1f) }
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))
            .padding(16.dp),
    ) {
        Button(
            onClick = delete,
            enabled = count > 0,
            colors = ButtonDefaults.buttonColors(
                containerColor = TurnipTheme.colors.tertiarySystemFill,
                contentColor = TurnipTheme.colors.red,
                disabledContainerColor = TurnipTheme.colors.quaternarySystemFill,
                disabledContentColor = TurnipTheme.colors.tertiary,
            ),
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 50.dp)
                .testTag("clip-list-delete"),
        ) {
            Icon(Icons.Outlined.Delete, contentDescription = null, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(6.dp))
            Text(
                if (count == 0) "Delete" else ClipListAccessibility.deleteClips(count),
                style = TurnipTheme.typography.body.weight(FontWeight.SemiBold),
            )
        }
    }
}

/**
 * What an analysis that left no clip shows: that it found nothing, or — for a video reached by "Clip it", or one
 * whose clips were all removed — that there is nothing yet, over the bar's "Analyze clips" and "Clip manually".
 */
@Composable
private fun EmptyState(viewModel: ClipListViewModel, showsNoTricksFound: Boolean, modifier: Modifier = Modifier) {
    LaunchedEffect(Unit) { if (showsNoTricksFound) viewModel.announceNoTricksFound() }
    Column(
        modifier
            .fillMaxSize()
            .padding(32.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (viewModel.isDraft) {
            // A draft's take is still there to keep, with no clip beside it, in the icon's place.
            OriginalTakeTile(
                viewModel = viewModel,
                side = ClipListLayout.minimumTileSide,
                isSelecting = false,
                modifier = Modifier.padding(bottom = 12.dp),
            )
        } else {
            Icon(
                Icons.Outlined.VideoLibrary,
                contentDescription = null,
                tint = TurnipTheme.colors.secondary,
                modifier = Modifier.size(glyphSize(44f)),
            )
        }
        Text(
            if (showsNoTricksFound) ClipListAccessibility.noTricksFound else "No clips yet",
            style = TurnipTheme.typography.headline,
            modifier = Modifier.testTag("no-tricks-notice"),
        )
        Text(
            "Add a clip, then trim it to the trick in the editor.",
            style = TurnipTheme.typography.subheadline,
            color = TurnipTheme.colors.secondary,
            textAlign = TextAlign.Center,
        )
    }
}

/** What a filter hiding every clip shows, so it doesn't read as a video with no clips. */
@Composable
private fun FilteredEmptyState(isEnabled: Boolean, clear: () -> Unit, modifier: Modifier = Modifier) {
    Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        StatusStateView(
            systemImage = Icons.Outlined.FilterAlt,
            title = "No matches",
            message = "No clips match the filters.",
        ) {
            Button(
                onClick = clear,
                enabled = isEnabled,
                modifier = Modifier
                    .padding(top = 8.dp)
                    .testTag("clip-list-clear-filters"),
            ) { Text("Clear Filters") }
        }
    }
}

// Shared by Clip List and Name Clips

/**
 * `.onChange(of: value)`: runs [action] each time [value] changes after the first composition, never for the value it
 * starts with. A later change cancels an action still running.
 */
@Composable
internal fun <T> OnValueChange(value: T, action: suspend (T) -> Unit) {
    val first = remember { booleanArrayOf(true) }
    LaunchedEffect(value) {
        if (first[0]) {
            first[0] = false
            return@LaunchedEffect
        }
        action(value)
    }
}

/**
 * A screen's own header in place of an inline navigation bar: [leading] and [trailing] controls where the system bar
 * puts its items ([ScreenHeaderBand]) and the [title] centered between them, from the top of the safe area. The bar
 * is see-through, as iOS's hidden toolbar background is, with the scroll edge's fade under it so the title reads over
 * the tiles that scroll beneath.
 */
@Composable
internal fun ClipScreenHeader(
    title: String,
    modifier: Modifier = Modifier,
    leading: @Composable RowScope.() -> Unit = {},
    trailing: @Composable RowScope.() -> Unit = {},
) {
    Box(
        modifier
            .fillMaxWidth()
            .background(
                Brush.verticalGradient(
                    listOf(TurnipTheme.colors.background.copy(alpha = 0.85f), Color.Transparent),
                ),
            )
            .windowInsetsPadding(
                WindowInsets.statusBars.union(WindowInsets.displayCutout)
                    .only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal),
            ),
    ) {
        ScreenHeaderBand(Modifier.fillMaxWidth()) {
            leading()
            Spacer(Modifier.weight(1f))
            trailing()
        }
        Text(
            title,
            style = TurnipTheme.typography.headline,
            color = TurnipTheme.colors.primary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .align(Alignment.Center)
                .widthIn(max = 200.dp)
                .semantics { heading() },
        )
    }
}

/** A header control that is off while [isEnabled] is false: dimmed, inert, and read as disabled. */
private fun Modifier.headerControl(isEnabled: Boolean): Modifier =
    alpha(if (isEnabled) 1f else 0.4f).semantics { if (!isEnabled) disabled() }

/** A header's back chevron, a glass circle. */
@Composable
internal fun ClipBackButton(label: String, tag: String, isEnabled: Boolean, action: () -> Unit) {
    ClipHeaderIconButton(
        icon = Icons.AutoMirrored.Rounded.ArrowBackIos,
        label = label,
        tag = tag,
        isEnabled = isEnabled,
        action = action,
    )
}

/** A header's icon button, a glass circle ([ScrimIconButton]), off while [isEnabled] is false. */
@Composable
internal fun ClipHeaderIconButton(
    icon: ImageVector,
    label: String,
    tag: String,
    isEnabled: Boolean,
    stateDescription: String? = null,
    action: () -> Unit,
) {
    ScrimIconButton(
        systemImage = icon,
        accessibilityLabel = label,
        modifier = Modifier
            .headerControl(isEnabled)
            .semantics { if (stateDescription != null) this.stateDescription = stateDescription }
            .testTag(tag),
        action = { if (isEnabled) action() },
    )
}

/** A header's text button, a glass capsule ([ScrimTextButton]), off while [isEnabled] is false. */
@Composable
internal fun ClipHeaderTextButton(title: String, tag: String, isEnabled: Boolean, action: () -> Unit) {
    ScrimTextButton(
        title = title,
        modifier = Modifier
            .headerControl(isEnabled)
            .testTag(tag),
        action = { if (isEnabled) action() },
    )
}

/**
 * A header's menu: a glass circle ([ScrimIconGlyph]) that opens a menu of one destructive item. The anchor is the bare
 * glyph rather than a nested button, which would fight it for the tap.
 */
@Composable
internal fun ClipHeaderMenu(
    icon: ImageVector,
    label: String,
    tag: String,
    isEnabled: Boolean,
    itemTitle: String,
    itemIcon: ImageVector,
    itemTag: String,
    onItem: () -> Unit,
) {
    var isExpanded by remember { mutableStateOf(false) }
    Box(
        Modifier
            .headerControl(isEnabled)
            .widthIn(min = 48.dp)
            .heightIn(min = 48.dp)
            .clickable(enabled = isEnabled, role = Role.Button, onClickLabel = null) { isExpanded = true }
            .semantics {
                contentDescription = label
                role = Role.Button
            }
            .testTag(tag),
        contentAlignment = Alignment.Center,
    ) {
        ScrimIconGlyph(systemImage = icon)
        DropdownMenu(
            expanded = isExpanded,
            onDismissRequest = { isExpanded = false },
            containerColor = TurnipTheme.colors.tertiarySystemBackground,
        ) {
            DropdownMenuItem(
                text = { Text(itemTitle, color = TurnipTheme.colors.red) },
                trailingIcon = { Icon(itemIcon, contentDescription = null, tint = TurnipTheme.colors.red) },
                onClick = {
                    isExpanded = false
                    onItem()
                },
                modifier = Modifier.testTag(itemTag),
            )
        }
    }
}

/**
 * The filter button: the gallery filter's glyph, filled while a filter is on, as Home's gallery filter is, so a grid
 * of what is left reads as filtered and not as all there is; "On" or "Off" to TalkBack.
 */
@Composable
private fun FilterButton(isActive: Boolean, isEnabled: Boolean, action: () -> Unit) {
    ClipHeaderIconButton(
        icon = if (isActive) Icons.Filled.FilterAlt else Icons.Outlined.FilterAlt,
        label = "Filter",
        tag = "clip-list-filter",
        isEnabled = isEnabled,
        stateDescription = ClipListAccessibility.filterState(isActive),
        action = action,
    )
}

/** A paging bar's button, at iOS's large control size: filled when [isProminent], tinted grey otherwise. */
@Composable
internal fun PagingBarButton(
    title: String,
    isProminent: Boolean,
    modifier: Modifier = Modifier,
    isEnabled: Boolean = true,
    action: () -> Unit,
) {
    val colors = if (isProminent) {
        ButtonDefaults.buttonColors()
    } else {
        ButtonDefaults.buttonColors(
            containerColor = TurnipTheme.colors.tertiarySystemFill,
            contentColor = TurnipTheme.colors.accent,
        )
    }
    Button(
        onClick = action,
        enabled = isEnabled,
        colors = colors,
        modifier = modifier.heightIn(min = 50.dp),
    ) {
        Text(title, style = TurnipTheme.typography.body.weight(FontWeight.SemiBold))
    }
}

/**
 * The contribution sheet, as Clip List and Name Clips present it once a save asks or offers to contribute: full
 * height, and [onDismissed] once it has gone however it went ("Not Now", a confirmation, a swipe down), which is
 * where both screens go back to Home. A confirmation outlives the screens, as the iOS task does: the outbox takes it
 * on the app's own scope.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ContributionSheetHost(
    plan: ContributionPlan,
    account: FarmAccount,
    invites: Boolean,
    viewModel: ClipListViewModel,
    outbox: ContributionOutbox,
    onDismissed: () -> Unit,
) {
    // Full height only, as iOS's sheet opens: no half-height stop.
    val sheetState = rememberBottomSheetState(
        initialValue = SheetValue.Hidden,
        enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
    )
    val scope = rememberCoroutineScope()
    ModalBottomSheet(
        onDismissRequest = onDismissed,
        sheetState = sheetState,
        containerColor = TurnipTheme.colors.secondarySystemBackground,
    ) {
        ContributionSheet(
            plan = plan,
            account = account,
            invites = invites,
            thumbnail = { item -> viewModel.thumbnail(item) },
            confirm = { source -> confirmLater(AppEnvironment.appScope) { outbox.confirm(source) } },
            onDismiss = { scope.launch { sheetState.hide() }.invokeOnCompletion { onDismissed() } },
        )
    }
}

private fun confirmLater(scope: CoroutineScope, confirm: suspend () -> Unit) {
    scope.launch(Dispatchers.Main) { confirm() }
}
