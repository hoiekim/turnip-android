package com.hoiekim.turnip.spinach

import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hoiekim.turnip.designsystem.ErrorAlert
import com.hoiekim.turnip.designsystem.ScrimIconButton
import com.hoiekim.turnip.designsystem.SurfaceMaterial
import com.hoiekim.turnip.designsystem.TurnipTheme
import com.hoiekim.turnip.designsystem.weight
import com.hoiekim.turnip.drafts.TakePoster
import com.hoiekim.turnip.foundation.CGSize
import com.hoiekim.turnip.home.VideoLibraryViewModel
import com.hoiekim.turnip.media.BareVideoPlayerView
import com.hoiekim.turnip.media.VideoGravity
import com.hoiekim.turnip.trickdetection.ClipDurationFormatter
import java.util.UUID
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Full-screen Spinach patch editor: live stitched montage preview, clip sequence strip with reordering, single-clip vs
 * all-clips range trimming, audio toggle, and export to Gallery.
 */
@Composable
fun SpinachView(
    session: SpinachSession,
    libraryViewModel: VideoLibraryViewModel,
    initialThumbnails: Map<String, Bitmap>,
    onDismiss: (saved: Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val viewModel = remember(session.id) { SpinachViewModel(session) }
    val cachedThumbnails = remember(session.id) {
        mutableStateMapOf<String, Bitmap>().apply { putAll(initialThumbnails) }
    }
    val generatedThumbnails = remember(session.id) { mutableStateMapOf<UUID, Bitmap>() }
    var showsAddClipPicker by remember(session.id) { mutableStateOf(false) }
    var didDismiss by remember(session.id) { mutableStateOf(false) }

    fun dismissEditor(saved: Boolean) {
        if (didDismiss) return
        didDismiss = true
        viewModel.cancelExport()
        viewModel.cancelAddClips()
        viewModel.cleanupAddedTemporaryExports()
        onDismiss(saved)
    }

    DisposableEffect(viewModel) {
        viewModel.start()
        onDispose { viewModel.close() }
    }

    LaunchedEffect(viewModel.hasSavedExport) {
        if (viewModel.hasSavedExport) {
            dismissEditor(saved = true)
        }
    }

    LaunchedEffect(viewModel.clips.map { it.id }) {
        for (clip in viewModel.clips) {
            if (cachedThumbnails[clip.assetIdentifier] != null || generatedThumbnails[clip.id] != null) continue
            val asset = viewModel.sourceAsset(clip.id) ?: continue
            TakePoster.image(asset.url, maxPixelSize = CGSize(200.0, 200.0))?.let { bitmap ->
                generatedThumbnails[clip.id] = bitmap
            }
        }
    }

    BackHandler {
        dismissEditor(saved = viewModel.hasSavedExport)
    }

    val statusBarTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color.Black),
    ) {
        Column(Modifier.fillMaxSize()) {
            SpinachTopBar(
                summaryLabel = viewModel.summaryLabel,
                includeAudio = viewModel.includeAudio,
                topInset = statusBarTop,
                onClose = { dismissEditor(saved = viewModel.hasSavedExport) },
                onToggleAudio = viewModel::toggleAudio,
            )
            SpinachPreviewStage(
                viewModel = viewModel,
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
            )
            SpinachEditorPanel(
                viewModel = viewModel,
                cachedThumbnails = cachedThumbnails,
                generatedThumbnails = generatedThumbnails,
                onAddClipTapped = {
                    viewModel.pauseForPicker()
                    showsAddClipPicker = true
                },
            )
        }
    }

    if (showsAddClipPicker) {
        SpinachClipPickerSheet(
            libraryViewModel = libraryViewModel,
            onAdd = { identifiers, thumbnails ->
                cachedThumbnails.putAll(thumbnails)
                showsAddClipPicker = false
                viewModel.addClips(identifiers) { ids, onProgress ->
                    libraryViewModel.resolveSpinachClips(ids, onProgress)
                }
            },
            onDismiss = {
                showsAddClipPicker = false
                viewModel.resumeAfterPickerCancelled()
            },
        )
    }

    ErrorAlert(title = "Couldn't Save Video", message = viewModel.errorMessage) {
        viewModel.errorMessage = it
    }
    ErrorAlert(title = "Couldn't Add Clips", message = viewModel.addClipsErrorMessage) {
        viewModel.addClipsErrorMessage = it
    }
}

