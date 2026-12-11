package com.hoiekim.turnip.profile

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.media3.exoplayer.ExoPlayer
import com.hoiekim.turnip.app.ProfileScreenShape
import com.hoiekim.turnip.app.VerticalBarSlotControls
import com.hoiekim.turnip.contribution.LabelOrigin
import com.hoiekim.turnip.contribution.VocabularyStore
import com.hoiekim.turnip.designsystem.ErrorAlert
import com.hoiekim.turnip.designsystem.PlaybackControlsPill
import com.hoiekim.turnip.designsystem.ScreenHeaderBand
import com.hoiekim.turnip.designsystem.ScrimIconButton
import com.hoiekim.turnip.designsystem.TurnipTheme
import com.hoiekim.turnip.designsystem.touchTarget
import com.hoiekim.turnip.designsystem.weight
import com.hoiekim.turnip.foundation.CGFloat
import com.hoiekim.turnip.foundation.CGPoint
import com.hoiekim.turnip.media.BareVideoPlayerView
import com.hoiekim.turnip.media.VideoScrubBar
import com.hoiekim.turnip.nameclips.ClipNamingActions
import com.hoiekim.turnip.nameclips.ClipNamingFields
import com.hoiekim.turnip.personalization.PersonalLayer
import com.hoiekim.turnip.processing.BrowseSwipe
import com.hoiekim.turnip.trickdetection.ClipDurationFormatter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.UUID
import kotlin.math.abs
import kotlin.math.min

/**
 * The Clip view (`docs/PROFILE_DESIGN.md` §5.2): plays a saved clip full screen the way Home plays a video — the
 * picture fit to the screen over black, Home's scrub bar over the bottom — and swipes sideways to the clip before or
 * after it in its trick's grid. A swipe up, or a tap on the names over the bar, brings up the clip's names and who is
 * in it for editing, with its date. The trash deletes the clip from the library, asking whether its video leaves the
 * gallery too, and the next clip takes its place. Its window and framing are what export made of them and can't change
 * here.
 *
 * Pages through the grid's clips as they were when it opened, so a clip renamed here stays on screen rather than
 * leaving the pager under the user's finger. The pager owns every horizontal drag, as Needs a name's does, so the back
 * chevron (and system Back) is the only way back. No bar at all, as on Processing: the video runs to the top of the
 * screen, and a drag that starts there reaches the pager.
 *
 * [close] pops back, also once the last clip is deleted. [shape] is the phone's shape ([ProfileScreenShape]): with a
 * vertical bar the top controls go down it instead.
 */
