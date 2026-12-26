package com.hoiekim.turnip.home

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import com.hoiekim.turnip.R
import com.hoiekim.turnip.designsystem.ScreenHeaderMetrics
import com.hoiekim.turnip.designsystem.SurfaceMaterial

private val SPINACH_ACCENT = Color(0xFF30D158)
private val TURNIP_ACCENT = Color(0xFFDA4198)

/**
 * The Gallery tab's top-leading brand toggle between Turnip (single-video clip creation) and Spinach (multi-video
 * patching). Replaces the static [HomeHeader] logo on Home while keeping the same row height and horizontal alignment
 * so Home's trailing filter/settings controls and Profile's header stay lined up.
 */
@Composable
fun GalleryModeHeader(
    mode: GalleryMode,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val label = if (mode == GalleryMode.turnip) "Turnip mode" else "Spinach mode"
    val hint = if (mode == GalleryMode.turnip) {
        "Tap to switch to Spinach mode"
    } else {
        "Tap to switch to Turnip mode"
    }
    Box(
        modifier
            .fillMaxWidth()
            .heightIn(min = ScreenHeaderMetrics.itemRowHeight)
            .padding(horizontal = 16.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        val borderColor = if (mode == GalleryMode.spinach) {
            SPINACH_ACCENT.copy(alpha = 0.5f)
        } else {
            SurfaceMaterial.glass.hairline
        }
        Row(
            modifier = Modifier
                .clip(CircleShape)
                .background(SurfaceMaterial.ultraThin.fill, CircleShape)
                .border(1.dp, borderColor, CircleShape)
                .clickable(
                    interactionSource = null,
                    indication = ripple(),
                    role = Role.Button,
                    onClick = onToggle,
                )
                .heightIn(min = 44.dp)
                .padding(horizontal = 10.dp, vertical = 6.dp)
                .clearAndSetSemantics {
                    contentDescription = label
                    stateDescription = hint
                    role = Role.Button
                    heading()
                }
                .testTag("gallery-mode-toggle"),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            AnimatedContent(
                targetState = mode,
                transitionSpec = {
                    (fadeIn() + scaleIn(initialScale = 0.94f)).togetherWith(fadeOut())
                },
                label = "gallery-mode-logo",
            ) { currentMode ->
                Image(
                    painter = painterResource(
                        if (currentMode == GalleryMode.turnip) {
                            R.drawable.title_logo
                        } else {
                            R.drawable.spinach_title_logo
                        },
                    ),
                    contentDescription = null,
                    modifier = Modifier.height(30.dp),
                    contentScale = ContentScale.Fit,
                )
            }
            ModeIndicatorDots(mode)
        }
    }
}

@Composable
private fun ModeIndicatorDots(mode: GalleryMode) {
    Row(
        modifier = Modifier
            .background(Color.Black.copy(alpha = 0.35f), CircleShape)
            .padding(horizontal = 6.dp, vertical = 5.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(7.dp)
                .background(
                    if (mode == GalleryMode.turnip) TURNIP_ACCENT else Color.White.copy(alpha = 0.28f),
                    CircleShape,
                ),
        )
        Box(
            Modifier
                .size(7.dp)
                .background(
                    if (mode == GalleryMode.spinach) SPINACH_ACCENT else Color.White.copy(alpha = 0.28f),
                    CircleShape,
                ),
        )
    }
}
