package com.hoiekim.turnip.profile

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.snap
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.input.pointer.util.addPointerInputChange
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.hoiekim.turnip.app.ProfileScreenShape
import com.hoiekim.turnip.app.StatusCornerRow
import com.hoiekim.turnip.app.VerticalBarSlotControls
import com.hoiekim.turnip.contribution.LabelOrigin
import com.hoiekim.turnip.contribution.VocabularyStore
import com.hoiekim.turnip.designsystem.AnimationCurve
import com.hoiekim.turnip.designsystem.ErrorAlert
import com.hoiekim.turnip.designsystem.PrimaryActionBar
import com.hoiekim.turnip.designsystem.ScrimIconButton
import com.hoiekim.turnip.designsystem.TurnipTheme
import com.hoiekim.turnip.foundation.CGFloat
import com.hoiekim.turnip.foundation.CGPoint
import com.hoiekim.turnip.foundation.CGSize
import com.hoiekim.turnip.media.VideoGravity
import com.hoiekim.turnip.nameclips.ClipNamingActions
import com.hoiekim.turnip.nameclips.ClipNamingFields
import com.hoiekim.turnip.nameclips.NameClipsLayout
import com.hoiekim.turnip.nameclips.namingFieldsAboveKeyboard
import com.hoiekim.turnip.personalization.PersonalLayer
import com.hoiekim.turnip.processing.BrowseSwipe
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.util.UUID
import kotlin.math.abs
import kotlin.math.min

/**
 * "Needs a name" (`docs/PROFILE_DESIGN.md` §4.1, `docs/UIUX.md` § "Name Clips"): Name Clips' naming for clips already
 * saved without names. One clip at a time on a looping card, the same naming controls under it, and "Skip" / "Next"
 * paging with the same slide a swipe plays. The clips are already in the gallery, so there is no save: names go to the
 * clip library as they are given, and the last clip's button is "Done".
 *
 * Pages through the clips that needed a name when it opened, so a clip named here stays on screen rather than leaving
 * the pager under the user's finger. The pager owns every horizontal drag; the back chevron (and system Back) is the
 * only way back. The trash across from it removes the clip on screen from the Profile, asking first whether its video
 * leaves the gallery too, and the next clip takes its place.
 *
 * [shape] is the phone's shape ([ProfileScreenShape]): with a vertical bar the top controls go down it instead, and
 * with the status UI's corner block the trash goes in a row under the bar beside it.
 */