@Composable
fun LibraryClipView(
    clipID: UUID,
    among: List<UUID>,
    library: ClipLibrary,
    vocabulary: VocabularyStore,
    close: () -> Unit,
    shape: ProfileScreenShape,
    modifier: Modifier = Modifier,
) {
    /** The clip on screen, once a swipe or a delete has moved off [clipID]. */
    var currentID by remember { mutableStateOf<UUID?>(null) }
    var dragOffset by remember { mutableDoubleStateOf(0.0) }
    var settle by remember { mutableStateOf(BrowseSwipe.Settle()) }
    // Which way the drag in progress went first, read for the rest of it: sideways pages, up brings up the names.
    var dragAxis by remember { mutableStateOf<Orientation?>(null) }
    // Set by the scrub bar while a drag on its track is in progress, so that drag only scrubs.
    var isScrubbing by remember { mutableStateOf(false) }
    // Latches `isScrubbing` for the rest of the drag that saw it: the bar reports its scrub's end as the finger lifts,
    // which can reach the pager before its own end does.
    var dragWasScrub by remember { mutableStateOf(false) }
    // From a page turn until its slide has settled. A quick flick that lifts on the names button reaches the button
    // after the swipe has turned the page, and mustn't bring the names up too.
    var isTurningPage by remember { mutableStateOf(false) }
    var isShowingNames by remember { mutableStateOf(false) }
    var draft by remember { mutableStateOf("") }
    var removalPrompt by remember { mutableStateOf<LibraryClipRemovalPrompt?>(null) }
    var deleteFailure by remember { mutableStateOf<String?>(null) }
    val verticalBar = shape.verticalBar
    val scope = rememberCoroutineScope()

    /** The clips a swipe sideways reaches, any deleted meanwhile dropped. */
    fun currentClips(): List<LibraryClip> = LibraryClipView.clips(clipID, among, library.clips)
    fun shownID(): UUID = currentID ?: clipID

    val clips = currentClips()
    val index = clips.indexOfFirst { it.id == shownID() }.takeIf { it >= 0 }

    /** A name typed and left without pressing return still counts as given. */
    fun commitDraft() {
        if (draft.isBlank()) return
        library.addName(draft, LabelOrigin.typed, shownID())
        draft = ""
    }

    /**
     * The one way to another clip, for the swipe and TalkBack's actions alike: commits what is typed to the clip being
     * left, then slides to the clip at [target] in [clips].
     */
    fun go(target: Int, clips: List<LibraryClip>) {
        if (target !in clips.indices) return
        commitDraft()
        isTurningPage = true
        settle = settle.play(LibraryNamingView.slide) {
            currentID = clips[target].id
            dragOffset = 0.0
        }
        scope.launch {
            delay(LibraryClipView.slideMillis)
            isTurningPage = false
        }
    }

    fun springBack() {
        if (dragOffset == 0.0) return
        settle = settle.play(LibraryNamingView.slide) { dragOffset = 0.0 }
    }

    fun showNames() {
        if (isTurningPage || library.clip(shownID()) == null) return
        isShowingNames = true
    }

    fun back() {
        commitDraft()
        close()
    }

    /**
     * Removes the clip, after its video when that goes too. A video the gallery didn't delete — the user declined the
     * system's confirmation — keeps the clip as well, and the screen with it. Otherwise the clips after it close up, so
     * the next one slides into its place, or the one before when it was the last; with none left the screen goes back.
     */
    fun delete(removed: List<LibraryClip>, alsoFromPhotos: Boolean) {
        val position = currentClips().indexOfFirst { it.id == shownID() }.coerceAtLeast(0)
        scope.launch {
            try {
                if (!LibraryClipRemoval(library).remove(removed, alsoFromPhotos)) return@launch
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                deleteFailure = error.localizedMessage ?: error.toString()
                return@launch
            }
            draft = ""
            val remaining = currentClips()
            if (remaining.isEmpty()) {
                close()
                return@launch
            }
            settle = settle.play(LibraryNamingView.slide) {
                currentID = remaining[min(position, remaining.size - 1)].id
                dragOffset = 0.0
            }
        }
    }

    // A drag sideways carries the pages with it and, let go, turns to the clip before (right) or after (left) when it
    // went far or fast enough, by `BrowseSwipe`'s measure, or springs back; at either end of the grid it gives only a
    // little. A drag up as far or as fast brings up the names.
    fun dragChanged(translation: CGPoint): Boolean {
        val index = index ?: return false
        if (isScrubbing && !dragWasScrub) {
            dragWasScrub = true
            springBack()
        }
        if (dragWasScrub) return false
        if (dragAxis == null) {
            dragAxis = if (abs(translation.x) > abs(translation.y)) Orientation.Horizontal else Orientation.Vertical
        }
        if (dragAxis != Orientation.Horizontal) return false
        dragOffset = BrowseSwipe.pageOffset(
            translation.x,
            hasPrevious = index > 0,
            hasNext = index < clips.size - 1,
        )
        return true
    }

    fun dragEnded(translation: CGPoint, predicted: CGPoint) {
        val index = index ?: return
        val wasScrub = dragWasScrub
        val axis = dragAxis
        dragAxis = null
        dragWasScrub = false
        if (wasScrub) return
        if (axis == Orientation.Horizontal) {
            val direction = BrowseSwipe.commit(
                translation = translation.x,
                predictedTranslation = predicted.x,
                hasPrevious = index > 0,
                hasNext = index < clips.size - 1,
            )
            when (direction) {
                BrowseSwipe.Direction.next -> go(index + 1, clips)
                BrowseSwipe.Direction.previous -> go(index - 1, clips)
                null -> springBack()
            }
        } else if (axis == Orientation.Vertical && LibraryClipView.isSwipeUp(translation.y, predicted.y)) {
            showNames()
        }
    }

    // A drag whose end ran has already let go; one the system cancelled hasn't.
    fun touchEnded() {
        dragAxis = null
        dragWasScrub = false
        springBack()
    }

    val onDragChanged by rememberUpdatedState(::dragChanged)
    val onDragEnded by rememberUpdatedState(::dragEnded)
    val onTouchEnded by rememberUpdatedState(::touchEnded)
    val latestCommitDraft by rememberUpdatedState(::commitDraft)

    // The track's report can arrive after the pager has already moved the page: the scrub takes the drag over, and
    // the page goes back to rest under it.
    LaunchedEffect(isScrubbing) {
        if (isScrubbing && dragAxis != null && !dragWasScrub) {
            dragWasScrub = true
            springBack()
        }
    }
    DisposableEffect(Unit) { onDispose { latestCommitDraft() } }
    BackHandler(onBack = ::back)

    val backButton: @Composable () -> Unit = {
        ProfileBackButton(accessibilityLabel = "Back", testTag = "clip-view-back", action = ::back)
    }
    val deleteButton: @Composable () -> Unit = {
        ScrimIconButton(
            systemImage = Icons.Outlined.Delete,
            accessibilityLabel = "Delete Clip",
            modifier = Modifier.testTag("clip-view-delete"),
        ) {
            commitDraft()
            removalPrompt = library.clip(shownID())?.let { LibraryClipRemovalPrompt(clips = listOf(it)) }
        }
    }
    VerticalBarSlotControls(slot = shape.controls, key = index != null) { hasClip ->
        backButton()
        if (hasClip) deleteButton()
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color.Black)
            .testTag("clip-view"),
    ) {
        if (index != null) {
            SlidingPages(
                items = clips,
                key = { it.id },
                index = index,
                dragOffset = dragOffset,
                settle = settle,
                modifier = Modifier
                    .fillMaxSize()
                    // Beside the scrub bar's own drag on its track rather than over it, as on Processing:
                    // `isScrubbing` tells this one to let that drag be.
                    .pointerInput(Unit) {
                        detectSimultaneousDrag(
                            onChanged = { onDragChanged(it) },
                            onEnded = { translation, predicted -> onDragEnded(translation, predicted) },
                            onTouchEnded = { onTouchEnded() },
                        )
                    },
            ) { clip, isCurrent ->
                // The pages beside the current one wait off screen to slide in; nothing on them is the user's to
                // reach until they land.
                LibraryClipStage(
                    clip = clip,
                    isCurrent = isCurrent,
                    showNames = ::showNames,
                    onScrubbingChanged = { isScrubbing = it },
                    goToPrevious = if (isCurrent && index > 0) ({ go(index - 1, clips) }) else null,
                    goToNext = if (isCurrent && index < clips.size - 1) ({ go(index + 1, clips) }) else null,
                    modifier = Modifier
                        .allowsHitTesting(isCurrent)
                        .then(if (isCurrent) Modifier else Modifier.clearAndSetSemantics {}),
                )
            }
        } else {
            Text(
                "This clip is no longer in your Profile.",
                style = TurnipTheme.typography.subheadline,
                color = TurnipTheme.colors.secondary,
                modifier = Modifier.align(Alignment.Center),
            )
        }
        // Over the pager rather than in it, so they stay put while the pages slide under them.
        if (verticalBar == null) {
            ScreenHeaderBand(
                Modifier
                    .fillMaxWidth()
                    .windowInsetsPadding(
                        WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal),
                    ),
            ) {
                backButton()
                Spacer(Modifier.weight(1f))
                if (index != null) deleteButton()
            }
        }
    }

    if (isShowingNames) {
        // Swiped down, or tapped outside, it goes, keeping a name typed and left without pressing return.
        ModalBottomSheet(
            onDismissRequest = {
                isShowingNames = false
                commitDraft()
            },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = false),
            containerColor = TurnipTheme.colors.secondarySystemBackground,
        ) {
            LibraryClipNamesSheet(
                clipID = shownID(),
                library = library,
                vocabulary = vocabulary,
                draft = draft,
                onDraftChange = { draft = it },
                commitDraft = ::commitDraft,
            )
        }
    }
    LibraryClipRemovalDialog(prompt = removalPrompt, onPromptChange = { removalPrompt = it }, remove = ::delete)
    ErrorAlert(title = "Couldn't delete the video", message = deleteFailure, onMessageChange = { deleteFailure = it })
}