@Composable
private fun SpinachTopBar(
    summaryLabel: String,
    includeAudio: Boolean,
    topInset: androidx.compose.ui.unit.Dp,
    onClose: () -> Unit,
    onToggleAudio: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = topInset + 4.dp, bottom = 4.dp, start = 12.dp, end = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ScrimIconButton(
            systemImage = Icons.Filled.Close,
            accessibilityLabel = "Close",
            modifier = Modifier.testTag("spinach-close-button"),
            action = onClose,
        )
        Spacer(Modifier.weight(1f))
        Box(
            modifier = Modifier
                .background(Color.White.copy(alpha = 0.1f), CircleShape)
                .padding(horizontal = 14.dp, vertical = 8.dp)
                .testTag("spinach-summary-pill"),
        ) {
            Text(
                text = summaryLabel,
                style = TurnipTheme.typography.subheadline.weight(FontWeight.SemiBold)
                    .copy(fontFeatureSettings = "tnum"),
                color = Color.White,
            )
        }
        Spacer(Modifier.weight(1f))
        ScrimIconButton(
            systemImage = if (includeAudio) Icons.AutoMirrored.Filled.VolumeUp else Icons.AutoMirrored.Filled.VolumeOff,
            accessibilityLabel = if (includeAudio) "Mute audio" else "Include audio",
            tint = if (includeAudio) null else TurnipTheme.colors.red.copy(alpha = 0.7f),
            modifier = Modifier.testTag("spinach-audio-toggle"),
            action = onToggleAudio,
        )
    }
}

@Composable
private fun SpinachPreviewStage(
    viewModel: SpinachViewModel,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .clickable(
                enabled = !viewModel.isExporting && !viewModel.isAddingClips,
                interactionSource = null,
                indication = null,
                role = Role.Button,
                onClick = viewModel::togglePlayPause,
            )
            .semantics {
                contentDescription = if (viewModel.isPlaying) "Pause preview" else "Play preview"
            }
            .testTag("spinach-preview-surface"),
        contentAlignment = Alignment.Center,
    ) {
        viewModel.exoPlayer?.let { exoPlayer ->
            BareVideoPlayerView(
                player = exoPlayer,
                videoGravity = VideoGravity.resizeAspect,
                modifier = Modifier.fillMaxSize(),
            )
        }
        if (!viewModel.isPlaying && !viewModel.isTrimming && !viewModel.isExporting && !viewModel.isAddingClips) {
            Box(
                modifier = Modifier
                    .size(64.dp)
                    .background(Color.Black.copy(alpha = 0.55f), CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Filled.PlayArrow,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(36.dp),
                )
            }
        }
        if (viewModel.clips.isNotEmpty()) {
            val active = (viewModel.activePlaybackClipIndex + 1).coerceIn(1, viewModel.clips.size)
            Box(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(12.dp)
                    .background(Color.Black.copy(alpha = 0.6f), CircleShape)
                    .padding(horizontal = 10.dp, vertical = 5.dp),
            ) {
                Text(
                    text = "Clip $active of ${viewModel.clips.size}",
                    style = TurnipTheme.typography.caption.weight(FontWeight.SemiBold)
                        .copy(fontFeatureSettings = "tnum"),
                    color = Color.White,
                )
            }
        }
    }
}

@Composable
private fun SpinachEditorPanel(
    viewModel: SpinachViewModel,
    cachedThumbnails: Map<String, Bitmap>,
    generatedThumbnails: Map<UUID, Bitmap>,
    onAddClipTapped: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(TurnipTheme.colors.secondarySystemBackground)
            .padding(top = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        SpinachClipStrip(
            clips = viewModel.clips,
            selectedClipID = viewModel.selectedClipID,
            activePlaybackClipIndex = viewModel.activePlaybackClipIndex,
            isTrimming = viewModel.isTrimming,
            canAddClips = viewModel.canAddClips,
            cachedThumbnails = cachedThumbnails,
            generatedThumbnails = generatedThumbnails,
            onSelectClip = viewModel::selectClip,
            onAddClipTapped = onAddClipTapped,
        )
        SpinachScopeAndActionsRow(viewModel)
        SpinachTrimSection(viewModel)
        SpinachBottomActionSection(viewModel)
    }
}