@Composable
fun LibraryNamingView(
    clipIDs: List<UUID>,
    library: ClipLibrary,
    vocabulary: VocabularyStore,
    close: () -> Unit,
    shape: ProfileScreenShape,
    modifier: Modifier = Modifier,
) {
    var index by remember { mutableIntStateOf(0) }
    var dragOffset by remember { mutableDoubleStateOf(0.0) }
    var dragAxis by remember { mutableStateOf<Orientation?>(null) }
    var settle by remember { mutableStateOf(BrowseSwipe.Settle()) }
    var draft by remember { mutableStateOf("") }
    var isFieldFocused by remember { mutableStateOf(false) }
    var screenSize by remember { mutableStateOf(CGSize.zero) }
    var removalPrompt by remember { mutableStateOf<LibraryClipRemovalPrompt?>(null) }
    var removalFailure by remember { mutableStateOf<String?>(null) }
    val verticalBar = shape.verticalBar
    val statusCorner = shape.statusCorner
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current

    // From the keyboard's show until its hide has finished: the keyboard leaves after focus does — a swipe or return
    // on an empty field drops focus and brings the bar back while the keyboard is still going — so the card holds
    // its size until the keyboard has gone.
    val ime = WindowInsets.ime
    val isKeyboardShown by remember(ime, density) { derivedStateOf { ime.getBottom(density) > 0 } }

    /** A clip deleted elsewhere meanwhile drops out. */
    fun currentClips(): List<LibraryClip> = clipIDs.mapNotNull { library.clip(it) }
    val clips = currentClips()
    val isLast = index >= clips.size - 1
    val cardSide = NameClipsLayout.cardSide(screenSize)
    val currentClip = clips.getOrNull(index)

    /** A name typed and left without pressing return still counts as given. */
    fun commitDraft() {
        val clip = currentClips().getOrNull(index) ?: return
        if (draft.isBlank()) return
        library.addName(draft, LabelOrigin.typed, clip.id)
        draft = ""
    }

    /** The one entry point the swipe and the button share: commits what is typed, then slides to [target]. */
    fun go(target: Int) {
        if (target !in currentClips().indices) return
        commitDraft()
        settle = settle.play(LibraryNamingView.slide) {
            index = target
            dragOffset = 0.0
        }
    }

    fun back() {
        commitDraft()
        close()
    }

    /**
     * Removes the clip the trash was tapped on, the one on screen. The clips after it close up, so the next one slides
     * into its place, or the one before when it was the last; with none left the screen goes back. What was typed for
     * it goes with it.
     */
    fun remove(removed: List<LibraryClip>, alsoFromPhotos: Boolean) {
        scope.launch {
            try {
                if (!LibraryClipRemoval(library).remove(removed, alsoFromPhotos)) return@launch
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                removalFailure = error.localizedMessage ?: error.toString()
                return@launch
            }
            draft = ""
            val remaining = currentClips()
            if (remaining.isEmpty()) {
                close()
                return@launch
            }
            settle = settle.play(LibraryNamingView.slide) {
                index = LibraryNamingView.indexAfterRemoval(index, remaining.size)
                dragOffset = 0.0
            }
        }
    }

    fun actions(id: UUID) = ClipNamingActions(
        add = { name, origin -> library.addName(name, origin, id) },
        remove = { name -> library.removeName(name, id) },
        replace = { name, canonical -> library.replaceName(name, canonical, id) },
        setIsMe = { isMe ->
            // As on Name Clips, a choice on a video's first clip here carries to its later clips here that still read
            // the way the first one did.
            val clip = library.clip(id)
            if (clip != null) {
                LibraryNamingView.isMeFollowers(currentClips(), clip).forEach { library.setIsMe(isMe, it.id) }
                library.setIsMe(isMe, id)
            }
        },
    )

    val backButton: @Composable () -> Unit = {
        ProfileBackButton(accessibilityLabel = "Back to Profile", testTag = "needs-a-name-back", action = ::back)
    }
    val removeButton: @Composable () -> Unit = {
        ScrimIconButton(
            systemImage = Icons.Outlined.Delete,
            accessibilityLabel = "Remove clip",
            modifier = Modifier.testTag("needs-a-name-remove"),
        ) {
            removalPrompt = currentClips().getOrNull(index)?.let { LibraryClipRemovalPrompt(clips = listOf(it)) }
        }
    }

    BackHandler(onBack = ::back)
    VerticalBarSlotControls(slot = shape.controls, key = clips.isEmpty()) { isEmpty ->
        backButton()
        if (!isEmpty) removeButton()
    }

    fun dragChanged(translation: CGPoint): Boolean {
        if (dragAxis == null) {
            dragAxis = if (abs(translation.x) > abs(translation.y)) Orientation.Horizontal else Orientation.Vertical
        }
        if (dragAxis != Orientation.Horizontal) return false
        dragOffset = BrowseSwipe.pageOffset(translation.x, hasPrevious = index > 0, hasNext = !isLast)
        return true
    }

    fun dragEnded(translation: CGPoint, predicted: CGPoint) {
        if (dragAxis != Orientation.Horizontal) return
        val direction = BrowseSwipe.commit(
            translation = translation.x,
            predictedTranslation = predicted.x,
            hasPrevious = index > 0,
            hasNext = !isLast,
        )
        when (direction) {
            BrowseSwipe.Direction.next -> go(index + 1)
            BrowseSwipe.Direction.previous -> go(index - 1)
            null -> settle = settle.play(LibraryNamingView.slide) { dragOffset = 0.0 }
        }
    }

    val onDragChanged by rememberUpdatedState(::dragChanged)
    val onDragEnded by rememberUpdatedState(::dragEnded)

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(Color.Black)
            // This screen gets the keyboard as a smaller page, as iOS's does.
            .imePadding()
            .testTag("needs-a-name-screen"),
    ) {
        // None on a vertical bar, where the items go down it, and no trash beside the status UI's corner block, which
        // goes under the bar instead.
        ProfileScreenBar(
            title = if (clips.isEmpty()) "" else "${index + 1} of ${clips.size}",
            navigationIcon = { if (verticalBar == null) backButton() },
            actions = { if (verticalBar == null && clips.isNotEmpty() && statusCorner == null) removeButton() },
        )
        Box(Modifier.weight(1f)) {
            StatusCornerRow(corner = if (clips.isEmpty()) null else statusCorner, controls = { removeButton() }) {
                Box(
                    Modifier
                        .fillMaxSize()
                        .onSizeChanged { pixels ->
                            val size = CGSize(
                                pixels.width / density.density.toDouble(),
                                pixels.height / density.density.toDouble(),
                            )
                            val isTyping = isFieldFocused || isKeyboardShown
                            if (NameClipsLayout.acceptsMeasurement(size, screenSize, isTyping)) screenSize = size
                        },
                ) {
                    if (clips.isEmpty()) {
                        Text(
                            "Every clip has a name.",
                            style = TurnipTheme.typography.subheadline,
                            color = TurnipTheme.colors.secondary,
                            modifier = Modifier.align(Alignment.Center),
                        )
                    } else {
                        SlidingPages(
                            items = clips,
                            key = { it.id },
                            index = index,
                            dragOffset = dragOffset,
                            settle = settle,
                            modifier = Modifier
                                .fillMaxSize()
                                .clipToBounds()
                                .pointerInput(Unit) {
                                    detectSimultaneousDrag(
                                        onChanged = { onDragChanged(it) },
                                        onEnded = { translation, predicted -> onDragEnded(translation, predicted) },
                                        onTouchEnded = { dragAxis = null },
                                    )
                                },
                        ) { clip, isCurrent ->
                            NamingPage(
                                clip = clip,
                                isCurrent = isCurrent,
                                cardSide = cardSide,
                                cardLabel = "Clip ${index + 1} of ${clips.size}",
                                library = library,
                                vocabulary = vocabulary,
                                draft = if (isCurrent) draft else "",
                                onDraftChange = { if (isCurrent) draft = it },
                                isFieldFocused = isCurrent && isFieldFocused,
                                onIsFieldFocusedChange = { if (isCurrent) isFieldFocused = it },
                                commitDraft = ::commitDraft,
                                actions = actions(clip.id),
                            )
                        }
                    }
                }
            }
        }
        // As on Name Clips, the bar gives its room to the naming controls while the name field has focus, and comes
        // back once the keyboard goes.
        if (clips.isNotEmpty() && !isFieldFocused) {
            PrimaryActionBar(
                title = LibraryNamingView.primaryTitle(isLast = isLast, clip = currentClip, draft = draft),
                modifier = Modifier.testTag("needs-a-name-primary"),
            ) {
                if (isLast) {
                    commitDraft()
                    close()
                } else {
                    go(index + 1)
                }
            }
        }
    }

    LibraryClipRemovalDialog(prompt = removalPrompt, onPromptChange = { removalPrompt = it }, remove = ::remove)
    ErrorAlert(title = "Couldn't delete the video", message = removalFailure, onMessageChange = { removalFailure = it })
}