/** [LibraryClipView]'s statics: the clips it pages through, its swipe up, and what its pages say. */
object LibraryClipView {
    /** How long a page turn's slide takes, in milliseconds ([LibraryNamingView.slide]'s 0.3 s). */
    const val slideMillis: Long = 300

    /**
     * The clips a swipe sideways reaches: [among] (or [clipID] alone, when [among] lacks it), in that order, any no
     * longer in [libraryClips] dropped. Read on every frame of a drag, so the library is indexed once.
     */
    fun clips(clipID: UUID, among: List<UUID>, libraryClips: List<LibraryClip>): List<LibraryClip> {
        val byID = HashMap<UUID, LibraryClip>(libraryClips.size)
        for (clip in libraryClips) byID.putIfAbsent(clip.id, clip)
        return (if (among.contains(clipID)) among else listOf(clipID)).mapNotNull { byID[it] }
    }

    /**
     * Up by as much as a sideways drag needs to turn the page, or flicked up as far: the same distances Processing's
     * swipe down reads. [translation] and [predictedTranslation] are vertical, in dp, down positive.
     */
    fun isSwipeUp(translation: CGFloat, predictedTranslation: CGFloat): Boolean =
        -translation >= BrowseSwipe.commitDistance || -predictedTranslation >= BrowseSwipe.flickDistance

