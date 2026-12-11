package com.hoiekim.turnip.home

import android.graphics.Bitmap
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hoiekim.turnip.designsystem.GalleryGrid
import com.hoiekim.turnip.designsystem.TurnipTheme
import com.hoiekim.turnip.designsystem.onNonZeroFrameChange
import com.hoiekim.turnip.drafts.Draft
import com.hoiekim.turnip.drafts.DraftStore
import com.hoiekim.turnip.drafts.TakePoster
import com.hoiekim.turnip.foundation.CGSize
import com.hoiekim.turnip.foundation.TimeInterval
import com.hoiekim.turnip.foundation.uuidString
import kotlinx.coroutines.delay
import java.io.File
import java.time.Duration
import java.time.Instant

/**
 * Home's Drafts section (`docs/UIUX.md` § "Home"): the camera's takes not yet saved, above the videos and in the
 * grid's own columns, the most recent first. A tap reopens a draft where it was left; a long press offers Delete
 * Draft, which asks first. Each tile shows how long the draft has left of its day. Nothing at all when there is no
 * draft, the "Videos" heading under it included.
 *
 * Laid out as plain rows of [columns] tiles rather than a lazy grid of its own: it sits inside the gallery's lazy
 * grid as one full-width item (a lazy grid can't nest in another), and a day's drafts are few. [hiddenAssetIdentifier]
 * is the draft the expansion cover stands in for, whose tile hides under the flying card as a video tile does
 * (`VideoGalleryView`'s `hiddenAssetIdentifier`). [isDisabled] while a tapped video resolves, as the video tiles are.
 * [onTapped] opens the expansion on a draft, with the tile's own poster to fly open from. Each tile reports its frame
 * through [LocalVideoTileFrameReporter], as the video tiles do.
 */
@Composable
fun DraftsSection(
    drafts: DraftStore,
    columns: Int,
    hiddenAssetIdentifier: String?,
    isDisabled: Boolean,
    onTapped: (Draft, Bitmap?) -> Unit,
    onThumbnailLoaded: (String, Bitmap) -> Unit,
    modifier: Modifier = Modifier,
) {
    // Nothing at all with no draft, so the grid sits under the wordmark as it always has.
    if (drafts.drafts.isEmpty()) return

    val thumbnails = remember { mutableStateMapOf<String, Bitmap>() }
    var pendingDeletion by remember { mutableStateOf<Draft?>(null) }

    // `TimelineView(.periodic(from: .now, by: 60))`: a minute at a time, so each tile's time left counts down and a
    // draft past its day leaves the row on time, ahead of the purge that deletes its files as the app next comes back.
    var now by remember { mutableStateOf(Instant.now()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(MINUTE_MILLIS)
            now = Instant.now()
        }
    }

    val shown = drafts.drafts.filter { it.expiresAt > now }
    if (shown.isNotEmpty()) {
        Column(
            modifier
                .fillMaxWidth()
                .semantics { isTraversalGroup = true }
                .testTag("drafts-section"),
        ) {
            DraftsHeading("Drafts", detail = "Deleted a day after recording")
            Column(verticalArrangement = Arrangement.spacedBy(GalleryGrid.spacing.dp)) {
                for (row in shown.chunked(columns.coerceAtLeast(1))) {
                    Row(horizontalArrangement = Arrangement.spacedBy(GalleryGrid.spacing.dp)) {
                        for (draft in row) {
                            DraftTile(
                                draft = draft,
                                videoURL = drafts.videoURL(draft.id),
                                now = now,
                                isHidden = draft.assetIdentifier == hiddenAssetIdentifier,
                                isDisabled = isDisabled,
                                onTapped = { onTapped(draft, thumbnails[draft.assetIdentifier]) },
                                onDelete = { pendingDeletion = draft },
                                onImageLoaded = { image ->
                                    thumbnails[draft.assetIdentifier] = image
                                    onThumbnailLoaded(draft.assetIdentifier, image)
                                },
                                modifier = Modifier.weight(1f),
                            )
                        }
                        repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
            }
            DraftsHeading("Videos", detail = null)
        }
    }

    // `.confirmationDialog("Delete Draft?", titleVisibility: .visible)`: the system's own confirmation shape here.
    pendingDeletion?.let { draft ->
        AlertDialog(
            onDismissRequest = { pendingDeletion = null },
            title = { Text("Delete Draft?") },
            text = { Text("The video hasn't been saved to Gallery.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingDeletion = null
                        drafts.finish(draft.id)
                    },
                ) {
                    Text("Delete Draft", color = TurnipTheme.colors.red)
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDeletion = null }) {
                    Text("Cancel")
                }
            },
        )
    }
}

@Composable
private fun DraftsHeading(title: String, detail: String?) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .padding(top = 8.dp, bottom = 8.dp),
    ) {
        Text(
            text = title,
            style = TurnipTheme.typography.headline,
            modifier = Modifier
                .alignByBaseline()
                .semantics { heading() },
        )
        Spacer(Modifier.widthIn(min = 8.dp).weight(1f))
        if (detail != null) {
            val style = TurnipTheme.typography.caption
            BasicText(
                text = detail,
                modifier = Modifier.alignByBaseline(),
                style = style.copy(color = TurnipTheme.colors.secondary),
                maxLines = 1,
                autoSize = TextAutoSize.StepBased(
                    minFontSize = (style.fontSize.value * 0.8f).sp,
                    maxFontSize = style.fontSize,
                    stepSize = 0.5.sp,
                ),
            )
        }
    }
}

