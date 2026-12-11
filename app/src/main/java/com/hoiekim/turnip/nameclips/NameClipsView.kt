package com.hoiekim.turnip.nameclips

import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import com.hoiekim.turnip.app.LocalVerticalBar
import com.hoiekim.turnip.app.VerticalBarColumnOverlay
import com.hoiekim.turnip.clipeditor.ClipEditorSource
import com.hoiekim.turnip.cliplist.ClipBackButton
import com.hoiekim.turnip.cliplist.ClipExpansionContainer
import com.hoiekim.turnip.cliplist.ClipHeaderIconButton
import com.hoiekim.turnip.cliplist.ClipHeaderMenu
import com.hoiekim.turnip.cliplist.ClipListAccessibility
import com.hoiekim.turnip.cliplist.ClipListItem
import com.hoiekim.turnip.cliplist.ClipListViewModel
import com.hoiekim.turnip.cliplist.ClipScreenHeader
import com.hoiekim.turnip.cliplist.ContributionSheetHost
import com.hoiekim.turnip.cliplist.OnValueChange
import com.hoiekim.turnip.cliplist.PagingBarButton
import com.hoiekim.turnip.cliplist.SaveClipsOutcome
import com.hoiekim.turnip.contribution.ContributionOutbox
import com.hoiekim.turnip.contribution.ContributionPlan
import com.hoiekim.turnip.contribution.FarmAccount
import com.hoiekim.turnip.contribution.LabelOrigin
import com.hoiekim.turnip.contribution.VocabularyStore
import com.hoiekim.turnip.designsystem.AnimationCurve
import com.hoiekim.turnip.designsystem.ErrorAlert
import com.hoiekim.turnip.designsystem.FullScreenCover
import com.hoiekim.turnip.designsystem.SavingOverlay
import com.hoiekim.turnip.designsystem.SurfaceMaterial
import com.hoiekim.turnip.designsystem.SystemTransition
import com.hoiekim.turnip.designsystem.surfaceMaterial
import com.hoiekim.turnip.foundation.CGFloat
import com.hoiekim.turnip.foundation.CGRect
import com.hoiekim.turnip.foundation.CGSize
import com.hoiekim.turnip.foundation.TimeInterval
import com.hoiekim.turnip.processing.BrowseSwipe
import kotlinx.coroutines.launch
import java.util.UUID
import kotlin.math.abs
import kotlin.math.max

/**
 * Name Clips (`docs/UIUX.md` § "Name Clips", `docs/PROFILE_DESIGN.md` §4): Clip List pushes this on the tile it was
 * tapped from. One clip at a time, looping with the framing it exports with, and under it the trick-name field, the
 * names given as chips, suggestions, and who is in the clip. Naming is never required: "Previous" and "Next" step
 * through the clips, and the last clip's "Save Clips" saves them all at once.
 *
 * Tapping the card flies it open into the editor ([ClipExpansionContainer]), the header's "+" adds a clip, and the
 * header's menu removes the one on screen; removing the last clip goes back to the list, which says there are none.
 * Every change is to the list's own [ClipListViewModel], so the grid shows it on the way back.
 *
 * The pager owns every horizontal drag that starts above the bottom bar (the bar sits outside it, so a swipe that
 * starts there doesn't page), and holds the page's own vertical scroll still while it slides. A drag the pager has
 * read, even one that falls short, is never also the card's tap. The back chevron, and system Back, pop to the list
 * ([onDismiss]); a save pops to Home ([popToRoot]).
 *
 * [startIndex] is the clip the list's tile was tapped on, among `viewModel.clipsToName`.
 */