@Composable
private fun SpinachClipStrip(
    clips: List<SpinachClip>,
    selectedClipID: UUID?,
    activePlaybackClipIndex: Int,
    isTrimming: Boolean,
    canAddClips: Boolean,
    cachedThumbnails: Map<String, Bitmap>,
    generatedThumbnails: Map<UUID, Bitmap>,
    onSelectClip: (UUID) -> Unit,
    onAddClipTapped: () -> Unit,
) {
    val scrollState = rememberScrollState()
    LaunchedEffect(clips.size) {
        if (clips.size > 1) {
            scrollState.animateScrollTo(scrollState.maxValue)
        }
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(scrollState)
            .padding(horizontal = 16.dp)
            .testTag("spinach-clip-strip"),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        clips.forEachIndexed { index, clip ->
            val isSelected = clip.id == selectedClipID
            val isPlayingThis = index == activePlaybackClipIndex && !isTrimming
            val thumbnail = generatedThumbnails[clip.id] ?: cachedThumbnails[clip.assetIdentifier]
            val shape = RoundedCornerShape(10.dp)
            val borderColor = when {
                isSelected -> SpinachGreen
                isPlayingThis -> Color.White.copy(alpha = 0.65f)
                else -> Color.Transparent
            }
            val spoken = ClipDurationFormatter.accessibilityString(clip.trimmedDuration)
            Box(
                modifier = Modifier
                    .size(64.dp)
                    .clip(shape)
                    .background(TurnipTheme.colors.tertiarySystemBackground)
                    .border(if (isSelected) 2.5.dp else 1.5.dp, borderColor, shape)
                    .clickable(role = Role.Button) { onSelectClip(clip.id) }
                    .clearAndSetSemantics {
                        contentDescription = "Clip ${index + 1}, $spoken"
                        role = Role.Button
                        selected = isSelected
                    }
                    .testTag("spinach-clip-card-$index"),
            ) {
                thumbnail?.let { bitmap ->
                    Image(
                        bitmap = bitmap.asImageBitmap(),
                        contentDescription = null,
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Crop,
                    )
                }
                Box(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(4.dp)
                        .size(18.dp)
                        .background(
                            if (isSelected) SpinachGreen else Color.Black.copy(alpha = 0.65f),
                            CircleShape,
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = "${index + 1}",
                        style = TurnipTheme.typography.caption2.weight(FontWeight.Bold)
                            .copy(fontFeatureSettings = "tnum"),
                        color = if (isSelected) Color.Black else Color.White,
                    )
                }
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(3.dp)
                        .background(Color.Black.copy(alpha = 0.65f), CircleShape)
                        .padding(horizontal = 4.dp, vertical = 2.dp),
                ) {
                    Text(
                        text = ClipDurationFormatter.string(clip.trimmedDuration),
                        style = TurnipTheme.typography.caption2.weight(FontWeight.SemiBold)
                            .copy(fontSize = 10.sp, fontFeatureSettings = "tnum"),
                        color = Color.White,
                    )
                }
            }
        }
        AddClipCard(enabled = canAddClips, onClick = onAddClipTapped)
    }
}

@Composable
private fun AddClipCard(
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(10.dp)
    val strokeColor = if (enabled) SpinachGreen.copy(alpha = 0.55f) else Color.White.copy(alpha = 0.16f)
    val contentColor = if (enabled) SpinachGreen else Color.White.copy(alpha = 0.3f)
    Column(
        modifier = Modifier
            .size(64.dp)
            .clip(shape)
            .background(Color.White.copy(alpha = 0.06f), shape)
            .drawBehind {
                val strokeWidth = 1.5.dp.toPx()
                drawRoundRect(
                    color = strokeColor,
                    cornerRadius = CornerRadius(10.dp.toPx()),
                    style = Stroke(
                        width = strokeWidth,
                        pathEffect = PathEffect.dashPathEffect(
                            floatArrayOf(5.dp.toPx(), 3.dp.toPx()),
                        ),
                    ),
                )
            }
            .clickable(
                enabled = enabled,
                interactionSource = null,
                indication = ripple(),
                role = Role.Button,
                onClick = onClick,
            )
            .semantics(mergeDescendants = true) {
                contentDescription = "Add clips"
            }
            .testTag("spinach-add-clip-button"),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterVertically),
    ) {
        Icon(
            imageVector = Icons.Filled.Add,
            contentDescription = null,
            tint = contentColor,
            modifier = Modifier.size(22.dp),
        )
        Text(
            text = "Add",
            style = TurnipTheme.typography.caption2.weight(FontWeight.SemiBold),
            color = contentColor,
        )
    }
}

