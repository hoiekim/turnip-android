package com.hoiekim.turnip.spinach

import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.VideocamOff
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.hoiekim.turnip.designsystem.GalleryGrid
import com.hoiekim.turnip.designsystem.TurnipTheme
import com.hoiekim.turnip.designsystem.weight
import com.hoiekim.turnip.home.VideoLibraryViewModel
import com.hoiekim.turnip.home.VideoTileView
import kotlinx.coroutines.launch

/**
 * Multi-select video picker presented from [SpinachView] so users can append one or more clips from the gallery to an
 * in-progress Spinach montage without leaving the editor.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SpinachClipPickerSheet(
    libraryViewModel: VideoLibraryViewModel,
    onAdd: (identifiers: List<String>, thumbnails: Map<String, Bitmap>) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val sheetState = rememberBottomSheetState(
        initialValue = SheetValue.Hidden,
        enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
    )
    val scope = rememberCoroutineScope()
    val selectedIdentifiers = remember { mutableStateListOf<String>() }
    val pickedThumbnails = remember { mutableStateMapOf<String, Bitmap>() }
    var isSubmitting by remember { mutableStateOf(false) }

    fun dismiss() {
        if (isSubmitting) return
        scope.launch { sheetState.hide() }.invokeOnCompletion { onDismiss() }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        modifier = modifier.testTag("spinach-clip-picker-sheet"),
        sheetState = sheetState,
        containerColor = TurnipTheme.colors.secondarySystemBackground,
    ) {
        LaunchedEffect(libraryViewModel) {
            if (!libraryViewModel.hasLoaded) {
                libraryViewModel.start()
            }
        }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.85f),
        ) {
            PickerHeader(
                selectedCount = selectedIdentifiers.size,
                isSubmitting = isSubmitting,
                onCancel = ::dismiss,
                onAdd = {
                    if (isSubmitting || selectedIdentifiers.isEmpty()) return@PickerHeader
                    isSubmitting = true
                    val ids = selectedIdentifiers.toList()
                    val thumbs = pickedThumbnails.toMap()
                    scope.launch { sheetState.hide() }.invokeOnCompletion {
                        onAdd(ids, thumbs)
                    }
                },
            )
            HorizontalDivider(color = Color.White.copy(alpha = 0.08f))
            if (!libraryViewModel.hasLoaded) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    androidx.compose.material3.CircularProgressIndicator(color = Color.White)
                }
            } else if (libraryViewModel.videos.isEmpty()) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.VideocamOff,
                            contentDescription = null,
                            tint = TurnipTheme.colors.secondary,
                            modifier = Modifier.size(36.dp),
                        )
                        Text(
                            text = "No Videos Available",
                            style = TurnipTheme.typography.headline,
                            color = Color.White,
                        )
                    }
                }
            } else {
                BoxWithConstraints(Modifier.fillMaxSize()) {
                    val columns = GalleryGrid.columnCount(maxWidth.value.toDouble())
                    val spacing = GalleryGrid.spacing.dp
                    LazyVerticalGrid(
                        columns = GridCells.Fixed(columns),
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(vertical = spacing),
                        verticalArrangement = Arrangement.spacedBy(spacing),
                        horizontalArrangement = Arrangement.spacedBy(spacing),
                    ) {
                        itemsIndexed(
                            items = libraryViewModel.videos,
                            key = { _, asset -> asset.localIdentifier },
                            contentType = { _, _ -> "picker-video" },
                        ) { index, asset ->
                            val identifier = asset.localIdentifier
                            val order = selectedIdentifiers.indexOf(identifier).takeIf { it >= 0 }?.plus(1)
                            LaunchedEffect(identifier) {
                                libraryViewModel.tileAppeared(index)
                            }
                            VideoTileView(
                                asset = asset,
                                thumbnails = libraryViewModel.thumbnails,
                                revision = libraryViewModel.thumbnails.revision(asset),
                                isResolving = false,
                                downloadProgress = null,
                                modifier = Modifier.clickable(
                                    interactionSource = null,
                                    indication = null,
                                    role = Role.Button,
                                ) {
                                    if (identifier in selectedIdentifiers) {
                                        selectedIdentifiers.remove(identifier)
                                    } else {
                                        selectedIdentifiers.add(identifier)
                                    }
                                },
                                onImageLoaded = { bitmap ->
                                    if (bitmap != null) {
                                        pickedThumbnails[identifier] = bitmap
                                    }
                                },
                                showsSelectionBadge = true,
                                selectionOrder = order,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PickerHeader(
    selectedCount: Int,
    isSubmitting: Boolean,
    onCancel: () -> Unit,
    onAdd: () -> Unit,
) {
    val canAdd = selectedCount > 0 && !isSubmitting
    val addTitle = if (selectedCount > 0) "Add ($selectedCount)" else "Add"
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TextButton(
            onClick = onCancel,
            modifier = Modifier
                .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                .testTag("spinach-picker-cancel"),
        ) {
            Text(
                text = "Cancel",
                style = TurnipTheme.typography.body,
                color = TurnipTheme.colors.secondary,
            )
        }
        Text(
            text = "Add Clips",
            style = TurnipTheme.typography.headline,
            color = Color.White,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .weight(1f)
                .semantics { heading() },
        )
        Box(
            modifier = Modifier
                .clip(CircleShape)
                .background(
                    if (canAdd) SpinachGreen else Color.White.copy(alpha = 0.12f),
                    CircleShape,
                )
                .clickable(
                    enabled = canAdd,
                    interactionSource = null,
                    indication = ripple(),
                    role = Role.Button,
                    onClick = onAdd,
                )
                .heightIn(min = 36.dp)
                .padding(horizontal = 16.dp)
                .testTag("spinach-picker-add"),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = addTitle,
                style = TurnipTheme.typography.subheadline.weight(FontWeight.SemiBold),
                color = if (canAdd) Color.Black else TurnipTheme.colors.secondary,
            )
        }
    }
}