/** One clip's page: its looping card at the screen's fixed size, and the naming controls under it, scrolling. */
@Composable
private fun NamingPage(
    clip: LibraryClip,
    isCurrent: Boolean,
    cardSide: CGFloat,
    cardLabel: String,
    library: ClipLibrary,
    vocabulary: VocabularyStore,
    draft: String,
    onDraftChange: (String) -> Unit,
    isFieldFocused: Boolean,
    onIsFieldFocusedChange: (Boolean) -> Unit,
    commitDraft: () -> Unit,
    actions: ClipNamingActions,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = NameClipsLayout.horizontalInset.dp)
            .padding(top = 8.dp, bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        LibraryClipPlayer(
            clip = clip,
            videoGravity = VideoGravity.resizeAspectFill,
            isActive = isCurrent,
            modifier = Modifier
                .size(cardSide.dp)
                .clip(RoundedCornerShape(12.dp))
                .semantics {
                    contentDescription = cardLabel
                    isTraversalGroup = true
                },
        )
        ClipNamingFields(
            names = clip.names,
            isMe = clip.isMe,
            suggested = PersonalLayer.shared
                .suggestions(clip, used = library.namesUsed(clip))
                .withRecent(library.recentNames),
            vocabulary = vocabulary.current,
            draft = draft,
            onDraftChange = onDraftChange,
            isFieldFocused = isFieldFocused,
            onIsFieldFocusedChange = onIsFieldFocusedChange,
            isEnabled = isCurrent,
            commitDraft = commitDraft,
            actions = actions,
            modifier = Modifier
                .fillMaxWidth()
                .namingFieldsAboveKeyboard(
                    isFieldFocused = isFieldFocused,
                    isCurrent = isCurrent,
                    namesCount = clip.names.size,
                )
                .padding(bottom = 8.dp),
        )
    }
}