@Composable
private fun SpinachScopeAndActionsRow(viewModel: SpinachViewModel) {
    val isBusy = viewModel.isExporting || viewModel.isAddingClips
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        val clipLabel = viewModel.selectedClipIndex?.let { "Clip ${it + 1}" } ?: "Clip"
        Row(
            modifier = Modifier
                .background(Color.Black.copy(alpha = 0.35f), CircleShape)
                .padding(3.dp)
                .testTag("spinach-range-scope"),
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            ScopeChip(
                title = clipLabel,
                selected = viewModel.rangeScope == SpinachRangeScope.single,
                enabled = !isBusy,
                tag = "spinach-scope-single",
                onClick = { viewModel.setRangeScope(SpinachRangeScope.single) },
            )
            ScopeChip(
                title = "All Clips",
                selected = viewModel.rangeScope == SpinachRangeScope.all,
                enabled = !isBusy,
                tag = "spinach-scope-all",
                onClick = { viewModel.setRangeScope(SpinachRangeScope.all) },
            )
        }
        Spacer(Modifier.weight(1f))
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            CompactActionButton(
                icon = Icons.AutoMirrored.Filled.KeyboardArrowLeft,
                label = "Move clip earlier",
                enabled = viewModel.canMoveSelectedClipLeft,
                tag = "spinach-move-left",
                onClick = { viewModel.moveSelectedClip(-1) },
            )
            CompactActionButton(
                icon = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                label = "Move clip later",
                enabled = viewModel.canMoveSelectedClipRight,
                tag = "spinach-move-right",
                onClick = { viewModel.moveSelectedClip(1) },
            )
            CompactActionButton(
                icon = Icons.Outlined.Refresh,
                label = "Reset trim range",
                enabled = !isBusy,
                tag = "spinach-reset-range",
                onClick = viewModel::resetRange,
            )
            viewModel.selectedClipID?.let { selectedID ->
                CompactActionButton(
                    icon = Icons.Outlined.Delete,
                    label = "Remove clip",
                    enabled = viewModel.canRemoveSelectedClip,
                    tint = TurnipTheme.colors.red,
                    tag = "spinach-remove-clip",
                    onClick = { viewModel.removeClip(selectedID) },
                )
            }
        }
    }
}

@Composable
private fun ScopeChip(
    title: String,
    selected: Boolean,
    enabled: Boolean,
    tag: String,
    onClick: () -> Unit,
) {
    val activeAlpha = if (enabled) 1f else 0.45f
    Box(
        modifier = Modifier
            .clip(CircleShape)
            .background(if (selected) SpinachGreen.copy(alpha = activeAlpha) else Color.Transparent, CircleShape)
            .clickable(
                enabled = enabled,
                interactionSource = null,
                indication = ripple(),
                role = Role.Button,
                onClick = onClick,
            )
            .heightIn(min = 32.dp)
            .padding(horizontal = 12.dp)
            .semantics { this.selected = selected }
            .testTag(tag),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = title,
            style = TurnipTheme.typography.caption.weight(FontWeight.SemiBold),
            color = (if (selected) Color.Black else Color.White).copy(alpha = activeAlpha),
        )
    }
}