@Composable
fun NameClipsView(
    viewModel: ClipListViewModel,
    modifier: Modifier = Modifier,
    startIndex: Int = 0,
    vocabulary: VocabularyStore = VocabularyStore.shared,
    account: FarmAccount = FarmAccount.shared,
    outbox: ContributionOutbox = ContributionOutbox.shared,
    popToRoot: () -> Unit = {},
    onDismiss: () -> Unit = {},
) {
    val scope = rememberCoroutineScope()
    var index by remember { mutableIntStateOf(startIndex) }
    var dragOffset by remember { mutableDoubleStateOf(0.0) }
    // The axis a drag committed to on its first movement: a vertical one scrolls the page and never pages, a
    // horizontal one pages and stops the page's scroll (`NameClipPage`'s `isPaging`).
    var dragAxis by remember { mutableStateOf<Orientation?>(null) }
    // Whether the touch under way, or the one just lifted, is a drag the pager has read: the card's tap asks, and
    // lets it be. It outlives `dragAxis` until the lift's own dispatch is over, since the card's tap reads that lift
    // after the pager has.
    val touch = remember { TouchState() }
    var draft by remember { mutableStateOf("") }
    var isFieldFocused by remember { mutableStateOf(false) }
    var screenSize by remember { mutableStateOf(CGSize.zero) }
    var expandTarget by remember { mutableStateOf<ExpandTarget?>(null) }
    var hiddenItemID by remember { mutableStateOf<UUID?>(null) }
    var contribution by remember { mutableStateOf<ContributionPlan?>(null) }
    // Whether the contribution sheet opens on the offer to contribute (`ContributionSheet`'s `invites`).
    var invitesToContribute by remember { mutableStateOf(false) }
    var isShowingContribution by remember { mutableStateOf(false) }
    val verticalBar = LocalVerticalBar.current
    val latestDismiss by rememberUpdatedState(onDismiss)

    val clips = viewModel.clipsToName
    val isLast = index >= clips.size - 1
    val cardSide = NameClipsLayout.cardSide(screenSize)

    /** A name typed and left without pressing return still counts as given. */
    fun commitDraft() {
        val current = viewModel.clipsToName
        if (index !in current.indices || draft.isBlank()) return
        viewModel.addName(draft, LabelOrigin.typed, current[index].id)
        draft = ""
    }

    /**
     * Where a swipe lands, and the bar's Previous / Next and the card's Previous clip / Next clip: commits what is
     * typed to the clip being left, then slides to [target].
     */
    fun go(target: Int) {
        if (target !in viewModel.clipsToName.indices) return
        commitDraft()
        index = target
        dragOffset = 0.0
    }

    /** Hands the card its tap back once the lift that ended the drag has passed it by. */
    fun releaseTouch() {
        scope.launch { touch.isDragged = false }
    }

    /** The menu's "Remove this clip": discards the clip on screen outright; the clip after it slides into its place. */
    fun removeCurrentClip() {
        val current = viewModel.clipsToName
        if (index !in current.indices) return
        draft = ""
        viewModel.delete(current[index].id)
    }

    /** "+": a new clip over the first seconds of the video, which the editor trims; the pager slides to it. */
    fun addClip() {
        commitDraft()
        scope.launch {
            viewModel.addClip()
            index = max(viewModel.clipsToName.size - 1, 0)
            dragOffset = 0.0
        }
    }

    fun open(item: ClipListItem, frame: CGRect, thumbnail: Bitmap?, loopTime: TimeInterval?) {
        commitDraft()
        isFieldFocused = false
        SystemTransition.present {
            expandTarget = ExpandTarget(
                id = item.id,
                sourceFrame = frame,
                sourceTime = loopTime ?: ((item.window.startTime + item.window.endTime) / 2),
                thumbnail = thumbnail,
                source = viewModel.editorSource(item),
            )
        }
    }

    fun back() {
        if (viewModel.isSaving) return
        commitDraft()
        onDismiss()
    }

    /**
     * The save, then back to Home, by way of the contribution sheet when it asks or offers first
     * ([ClipListViewModel.saveClips]).
     */
    fun save() {
        commitDraft()
        isFieldFocused = false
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

    OnValueChange(clips.size) { count ->
        // With no clip left there is nothing to name: the list says so instead.
        if (count <= 0) {
            latestDismiss()
            return@OnValueChange
        }
        // A discarded last clip leaves its neighbour current, sliding in from the side.
        if (index >= count) index = count - 1
    }
    LaunchedEffect(Unit) { vocabulary.refreshIfStale() }
    BackHandler { back() }

    Box(modifier.fillMaxSize()) {
        VerticalBarColumnOverlay(
            bar = verticalBar,
            // Back, add, then the menu, as the bar reads from its leading item.
            controls = {
                ClipBackButton(label = "Back to all clips", tag = "name-clips-back", isEnabled = !viewModel.isSaving) {
                    back()
                }
                ClipHeaderIconButton(
                    icon = Icons.Filled.Add,
                    label = "Add clip",
                    tag = "add-clip",
                    isEnabled = !viewModel.isSaving,
                    action = ::addClip,
                )
                if (clips.isNotEmpty()) MoreMenu(isEnabled = !viewModel.isSaving, remove = ::removeCurrentClip)
            },
        ) {
            Column(Modifier.fillMaxSize()) {
                ClipScreenHeader(
                    title = NameClipsView.title(index, clips.size),
                    leading = {
                        if (verticalBar == null) {
                            ClipBackButton(
                                label = "Back to all clips",
                                tag = "name-clips-back",
                                isEnabled = !viewModel.isSaving,
                            ) { back() }
                        }
                    },
                    trailing = {
                        if (verticalBar == null) {
                            ClipHeaderIconButton(
                                icon = Icons.Filled.Add,
                                label = "Add clip",
                                tag = "add-clip",
                                isEnabled = !viewModel.isSaving,
                                action = ::addClip,
                            )
                            if (clips.isNotEmpty()) {
                                // Two circles rather than one shared capsule.
                                Spacer(Modifier.width(8.dp))
                                MoreMenu(isEnabled = !viewModel.isSaving, remove = ::removeCurrentClip)
                            }
                        }
                    },
                )
                // The card's size is worked out from this measurement of the page above the bottom bar, which ignores
                // the keyboard and holds still while the name field has focus (`NameClipsLayout.acceptsMeasurement`):
                // the keyboard scrolls the page instead of resizing the card.
                val density = LocalDensity.current.density
                Box(
                    Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .onSizeChanged { size ->
                            val measured = CGSize(size.width / density.toDouble(), size.height / density.toDouble())
                            if (NameClipsLayout.acceptsMeasurement(measured, screenSize, isFieldFocused)) {
                                screenSize = measured
                            }
                        },
                ) {
                    // Only for as long as the pop back to the list takes, once the last clip is removed: nothing.
                    if (clips.isNotEmpty()) {
                        Pager(
                            clips = clips,
                            index = index,
                            dragOffset = dragOffset,
                            isFollowingFinger = dragAxis == Orientation.Horizontal,
                            gesture = PagerGesture(
                                onAxis = { axis ->
                                    dragAxis = axis
                                    touch.isDragged = true
                                },
                                onMove = { translation ->
                                    dragOffset = BrowseSwipe.pageOffset(
                                        translation,
                                        hasPrevious = index > 0,
                                        hasNext = index < viewModel.clipsToName.size - 1,
                                    )
                                },
                                onEnd = { axis, translation, predicted ->
                                    dragAxis = null
                                    releaseTouch()
                                    if (axis == Orientation.Horizontal) {
                                        val direction = BrowseSwipe.commit(
                                            translation = translation,
                                            predictedTranslation = predicted,
                                            hasPrevious = index > 0,
                                            hasNext = index < viewModel.clipsToName.size - 1,
                                        )
                                        when (direction) {
                                            BrowseSwipe.Direction.next -> go(index + 1)
                                            BrowseSwipe.Direction.previous -> go(index - 1)
                                            null -> dragOffset = 0.0
                                        }
                                    }
                                },
                                // A drag the system took puts the page back and gives the page its scroll back.
                                onTaken = {
                                    if (dragAxis != null) {
                                        releaseTouch()
                                        dragAxis = null
                                        dragOffset = 0.0
                                    }
                                },
                            ),
                            modifier = Modifier
                                .fillMaxSize()
                                .imePadding(),
                        ) { offset, item ->
                            val isCurrent = offset == index
                            NameClipPage(
                                item = item,
                                cardSide = cardSide,
                                viewModel = viewModel,
                                vocabulary = vocabulary.current,
                                draft = if (isCurrent) draft else "",
                                onDraftChange = { if (isCurrent) draft = it },
                                isFieldFocused = isFieldFocused,
                                onIsFieldFocusedChange = { isFieldFocused = it },
                                isCurrent = isCurrent,
                                isCardPlaying = isCurrent && expandTarget == null && !viewModel.isSaving &&
                                    !isShowingContribution,
                                isCardHidden = hiddenItemID == item.id,
                                isPaging = dragAxis == Orientation.Horizontal,
                                isCardTapEnabled = { !touch.isDragged },
                                commitDraft = ::commitDraft,
                                openEditor = { frame, thumbnail, loopTime -> open(item, frame, thumbnail, loopTime) },
                                goToPrevious = if (isCurrent && index > 0) ({ go(index - 1) }) else null,
                                goToNext = if (isCurrent && !isLast) ({ go(index + 1) }) else null,
                            )
                        }
                    }
                }
                // The keyboard is up while the name field has focus: the bar gives its room to the naming controls,
                // and comes back once the keyboard goes.
                if (!isFieldFocused && clips.isNotEmpty()) {
                    PagingBar(
                        hasPrevious = index > 0,
                        isLast = isLast,
                        isSaving = viewModel.isSaving,
                        saveValue = ClipListAccessibility.saveClipsValue(
                            viewModel.unsavedClipCount,
                            viewModel.savesOriginal,
                        ),
                        previous = { go(index - 1) },
                        next = { go(index + 1) },
                        save = ::save,
                    )
                }
            }
        }
        if (viewModel.isSaving) SavingOverlay()
    }

    ErrorAlert(
        title = "Couldn't save clips",
        message = viewModel.saveFailureMessage,
        onMessageChange = { viewModel.saveFailureMessage = it },
    )
    expandTarget?.let { target ->
        // The card's destination: the full editor, which the container flies open from the card's own frame and
        // closes back into it. The cover shows this screen through while the card and scrim animate.
        FullScreenCover {
            ClipExpansionContainer(
                sourceFrame = target.sourceFrame,
                sourceTime = target.sourceTime,
                thumbnail = target.thumbnail,
                source = target.source,
                onCommit = { result -> viewModel.applyEditorResult(result, target.id) },
                onFlightStarted = { hiddenItemID = target.id },
                onDismiss = {
                    expandTarget = null
                    hiddenItemID = null
                },
            )
        }
    }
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
}

/** [NameClipsView]'s statics. */
object NameClipsView {
    /** The slide a page change plays: the swipe's settle, the bar's buttons, a clip added or removed. */
    val slide: AnimationCurve get() = AnimationCurve.easeInOut(0.3)

    /** How far a touch travels, in dp, before the pager reads it as a drag (`DragGesture(minimumDistance: 20)`). */
    const val minimumDragDistance: CGFloat = 20.0

    /** The header's title: "2 of 4", or "Clips" with none left. */
    fun title(index: Int, count: Int): String = if (count == 0) "Clips" else "${index + 1} of $count"

    /** The axis a drag that has moved ([dx], [dy]) commits to: horizontal only when it went more across than down. */
    fun dragAxis(dx: CGFloat, dy: CGFloat): Orientation = if (abs(dx) > abs(dy)) {
        Orientation.Horizontal
    } else {
        Orientation.Vertical
    }
}

/**
 * The tapped card's presentation target, snapshotted at tap time: the editor's commit replaces the item before the
 * container's own close animation finishes. [sourceTime] is the frame the card was showing at the tap, in asset time
 * ([ClipExpansionContainer]'s `sourceTime`).
 */
private data class ExpandTarget(
    val id: UUID,
    val sourceFrame: CGRect,
    val sourceTime: TimeInterval,
    val thumbnail: Bitmap?,
    val source: ClipEditorSource,
)

private class TouchState {
    var isDragged = false
}

/** What the pager's drag reports: the axis it commits to, its moves (dp across), and its end or its being taken. */
private class PagerGesture(
    val onAxis: (Orientation) -> Unit,
    val onMove: (CGFloat) -> Unit,
    val onEnd: (axis: Orientation, translation: CGFloat, predicted: CGFloat) -> Unit,
    val onTaken: () -> Unit,
)

/**
 * The clips side by side, the current one and its two neighbours composed, each offset by its distance from the
 * current one plus the drag. A page follows the finger as it is dragged, and slides with [NameClipsView.slide] to
 * wherever a settle, a button or a clip added or removed puts it.
 *
 * The drag is read before the pages see it (the initial pass), so a lift that turns a touch into a swipe is the
 * pager's before the card's tap reads it; a horizontal drag is consumed from then on, so neither the card's tap nor
 * the page's scroll takes it.
 */
@Composable
private fun Pager(
    clips: List<ClipListItem>,
    index: Int,
    dragOffset: CGFloat,
    isFollowingFinger: Boolean,
    gesture: PagerGesture,
    modifier: Modifier = Modifier,
    page: @Composable (Int, ClipListItem) -> Unit,
) {
    val latestGesture by rememberUpdatedState(gesture)
    BoxWithConstraints(
        modifier
            .clipToBounds()
            .pointerInput(Unit) {
                val minimumDistance = NameClipsView.minimumDragDistance.toFloat() * density
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    val tracker = VelocityTracker()
                    tracker.addPosition(down.uptimeMillis, down.position)
                    var axis: Orientation? = null
                    var didEnd = false
                    try {
                        while (true) {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            tracker.addPosition(change.uptimeMillis, change.position)
                            val translation = change.position - down.position
                            if (axis == null && translation.getDistance() >= minimumDistance) {
                                val committed = NameClipsView.dragAxis(
                                    dx = translation.x.toDouble(),
                                    dy = translation.y.toDouble(),
                                )
                                axis = committed
                                latestGesture.onAxis(committed)
                            }
                            if (axis == Orientation.Horizontal) {
                                change.consume()
                                latestGesture.onMove((translation.x / density).toDouble())
                            }
                            if (!change.pressed) {
                                didEnd = true
                                axis?.let { committed ->
                                    val across = (translation.x / density).toDouble()
                                    val velocity = (tracker.calculateVelocity().x / density).toDouble()
                                    latestGesture.onEnd(
                                        committed,
                                        across,
                                        ClipExpansionContainer.predictedEndTranslation(across, velocity),
                                    )
                                }
                                break
                            }
                        }
                    } finally {
                        if (axis != null && !didEnd) latestGesture.onTaken()
                    }
                }
            },
    ) {
        val width = maxWidth.value.toDouble()
        for ((offset, item) in clips.withIndex()) {
            if (abs(offset - index) > 1) continue
            key(item.id) {
                SlidingPage(
                    targetX = (offset - index) * width + dragOffset,
                    isFollowingFinger = isFollowingFinger,
                    width = width,
                ) {
                    page(offset, item)
                }
            }
        }
    }
}