/** [LibraryNamingView]'s statics: its slide, and the decisions its buttons and its trash make. */
object LibraryNamingView {
    /** The slide a page turn and a removal play. */
    internal val slide: AnimationSpec<Float> = AnimationCurve.easeInOut(0.3).spec()

    /** "Done" on the last clip; otherwise "Next" once the clip has a name or one is typed, else "Skip". */
    fun primaryTitle(isLast: Boolean, clip: LibraryClip?, draft: String): String {
        if (isLast) return "Done"
        val hasName = clip != null && !(clip.names.isEmpty() && draft.isBlank())
        return if (hasName) "Next" else "Skip"
    }

    /**
     * The clips a who's-in-it choice on [clip] carries to: on a video's first clip among [clips], its later clips there
     * that still read the way it did; none on any other clip.
     */
    fun isMeFollowers(clips: List<LibraryClip>, clip: LibraryClip): List<LibraryClip> {
        val sameVideo = clips.filter { it.sourceAssetID == clip.sourceAssetID }
        if (sameVideo.firstOrNull()?.id != clip.id) return emptyList()
        return sameVideo.drop(1).filter { it.isMe == clip.isMe }
    }

    /** Where the pager lands once a removal leaves [remaining] clips: the same place, or the last clip. */
    fun indexAfterRemoval(index: Int, remaining: Int): Int = min(index, remaining - 1)
}

// The pagers the Profile's screens share

/**
 * The pages of a pager that slides by offset, as Needs a name's and the Clip view's do: the page at [index] and its
 * neighbors, side by side, followed by [dragOffset] (dp) while a drag is in progress. A change of [settle] slides
 * every page from where it was drawn to where it now belongs with the settle's animation — a page turn, a spring back,
 * or a removal closing the pages up — so a page keeps its place on screen through a change of the list under it.
 */
@Composable
internal fun <T> SlidingPages(
    items: List<T>,
    key: (T) -> Any,
    index: Int,
    dragOffset: CGFloat,
    settle: BrowseSwipe.Settle,
    modifier: Modifier = Modifier,
    page: @Composable (item: T, isCurrent: Boolean) -> Unit,
) {
    BoxWithConstraints(modifier) {
        val width = maxWidth.value.toDouble()
        items.forEachIndexed { offset, item ->
            if (abs(offset - index) <= 1) {
                key(key(item)) {
                    val target = ((offset - index) * width + dragOffset).toFloat()
                    SlidingPage(target = target, settle = settle, width = maxWidth, height = maxHeight) {
                        page(item, offset == index)
                    }
                }
            }
        }
    }
}

