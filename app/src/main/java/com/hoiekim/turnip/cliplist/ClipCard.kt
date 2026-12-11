package com.hoiekim.turnip.cliplist

import android.database.ContentObserver
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import com.hoiekim.turnip.clipeditor.ClipEditorViewModel
import com.hoiekim.turnip.designsystem.TurnipTheme
import com.hoiekim.turnip.designsystem.frameInWindow
import com.hoiekim.turnip.foundation.CGFloat
import com.hoiekim.turnip.foundation.CGRect
import com.hoiekim.turnip.foundation.TimeInterval
import com.hoiekim.turnip.media.BareVideoPlayerView
import com.hoiekim.turnip.media.VideoGravity
import com.hoiekim.turnip.trickdetection.ClipDurationFormatter
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope

/**
 * One clip at a fixed size, as a Clip List tile and as a Name Clips page's card ([ClipCard.Placement]): its window
 * looping with the framing export uses through [ClipCardPlayback], over its poster until the loop has a frame. A card
 * that isn't playing builds its loop paused on the first frame, so a page beside the current one slides in showing
 * the video it is about to play rather than a poster that cuts to it.
 *
 * The card also carries the saved-to-gallery badge and the read-only timeline of where the window sits in the video.
 * A tap on a page flies the card open into the editor from where it sits; a tap on a tile opens Name Clips on its
 * clip.
 *
 * The card's size comes from its caller and never from its content: the poster is drawn cropped to fill a frame
 * fixed first, and clipped to it.
 *
 * [isPlaying]: whether the loop may play — the page is the current one, or the tile's list is on screen, and nothing
 * covers it. A card that isn't playing keeps its loop, paused. [isHidden]: true for the card whose clip is open in
 * the editor; the flying card stands in for it. [selection]: whether the tile is marked while its grid is selecting,
 * `null` otherwise and on a page; a selecting tile's tap marks it rather than leaving, so its loop plays on.
 *
 * [onOpen] is the tap: it hands over the card's frame in the window, and the poster and the asset time the loop was
 * showing (`null` without a loop), which the editor's flight opens from. A tile's tap needs none of them.
 * [onPrevious] and [onNext] are the swipe's way to the clip before and after this one, as TalkBack actions on the card
 * itself beside the bar's Previous and Next; `null` where there is no clip that way, or on a card that isn't the
 * current page. [isTapEnabled] is asked on a tap, before the loop pauses: false while a drag around the card has the
 * touch, such as a Name Clips page's swipe, and the tap then lets the lift be. Asked rather than handed over as a
 * value, because a quick flick is read as a drag only on the lift that ends it, after the card was last composed.
 */