/**
 * One draft's tile, with its long press (iOS's context menu, Delete Draft) and the same as a TalkBack action. Hidden,
 * not removed, while the expansion cover's card stands in for it, so the grid never reflows under the card.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun DraftTile(
    draft: Draft,
    videoURL: File?,
    now: Instant,
    isHidden: Boolean,
    isDisabled: Boolean,
    onTapped: () -> Unit,
    onDelete: () -> Unit,
    onImageLoaded: (Bitmap) -> Unit,
    modifier: Modifier = Modifier,
) {
    var showsMenu by remember { mutableStateOf(false) }
    val reportFrame = LocalVideoTileFrameReporter.current
    DisposableEffect(draft.assetIdentifier, reportFrame) {
        onDispose { reportFrame(draft.assetIdentifier, null) }
    }
    Box(modifier) {
        DraftTileView(
            draft = draft,
            videoURL = videoURL,
            now = now,
            onImageLoaded = onImageLoaded,
            modifier = Modifier
                .alpha(if (isHidden) 0f else 1f)
                .onNonZeroFrameChange { reportFrame(draft.assetIdentifier, it) }
                .combinedClickable(
                    enabled = !isDisabled,
                    role = Role.Button,
                    onLongClickLabel = "Delete Draft",
                    onLongClick = { showsMenu = true },
                    onClick = onTapped,
                )
                .semantics {
                    customActions = listOf(
                        CustomAccessibilityAction("Delete Draft") {
                            onDelete()
                            true
                        },
                    )
                },
        )
        DropdownMenu(expanded = showsMenu, onDismissRequest = { showsMenu = false }) {
            DropdownMenuItem(
                text = { Text("Delete Draft", color = TurnipTheme.colors.red) },
                leadingIcon = { Icon(Icons.Outlined.Delete, contentDescription = null, tint = TurnipTheme.colors.red) },
                onClick = {
                    showsMenu = false
                    onDelete()
                },
            )
        }
    }
}

/**
 * One draft's square: the take's first frame, the frame Processing opens on, with its length at the corner a video
 * tile shows it and its time left at the opposite one. Its semantics are set inside the caller's [modifier], which
 * carries the tap, as [VideoTileView]'s are.
 */
@Composable
private fun DraftTileView(
    draft: Draft,
    videoURL: File?,
    now: Instant,
    onImageLoaded: (Bitmap) -> Unit,
    modifier: Modifier = Modifier,
) {
    var image by remember(draft.id) { mutableStateOf<Bitmap?>(null) }
    val reportImage by rememberUpdatedState(onImageLoaded)
    val timeLeft = draft.expiresAt.timeIntervalSince(now)
    val label = DraftTimeLeft.accessibilityLabel(
        spokenDuration = VideoDurationFormatter.accessibilityString(draft.duration),
        interval = timeLeft,
    )
    BoxWithConstraints(
        modifier
            .aspectRatio(1f)
            .clearAndSetSemantics {
                contentDescription = label
                role = Role.Button
                testTag = "draft-tile-${draft.id.uuidString}"
            },
    ) {
        val side = maxWidth.value.toDouble()
        val scale = LocalDensity.current.density.toDouble()
        Box(
            Modifier
                .fillMaxSize()
                .background(TurnipTheme.colors.secondarySystemFill)
                .clipToBounds(),
        ) {
            image?.let {
                Image(
                    bitmap = it.asImageBitmap(),
                    contentDescription = null,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop,
                )
            }
        }
        // `.task(id: side)`: twice the side, so the frame's short side still fills the square.
        LaunchedEffect(side) {
            if (image != null || side <= 0 || videoURL == null) return@LaunchedEffect
            val pixelSide = side * scale * 2
            val poster = TakePoster.image(videoURL.toURI(), maxPixelSize = CGSize(pixelSide, pixelSide))
                ?: return@LaunchedEffect
            image = poster
            reportImage(poster)
        }
        TileBadge(
            text = DraftTimeLeft.string(timeLeft),
            modifier = Modifier.align(Alignment.TopStart),
            leading = {
                Icon(
                    imageVector = Icons.Outlined.Schedule,
                    contentDescription = null,
                    // Set in the badge's text style, as the SF Symbol is: it grows with the font scale.
                    modifier = Modifier.size(
                        with(LocalDensity.current) { TurnipTheme.typography.caption2.fontSize.toDp() },
                    ),
                    tint = Color.White,
                )
            },
        )
        TileBadge(
            text = VideoDurationFormatter.string(draft.duration),
            modifier = Modifier.align(Alignment.BottomEnd),
        )
    }
}

/** Seconds from [other] to this instant: Foundation's `timeIntervalSince(_:)`. */
private fun Instant.timeIntervalSince(other: Instant): TimeInterval = Duration.between(other, this).toNanos() / 1e9

private const val MINUTE_MILLIS = 60_000L