/**
 * One page of [SlidingPages] at [target] (dp from the pager's leading edge). It follows [target] directly, except
 * that a new [settle] holds it where it was last laid out until the settle's slide starts from there.
 */
@Composable
private fun SlidingPage(
    target: Float,
    settle: BrowseSwipe.Settle,
    width: Dp,
    height: Dp,
    content: @Composable () -> Unit,
) {
    val position = remember { Animatable(target) }
    val lastLaidOut = remember { floatArrayOf(target) }
    var seenSettle by remember { mutableStateOf(settle) }
    val latestTarget by rememberUpdatedState(target)
    LaunchedEffect(settle) {
        if (settle == seenSettle) return@LaunchedEffect
        position.snapTo(lastLaidOut[0])
        seenSettle = settle
        position.animateTo(latestTarget, settle.animation ?: snap())
    }
    Box(
        Modifier
            .size(width, height)
            .offset {
                val x = when {
                    position.isRunning -> position.value
                    settle != seenSettle -> lastLaidOut[0]
                    else -> target
                }
                lastLaidOut[0] = x
                IntOffset(x.dp.roundToPx(), 0)
            },
    ) {
        content()
    }
}

/**
 * SwiftUI's `DragGesture(minimumDistance:)` attached with `.simultaneousGesture`: it reads the drag whether or not the
 * views under it handle it too. [onChanged] gets the translation from the touch-down point (dp) once the touch has
 * moved [minimumDistance], and returns whether the drag is the pager's, which then takes the move from the views
 * under it (a button the drag started on no longer fires); [onEnded] gets the translation and the predicted end
 * translation as the finger lifts; [onTouchEnded] runs once the touch is over however it ended, as a `@GestureState`
 * resets.
 */
internal suspend fun PointerInputScope.detectSimultaneousDrag(
    minimumDistance: Dp = 20.dp,
    onChanged: (translation: CGPoint) -> Boolean,
    onEnded: (translation: CGPoint, predictedEndTranslation: CGPoint) -> Unit,
    onTouchEnded: () -> Unit,
) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Main)
        val velocity = VelocityTracker()
        velocity.addPointerInputChange(down)
        val minimum = minimumDistance.toPx()
        var isActive = false
        fun Offset.inDp() = CGPoint(x.toDp().value.toDouble(), y.toDp().value.toDouble())
        try {
            while (true) {
                val event = awaitPointerEvent()
                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                velocity.addPointerInputChange(change)
                val translation = change.position - down.position
                if (!change.pressed) {
                    if (isActive) {
                        val released = velocity.calculateVelocity()
                        val predicted = CGPoint(
                            PagingDrag.predictedEndTranslation(translation.x.toDouble(), released.x.toDouble()),
                            PagingDrag.predictedEndTranslation(translation.y.toDouble(), released.y.toDouble()),
                        )
                        onEnded(translation.inDp(), Offset(predicted.x.toFloat(), predicted.y.toFloat()).inDp())
                    }
                    break
                }
                if (!isActive && translation.getDistance() >= minimum) isActive = true
                if (isActive && onChanged(translation.inDp())) change.consume()
            }
        } finally {
            if (isActive) onTouchEnded()
        }
    }
}

/** The pagers' drag arithmetic. */
internal object PagingDrag {
    /**
     * How far past its release point a flick is predicted to carry, in seconds of its release velocity: SwiftUI's
     * `predictedEndTranslation` reads a quarter of a second ahead.
     */
    const val predictionInterval: Double = 0.25

    /** Where a drag released at [translation] moving at [velocity] (per second) would have stopped. */
    fun predictedEndTranslation(translation: Double, velocity: Double): Double =
        translation + velocity * predictionInterval
}