/**
 * One page at [targetX] dp across: drawn there at once while the finger drags it, and slid there otherwise. A change
 * of the pager's own width (the window resized) moves it at once too.
 */
@Composable
private fun SlidingPage(targetX: CGFloat, isFollowingFinger: Boolean, width: CGFloat, content: @Composable () -> Unit) {
    val x = remember { Animatable(targetX.toFloat()) }
    val laidOutWidth = remember { doubleArrayOf(width) }
    LaunchedEffect(targetX, isFollowingFinger, width) {
        if (isFollowingFinger || width != laidOutWidth[0]) {
            laidOutWidth[0] = width
            x.snapTo(targetX.toFloat())
        } else {
            x.animateTo(targetX.toFloat(), NameClipsView.slide.spec())
        }
    }
    val following by rememberUpdatedState(isFollowingFinger)
    val target by rememberUpdatedState(targetX)
    Box(
        Modifier
            .fillMaxSize()
            .graphicsLayer {
                val position = if (following) target.toFloat() else x.value
                translationX = position * density
            },
    ) {
        content()
    }
}

@Composable
private fun MoreMenu(isEnabled: Boolean, remove: () -> Unit) {
    ClipHeaderMenu(
        icon = Icons.Filled.MoreHoriz,
        label = "More",
        tag = "name-clips-more",
        isEnabled = isEnabled,
        itemTitle = "Remove this clip",
        itemIcon = Icons.Outlined.Delete,
        itemTag = "remove-clip",
        onItem = remove,
    )
}