@Composable
private fun CompactActionButton(
    icon: ImageVector,
    label: String,
    enabled: Boolean,
    tag: String,
    tint: Color = Color.White,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .sizeIn(minWidth = 38.dp, minHeight = 38.dp)
            .clickable(
                enabled = enabled,
                interactionSource = null,
                indication = ripple(bounded = false, radius = 18.dp),
                role = Role.Button,
                onClick = onClick,
            )
            .semantics { contentDescription = label }
            .testTag(tag),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .size(34.dp)
                .background(Color.White.copy(alpha = 0.08f), CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (enabled) tint else Color.White.copy(alpha = 0.28f),
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

@Composable
private fun SpinachTrimSection(viewModel: SpinachViewModel) {
    val isBusy = viewModel.isExporting || viewModel.isAddingClips
    val centerLabel = when (viewModel.rangeScope) {
        SpinachRangeScope.single -> ClipDurationFormatter.string(viewModel.selectedClip?.trimmedDuration ?: 0.0)
        SpinachRangeScope.all -> {
            val span = max(0.0, viewModel.sharedWindow.endTime - viewModel.sharedWindow.startTime)
            "All · ${ClipDurationFormatter.string(span)}"
        }
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        SpinachTrimSlider(
            range = viewModel.activeTimelineRange,
            window = viewModel.activeWindow,
            playbackTime = viewModel.playbackTime,
            centerLabel = centerLabel,
            accentColor = if (isBusy) SpinachGreen.copy(alpha = 0.45f) else SpinachGreen,
            isTrimming = viewModel.isTrimming,
            onTrimStart = viewModel::trimStart,
            onTrimEnd = viewModel::trimEnd,
            onFinishTrim = viewModel::finishTrim,
        )
        if (viewModel.sharedWindowClampsShorterClips) {
            Text(
                text = "Shorter clips clamp to their length.",
                style = TurnipTheme.typography.caption2,
                color = TurnipTheme.colors.secondary,
            )
        }
    }
}

@Composable
private fun SpinachBottomActionSection(viewModel: SpinachViewModel) {
    val hairline = SurfaceMaterial.thin.hairline
    val progress = viewModel.exportProgress
    val addResolution = viewModel.addClipsResolution
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(SurfaceMaterial.thin.fill)
            .drawBehind { drawLine(hairline, Offset.Zero, Offset(size.width, 0f), strokeWidth = 1f) }
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (progress != null) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = if (viewModel.isSavingToGallery) "Saving to Gallery…" else "Exporting video…",
                    style = TurnipTheme.typography.subheadline.weight(FontWeight.Medium),
                    color = Color.White,
                )
                Spacer(Modifier.weight(1f))
                if (!viewModel.isSavingToGallery) {
                    Text(
                        text = "${(progress * 100.0).roundToInt()}%",
                        style = TurnipTheme.typography.subheadline.weight(FontWeight.SemiBold)
                            .copy(fontFeatureSettings = "tnum"),
                        color = TurnipTheme.colors.secondary,
                    )
                }
            }
            LinearProgressIndicator(
                progress = { if (viewModel.isSavingToGallery) 1f else progress.toFloat().coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth(),
                color = SpinachGreen,
            )
            TextButton(
                onClick = viewModel::cancelExport,
                modifier = Modifier
                    .heightIn(min = 44.dp)
                    .testTag("spinach-cancel-export"),
            ) {
                Text(
                    text = "Cancel",
                    style = TurnipTheme.typography.subheadline.weight(FontWeight.SemiBold),
                    color = Color.White,
                )
            }
        } else if (addResolution != null) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                CircularProgressIndicator(
                    modifier = Modifier.size(20.dp),
                    color = Color.White,
                    strokeWidth = 2.dp,
                )
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = addResolution.statusTitle,
                        style = TurnipTheme.typography.subheadline.weight(FontWeight.Medium),
                        color = Color.White,
                    )
                    val fraction = addResolution.downloadProgress
                    if (fraction != null) {
                        LinearProgressIndicator(
                            progress = { fraction.toFloat().coerceIn(0f, 1f) },
                            modifier = Modifier.fillMaxWidth(),
                            color = SpinachGreen,
                        )
                    }
                }
                TextButton(
                    onClick = viewModel::cancelAddClips,
                    modifier = Modifier
                        .heightIn(min = 44.dp)
                        .testTag("spinach-cancel-add-clips"),
                ) {
                    Text(
                        text = "Cancel",
                        style = TurnipTheme.typography.subheadline.weight(FontWeight.SemiBold),
                        color = Color.White,
                    )
                }
            }
        } else {
            Button(
                onClick = viewModel::saveCollage,
                enabled = viewModel.clips.isNotEmpty(),
                colors = ButtonDefaults.buttonColors(
                    containerColor = SpinachGreen,
                    contentColor = Color.Black,
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 52.dp)
                    .testTag("spinach-save-button"),
            ) {
                Text("Save Video", style = TurnipTheme.typography.body.weight(FontWeight.SemiBold))
            }
        }
    }
}
