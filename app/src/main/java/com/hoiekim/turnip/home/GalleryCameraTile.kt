package com.hoiekim.turnip.home

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.text.font.FontWeight
import com.hoiekim.turnip.designsystem.TurnipTheme
import com.hoiekim.turnip.designsystem.glyphSize
import com.hoiekim.turnip.designsystem.weight

/**
 * The gallery's first tile: a camera glyph that opens the camera (`RootTabView`), the way a photo picker leads its
 * grid with one. Square and edge to edge like the video tiles after it, so it reads as part of the grid rather than a
 * control laid over it.
 *
 * [enabled] is SwiftUI's `.disabled(_:)` the grid applies around it: off while a tapped video resolves, since the
 * cover that resolve opens would land over the camera.
 */
@Composable
fun GalleryCameraTile(action: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    Box(
        modifier
            .aspectRatio(1f)
            .background(TurnipTheme.colors.secondarySystemFill)
            .clickable(
                enabled = enabled,
                // iOS's hint, "Records a new video.", as TalkBack's action label: "Double-tap to record a new video".
                onClickLabel = "record a new video",
                role = Role.Button,
                onClick = action,
            )
            .clearAndSetSemantics {
                contentDescription = "Camera"
                testTag = "gallery-camera-tile"
            },
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = Icons.Filled.PhotoCamera,
            contentDescription = null,
            modifier = Modifier.size(glyphSize(TurnipTheme.typography.title.weight(FontWeight.SemiBold))),
            tint = Color.White,
        )
    }
}