/**
 * Previous in the leading corner and Next in the trailing one, playing the swipe's slide. The first clip has no
 * Previous; the last clip's trailing button is "Save Clips" instead. The trailing button holds its corner whether or
 * not Previous is there.
 */
@Composable
private fun PagingBar(
    hasPrevious: Boolean,
    isLast: Boolean,
    isSaving: Boolean,
    saveValue: String,
    previous: () -> Unit,
    next: () -> Unit,
    save: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .surfaceMaterial(SurfaceMaterial.thin)
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))
            .padding(16.dp),
    ) {
        if (hasPrevious) {
            PagingBarButton(
                title = "Previous",
                isProminent = false,
                modifier = Modifier
                    .widthIn(min = 88.dp)
                    .testTag("name-clips-previous"),
                action = previous,
            )
        }
        Spacer(Modifier.weight(1f))
        if (isLast) {
            PagingBarButton(
                title = "Save Clips",
                isProminent = true,
                isEnabled = !isSaving,
                // What Save Clips commits to, read after its label: how many clips it writes, and a draft's take
                // when it saves that too.
                modifier = Modifier
                    .widthIn(min = 88.dp)
                    .semantics { stateDescription = saveValue }
                    .testTag("name-clips-save"),
                action = save,
            )
        } else {
            PagingBarButton(
                title = "Next",
                isProminent = true,
                modifier = Modifier
                    .widthIn(min = 88.dp)
                    .testTag("name-clips-next"),
                action = next,
            )
        }
    }
}