    /** "Cork + Hook"; a clip left without a name asks for one (`LibraryClipStage.title(of:)`). */
    fun title(clip: LibraryClip): String {
        if (clip.names.isEmpty()) return "Add a name"
        return clip.names.joinToString(" + ") { it.name }
    }

    /** The names sheet's line, "Recorded 27 Oct 2026, 3:41 PM · 1.5s": the locale's medium date and short time. */
    fun details(clip: LibraryClip, zone: ZoneId = ZoneId.systemDefault()): String {
        val date = DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)
            .withZone(zone)
            .format(clip.recordedAt)
        return "Recorded $date · ${ClipDurationFormatter.string(clip.duration)}"
    }
}

/**
 * One clip's page on the Clip view: the clip fit to the screen over black, its still until the first frame is ready,
 * and along the bottom its names over Home's scrub bar ([VideoScrubBar]). The clip plays with its sound and starts
 * over at its end, as Home's player does, though never on its own with Remove animations on. A page beside the
 * current one builds its player paused, and shows the bar's resting look in the bar's place, so the page that slides
 * in is the page that lands.
 *
 * [goToPrevious] and [goToNext] are TalkBack's way to the clips a swipe reaches; null at either end, and on a page
 * beside the current one.
 */
@Composable
private fun LibraryClipStage(
    clip: LibraryClip,
    isCurrent: Boolean,
    showNames: () -> Unit,
    onScrubbingChanged: (Boolean) -> Unit,
    goToPrevious: (() -> Unit)?,
    goToNext: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val playback = remember { LibraryClipPlayback(loops = false) }
    DisposableEffect(playback) { onDispose { playback.close() } }
    var isReady by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val player = playback.player as? ExoPlayer

    LaunchedEffect(clip.exportAssetID) {
        isReady = false
        playback.load(clip, autoplay = false)
    }
    LaunchedEffect(isCurrent) {
        if (isCurrent) playback.playIfAllowed() else playback.pause()
    }
    // Played once loaded rather than as the load starts, so a page that became the current one while its video was
    // still coming plays too.
    LaunchedEffect(playback.phase, isCurrent) {
        if (playback.phase == LibraryClipPlayback.Phase.Ready && isCurrent) playback.playIfAllowed()
    }

    Box(modifier.fillMaxSize()) {
        // The picture runs on under the controls; the bar gets the full width to lay out in.
        Box(
            Modifier
                .fillMaxSize()
                .background(Color.Black)
                .clearAndSetSemantics {
                    contentDescription = "Clip video"
                    customActions = listOfNotNull(
                        goToPrevious?.let { action -> CustomAccessibilityAction("Previous clip") { action(); true } },
                        goToNext?.let { action -> CustomAccessibilityAction("Next clip") { action(); true } },
                    )
                },
        ) {
            if (!isReady) {
                LibraryClipThumbnail(clip = clip, contentMode = ContentScale.Fit, modifier = Modifier.fillMaxSize())
            }
            if (player != null) {
                BareVideoPlayerView(
                    player = player,
                    modifier = Modifier.fillMaxSize(),
                    onReadyForDisplay = { isReady = true },
                )
            }
        }
        Column(
            Modifier
                .fillMaxSize()
                .windowInsetsPadding(
                    WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal),
                ),
        ) {
            Box(
                Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                contentAlignment = Alignment.Center,
            ) {
                LibraryClipLoadStatus(
                    phase = playback.phase,
                    retry = { scope.launch { playback.load(clip, autoplay = false) } },
                )
            }
            // The real bar only on the current page, built as the page becomes it: the bar reads whether the player
            // is playing as it appears, and the page has started or stopped its player by then.
            Column(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
                    .padding(bottom = 8.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                NamesButton(clip = clip, showNames = showNames)
                if (isCurrent && player != null) {
                    VideoScrubBar(player = player, onScrubbingChanged = onScrubbingChanged)
                } else {
                    ScrubBarPlaceholder(Modifier.clearAndSetSemantics {})
                }
            }
        }
    }
}