@Composable
fun ClipCard(
    item: ClipListItem,
    side: CGFloat,
    placement: ClipCard.Placement,
    viewModel: ClipListViewModel,
    isPlaying: Boolean,
    modifier: Modifier = Modifier,
    isHidden: Boolean = false,
    selection: Boolean? = null,
    onOpen: (CGRect, Bitmap?, TimeInterval?) -> Unit,
    onPrevious: (() -> Unit)? = null,
    onNext: (() -> Unit)? = null,
    isTapEnabled: () -> Boolean = { true },
) {
    val playback = remember {
        ClipCardPlayback(
            asset = viewModel.sourceAsset,
            loadComposition = { geometry -> viewModel.videoComposition(geometry) },
            loadDuration = { viewModel.assetDuration() },
        )
    }
    // The poster another card already decoded — the tile a page was opened from — is on screen from the first frame,
    // rather than a placeholder for the moment the effect takes to ask.
    var thumbnail by remember { mutableStateOf(viewModel.cachedThumbnail(item)) }
    var duration by remember { mutableStateOf<TimeInterval?>(null) }
    // Whether the mounted loop has a frame to draw; the poster is drawn only until then.
    var isLoopReady by remember { mutableStateOf(false) }
    val frame = remember { FrameHolder() }
    val density = LocalDensity.current

    val currentItem by rememberUpdatedState(item)
    val currentIsPlaying by rememberUpdatedState(isPlaying)
    val geometry = ClipCardPlaybackGeometry(
        window = item.window,
        cropRect = item.cropRect,
        followCrop = item.followCrop,
        personID = item.personID,
    )
    val currentGeometry by rememberUpdatedState(geometry)

    // Keyed by the geometry, not the item: a name given doesn't touch the loop, an editor commit that changes the
    // window or the framing rebuilds it.
    LaunchedEffect(geometry) {
        if (currentIsPlaying) {
            playback.start(geometry, isSuspended = false)
        } else {
            playback.prepare(geometry)
        }
        coroutineScope {
            val image = async { viewModel.thumbnail(currentItem) }
            val assetDuration = async { viewModel.assetDuration() }
            thumbnail = image.await()
            duration = assetDuration.await()
        }
    }
    OnValueChange(isPlaying) { playing ->
        if (playing) {
            playback.setSuspended(false)
        } else {
            playback.prepare(currentGeometry)
        }
    }
    // A rebuilt loop is a new player with no frame yet: the poster comes back until it has one.
    val loop = playback.loop
    OnValueChange(loop?.player) { isLoopReady = false }
    AccessibilitySettingsObserver { playback.accessibilitySettingsChanged() }
    DisposableEffect(Unit) {
        onDispose { playback.teardown() }
    }

    fun open() {
        if (!isTapEnabled()) return
        if (selection != null) {
            onOpen(frame.value, thumbnail, null)
            return
        }
        // Pauses the loop first, then reads its position: the frame handed to the editor's flight has to be the one
        // the card keeps showing until it is hidden.
        playback.setSuspended(true)
        val loopTime = playback.loop?.player?.let { ClipCard.loopTime(it, item, duration) }
        onOpen(frame.value, thumbnail, loopTime)
    }

    val label = accessibilityLabel(item, placement, viewModel, hasThumbnail = thumbnail != null)
    val hint = when (placement) {
        ClipCard.Placement.page -> "Opens the clip in the editor"
        ClipCard.Placement.tile -> if (selection == null) "Opens the clip to name it" else "Marks the clip for deleting"
    }
    val timelineDescription = duration?.let { ClipRangeTimelineView.accessibilityDescription(item.window, it) } ?: ""
    val identifier = run {
        val prefix = if (placement == ClipCard.Placement.page) "clip-card" else "clip-tile"
        viewModel.clipPosition(item)?.let { "$prefix-${it.number}" } ?: prefix
    }
    val shape = RoundedCornerShape(12.dp)

    Box(
        modifier
            .size(side.dp)
            .alpha(if (isHidden) 0f else 1f),
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .clip(shape)
                .onGloballyPositioned { frame.value = it.frameInWindow(density) }
                .pointerInput(Unit) { detectTapGestures(onTap = { open() }) }
                // The card's element is the picture itself, so its frame is the card's.
                .clearAndSetSemantics {
                    contentDescription = label
                    // The timeline's own words: the bar drawn over the picture has no other way to be heard.
                    stateDescription = timelineDescription
                    role = Role.Button
                    if (selection == true) selected = true
                    onClick(label = hint) {
                        open()
                        true
                    }
                    customActions = listOfNotNull(
                        onPrevious?.let { action ->
                            CustomAccessibilityAction("Previous clip") {
                                action()
                                true
                            }
                        },
                        onNext?.let { action ->
                            CustomAccessibilityAction("Next clip") {
                                action()
                                true
                            }
                        },
                    )
                    testTag = identifier
                },
        ) {
            if (!isLoopReady) {
                val poster = thumbnail
                if (poster != null) {
                    Image(
                        bitmap = poster.asImageBitmap(),
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    Box(
                        Modifier
                            .fillMaxSize()
                            .background(TurnipTheme.colors.quaternarySystemFill),
                        contentAlignment = Alignment.Center,
                    ) {
                        CircularProgressIndicator(color = TurnipTheme.colors.secondary)
                    }
                }
            }
            (loop?.player as? ExoPlayer)?.let { player ->
                BareVideoPlayerView(
                    player = player,
                    modifier = Modifier.fillMaxSize(),
                    videoGravity = VideoGravity.resizeAspectFill,
                    onReadyForDisplay = { isLoopReady = true },
                )
            }
            duration?.let { assetDuration ->
                ClipRangeTimelineView(
                    window = item.window,
                    duration = assetDuration,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .background(Color.Black.copy(alpha = 0.35f))
                        .padding(horizontal = 12.dp, vertical = 10.dp)
                        .clearAndSetSemantics {},
                )
            }
        }
        if (item.isSaved) SavedBadge(Modifier.align(Alignment.TopStart))
        selection?.let { isMarked -> SelectionMark(isMarked, shape) }
    }
}

/** [ClipCard]'s statics. */
object ClipCard {
    /** Where the card is shown, which decides what a tap on it opens and what it is called. */
    enum class Placement {
        /** A Name Clips page: a tap opens the editor. Its test tag is `clip-card-N`. */
        page,

        /**
         * A Clip List tile: a tap opens Name Clips on the clip, or marks it while the grid is selecting, and
         * TalkBack reads the names it has been given. Its test tag is `clip-tile-N`.
         */
        tile,
    }

    const val iconDiameter: CGFloat = 32.0

