package com.hoiekim.turnip.designsystem

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp

/**
 * The capsule chrome behind every bare-player transport control in the app — `VideoScrubBar`'s track-plus-buttons
 * bar, and the clip editor's buttons-only pill: one font/padding/background definition both build on. Content (which
 * buttons, how they're spaced — usually a `Row`) stays with the caller, since a scrub track and a bare button pair
 * aren't the same layout.
 */
@Composable
fun PlaybackControlsPill(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Box(
        modifier
            .background(TurnipTheme.colors.scrim, CircleShape)
            .padding(horizontal = 16.dp, vertical = 10.dp),
    ) {
        CompositionLocalProvider(
            LocalTextStyle provides TurnipTheme.typography.body,
            LocalContentColor provides Color.White,
            content = content,
        )
    }
}

/**
 * A play/pause glyph button for a [PlaybackControlsPill], styled and labeled consistently wherever bare-player
 * transport controls appear.
 */
@Composable
fun PlayPauseButton(isPlaying: Boolean, modifier: Modifier = Modifier, action: () -> Unit) {
    PlaybackGlyphButton(
        icon = if (isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
        label = if (isPlaying) "Pause" else "Play",
        modifier = modifier.testTag("playback-play-pause"),
        action = action,
    )
}

/**
 * A mute glyph button for a [PlaybackControlsPill], styled and labeled consistently wherever bare-player transport
 * controls appear.
 */
@Composable
fun MuteButton(isMuted: Boolean, modifier: Modifier = Modifier, action: () -> Unit) {
    PlaybackGlyphButton(
        icon = if (isMuted) Icons.AutoMirrored.Filled.VolumeOff else Icons.AutoMirrored.Filled.VolumeUp,
        label = if (isMuted) "Unmute" else "Mute",
        modifier = modifier.testTag("playback-mute"),
        action = action,
    )
}

/**
 * A body-sized glyph, laid out at its own size: the pill's padding sits outside its buttons rather than around each
 * one, and the glyph's touch target reaches 48 dp past what it draws ([touchTarget]).
 */
@Composable
private fun PlaybackGlyphButton(icon: ImageVector, label: String, modifier: Modifier, action: () -> Unit) {
    Icon(
        imageVector = icon,
        contentDescription = label,
        tint = Color.White,
        modifier = modifier
            .clickable(
                interactionSource = null,
                indication = ripple(bounded = false, radius = 24.dp),
                role = Role.Button,
                onClick = action,
            )
            .touchTarget(insetBy = 12.dp)
            .size(glyphSize(TurnipTheme.typography.body)),
    )
}