/** The clip's names, with the chevron that says a swipe up brings them up; a tap does too. */
@Composable
private fun NamesButton(clip: LibraryClip, showNames: () -> Unit) {
    Row(
        modifier = Modifier
            .clip(CircleShape)
            .background(Color.Black.copy(alpha = 0.4f))
            .clickable(role = Role.Button, onClickLabel = "Edits the clip's names", onClick = showNames)
            .touchTarget(insetBy = 4.dp, axes = setOf(Orientation.Vertical))
            .testTag("clip-view-names")
            .padding(horizontal = 14.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            LibraryClipView.title(clip),
            style = TurnipTheme.typography.subheadline.weight(FontWeight.SemiBold),
            color = Color.White,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
        )
        Icon(
            Icons.Filled.KeyboardArrowUp,
            contentDescription = null,
            tint = Color.White,
            modifier = Modifier.size(glyph(TurnipTheme.typography.caption.weight(FontWeight.Bold))),
        )
    }
}

/**
 * The scrub bar's resting look with no player behind it — playing, nothing scrubbed, unmuted — exactly as a freshly
 * arrived video's real bar first draws (`VideoScrubBar.Placeholder`), so the real bar replaces it in place with no
 * visible change. Inert by construction: its glyphs aren't buttons.
 */
@Composable
private fun ScrubBarPlaceholder(modifier: Modifier = Modifier) {
    PlaybackControlsPill(modifier.fillMaxWidth()) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            val side = glyph(TurnipTheme.typography.body)
            Icon(Icons.Filled.Pause, contentDescription = null, tint = Color.White, modifier = Modifier.size(side))
            Box(
                Modifier
                    .weight(1f)
                    .height(3.dp)
                    .background(Color.White.copy(alpha = 0.3f), CircleShape),
            )
            Icon(
                Icons.AutoMirrored.Filled.VolumeUp,
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier.size(side),
            )
        }
    }
}

/**
 * The names a swipe up on the Clip view brings up: the clip's date and length, then the same naming controls as Name
 * Clips, which write to the library as they're used.
 */
@Composable
private fun LibraryClipNamesSheet(
    clipID: UUID,
    library: ClipLibrary,
    vocabulary: VocabularyStore,
    draft: String,
    onDraftChange: (String) -> Unit,
    commitDraft: () -> Unit,
) {
    var isFieldFocused by remember { mutableStateOf(false) }
    // Filling the sheet's height opens it at half the screen, iOS's medium detent, and a drag up gives it the rest.
    Box(
        Modifier
            .fillMaxWidth()
            .fillMaxHeight()
            .testTag("clip-view-names-sheet"),
    ) {
        val clip = library.clip(clipID) ?: return@Box
        Column(
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(16.dp)
                .padding(top = 8.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(
                LibraryClipView.details(clip),
                style = TurnipTheme.typography.subheadline,
                color = TurnipTheme.colors.secondary,
                modifier = Modifier.testTag("clip-view-date"),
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
                onIsFieldFocusedChange = { isFieldFocused = it },
                isEnabled = true,
                commitDraft = commitDraft,
                actions = ClipNamingActions(
                    add = { name, origin -> library.addName(name, origin, clip.id) },
                    remove = { name -> library.removeName(name, clip.id) },
                    replace = { name, canonical -> library.replaceName(name, canonical, clip.id) },
                    setIsMe = { isMe -> library.setIsMe(isMe, clip.id) },
                ),
            )
        }
    }
}

/**
 * SwiftUI's `.allowsHitTesting(false)` when [enabled] is false: touches go through to what is behind or around, and
 * nothing in the view takes them. The touches still reach the views this sits in, such as a pager reading a drag.
 */
internal fun Modifier.allowsHitTesting(enabled: Boolean): Modifier = if (enabled) {
    this
} else {
    pointerInput(Unit) {
        awaitPointerEventScope {
            while (true) {
                awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
            }
        }
    }
}