    /**
     * The asset time a loop's player is showing. The loop plays a media item clipped to the window, as clamped to
     * the file ([ClipEditorViewModel.clamped], the clamp `ClipCardPlayback` builds it with), so its position counts
     * from the clamped window's start; `null` for a player with nothing loaded.
     */
    fun loopTime(player: Player, item: ClipListItem, duration: TimeInterval?): TimeInterval? {
        if (player.playbackState == Player.STATE_IDLE) return null
        val window = duration?.let { ClipEditorViewModel.clamped(item.window, it) } ?: item.window
        return loopTime(window.startTime, player.currentPosition)
    }

    /** [loopTime]'s arithmetic: a clipped item's [positionMillis] in asset seconds, from [windowStart]. */
    fun loopTime(windowStart: TimeInterval, positionMillis: Long): TimeInterval? {
        if (positionMillis < 0) return null
        return windowStart + positionMillis / 1000.0
    }
}

private fun accessibilityLabel(
    item: ClipListItem,
    placement: ClipCard.Placement,
    viewModel: ClipListViewModel,
    hasThumbnail: Boolean,
): String {
    val position = viewModel.clipPosition(item)
    var label = ClipListAccessibility.cardLabel(
        clipNumber = position?.number,
        clipCount = position?.count ?: 0,
        spokenDuration = ClipDurationFormatter.accessibilityString(item.window.endTime - item.window.startTime),
        hasThumbnail = hasThumbnail,
    )
    if (item.isSaved) label += ", saved to your gallery"
    // A page's names are the chips under it; a tile's are only in its caption, which TalkBack skips.
    if (placement == ClipCard.Placement.tile && item.names.isNotEmpty()) {
        label += ", " + ClipListAccessibility.namesLabel(item.names.map { it.name })
    }
    return label
}

/**
 * Marks a clip already in the gallery — only ever on screen after a save that partly failed, which leaves the screen
 * up on a mix of landed and missing clips; a retry saves only the missing.
 */
@Composable
private fun SavedBadge(modifier: Modifier = Modifier) {
    Box(
        modifier
            .padding(8.dp)
            .size(ClipCard.iconDiameter.dp)
            .background(TurnipTheme.colors.green, CircleShape)
            .clearAndSetSemantics {},
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            Icons.Filled.Check,
            contentDescription = null,
            tint = Color.White,
            modifier = Modifier.size(glyphSize(TurnipTheme.typography.footnote.fontSize.value)),
        )
    }
}

/**
 * While the grid is selecting, the check circle the gallery and the Profile's trick grid draw, and a light wash over
 * a marked tile. It takes no tap: the tile's own tap marks.
 */
@Composable
private fun BoxScope.SelectionMark(
    isMarked: Boolean,
    shape: RoundedCornerShape,
) {
    if (isMarked) {
        Box(
            Modifier
                .matchParentSize()
                .background(Color.White.copy(alpha = 0.25f), shape),
        )
    }
    val diameter = glyphSize(TurnipTheme.typography.title2.fontSize.value)
    Box(
        Modifier
            .align(Alignment.TopEnd)
            .padding(8.dp)
            .size(diameter)
            .clearAndSetSemantics {},
        contentAlignment = Alignment.Center,
    ) {
        if (isMarked) {
            Box(
                Modifier
                    .size(diameter)
                    .background(TurnipTheme.colors.accent, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.Filled.Check,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(diameter * 0.62f),
                )
            }
        } else {
            Box(
                Modifier
                    .size(diameter)
                    .border(2.dp, Color.White, CircleShape),
            )
        }
    }
}

/** A Material icon's box for an SF Symbol set at [fontSize] sp: a glyph fills about three quarters of its box. */
@Composable
internal fun glyphSize(fontSize: Float): Dp =
    (fontSize * LocalDensity.current.fontScale * 1.3f).dp

/** Where the card last laid out in the window: read on a tap, never observed. */
private class FrameHolder {
    var value: CGRect = CGRect.zero
}

/**
 * Calls [onChange] when the system's gate on auto-playing loops may have flipped: Remove animations (Reduce Motion's
 * counterpart) changed, or the app came back to the foreground, where a setting flipped while it was away is first
 * seen. A mounted tile gets no other call on return, so its loop would keep playing against the new setting (#198).
 */
@Composable
internal fun AccessibilitySettingsObserver(onChange: () -> Unit) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val latest by rememberUpdatedState(onChange)
    DisposableEffect(context, lifecycleOwner) {
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                latest()
            }
        }
        val uri = Settings.Global.getUriFor(Settings.Global.ANIMATOR_DURATION_SCALE)
        context.contentResolver.registerContentObserver(uri, false, observer)
        val lifecycleObserver = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_START) latest()
        }
        lifecycleOwner.lifecycle.addObserver(lifecycleObserver)
        onDispose {
            context.contentResolver.unregisterContentObserver(observer)
            lifecycleOwner.lifecycle.removeObserver(lifecycleObserver)
        }
    }
}
