package com.hoiekim.turnip.spinach

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.hoiekim.turnip.designsystem.SurfaceMaterial
import com.hoiekim.turnip.designsystem.TurnipTheme
import com.hoiekim.turnip.designsystem.weight

internal val SpinachGreen = Color(0xFF30D158)

/**
 * Floating bottom bar shown in Spinach mode on the Gallery tab while one or more videos are selected, or while
 * selected videos are being prepared for patching.
 */
@Composable
fun SpinachSelectionBar(
    selectedCount: Int,
    canPatch: Boolean,
    resolution: SpinachResolutionProgress?,
    bottomInset: Dp,
    onClear: () -> Unit,
    onPatch: () -> Unit,
    onCancelResolution: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(24.dp)
    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .padding(bottom = bottomInset + 8.dp)
            .background(SurfaceMaterial.thin.fill, shape)
            .border(1.dp, SurfaceMaterial.glass.hairline, shape)
            .padding(horizontal = 16.dp, vertical = 12.dp)
            .testTag("spinach-selection-bar"),
    ) {
        if (resolution != null) {
            ResolvingRow(resolution, onCancelResolution)
        } else {
            SelectionRow(selectedCount, canPatch, onClear, onPatch)
        }
    }
}

@Composable
private fun SelectionRow(
    selectedCount: Int,
    canPatch: Boolean,
    onClear: () -> Unit,
    onPatch: () -> Unit,
) {
    val countLabel = if (selectedCount == 1) "1 video selected" else "$selectedCount videos selected"
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        TextButton(
            onClick = onClear,
            modifier = Modifier
                .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                .testTag("spinach-clear-selection"),
        ) {
            Text(
                text = "Clear",
                style = TurnipTheme.typography.subheadline.weight(FontWeight.Medium),
                color = TurnipTheme.colors.secondary,
            )
        }

        Column(
            modifier = Modifier.weight(1f),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = countLabel,
                style = TurnipTheme.typography.subheadline.weight(FontWeight.SemiBold),
                color = Color.White,
                textAlign = TextAlign.Center,
            )
            if (!canPatch) {
                Text(
                    text = "Select at least 2 videos",
                    style = TurnipTheme.typography.caption,
                    color = TurnipTheme.colors.secondary,
                    textAlign = TextAlign.Center,
                )
            }
        }

        Box(
            modifier = Modifier
                .clip(CircleShape)
                .background(
                    if (canPatch) SpinachGreen else Color.White.copy(alpha = 0.12f),
                    CircleShape,
                )
                .clickable(
                    enabled = canPatch,
                    interactionSource = null,
                    indication = ripple(),
                    role = Role.Button,
                    onClick = onPatch,
                )
                .heightIn(min = 42.dp)
                .padding(horizontal = 20.dp)
                .testTag("spinach-patch-button"),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = "Patch",
                style = TurnipTheme.typography.subheadline.weight(FontWeight.SemiBold),
                color = if (canPatch) Color.Black else TurnipTheme.colors.secondary,
            )
        }
    }
}

@Composable
private fun ResolvingRow(
    progress: SpinachResolutionProgress,
    onCancel: () -> Unit,
) {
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
                text = progress.statusTitle,
                style = TurnipTheme.typography.subheadline.weight(FontWeight.Medium),
                color = Color.White,
            )
            val fraction = progress.downloadProgress
            if (fraction != null) {
                LinearProgressIndicator(
                    progress = { fraction.toFloat().coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth(),
                    color = SpinachGreen,
                )
            }
        }
        TextButton(
            onClick = onCancel,
            modifier = Modifier
                .heightIn(min = 48.dp)
                .testTag("spinach-cancel-resolution"),
        ) {
            Text(
                text = "Cancel",
                style = TurnipTheme.typography.subheadline.weight(FontWeight.SemiBold),
                color = Color.White,
            )
        }
    }
}
