package com.hoiekim.turnip.designsystem

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.isSpecified

/**
 * A circular icon button floating directly over media (video/photo content) — Processing's cancel and back chevron
 * (with [ScrimTextButton]'s "Clip it" across from them), the editor's and the clip list's back chevrons, the editor's
 * Auto follow and Auto rotate toggles, Camera's cancel/exposure/flash/flip buttons (forced to
 * [ScrimIconButton.Style.scrim]). The one shape every screen's chevron takes, so the control reads the same across
 * the flow's cross-fades. One shared definition instead of each screen re-declaring the same background;
 * [diameter]/[font] stay per call site since a full-screen overlay button and a small in-tile corner button are
 * genuinely different scales, not the same button drifting.
 *
 * Its layout is at least 48 dp square — Android's minimum touch target (iOS's 44 pt floor, docs/ACCESSIBILITY.md) —
 * with the circle centered in it, so a smaller [diameter] keeps a full-size tappable area without changing what's
 * drawn, and a header row places it as Material's top bar places its icon buttons ([ScreenHeaderMetrics]).
 */
@Composable
fun ScrimIconButton(
    systemImage: ImageVector,
    accessibilityLabel: String,
    modifier: Modifier = Modifier,
    diameter: Dp = 44.dp,
    font: TextStyle = ScrimIconButton.defaultFont,
    style: ScrimIconButton.Style = ScrimIconButton.Style.glass,
    tint: Color? = null,
    isBusy: Boolean = false,
    action: () -> Unit,
) {
    Box(
        modifier = modifier
            .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
            .clickable(
                interactionSource = null,
                indication = ripple(bounded = false, radius = diameter / 2),
                role = Role.Button,
                onClick = action,
            )
            .semantics { contentDescription = accessibilityLabel },
        contentAlignment = Alignment.Center,
    ) {
        ScrimIconGlyph(
            systemImage = systemImage,
            diameter = diameter,
            font = font,
            style = style,
            tint = tint,
            isBusy = isBusy,
        )
    }
}

object ScrimIconButton {
    /**
     * Android has no system glass, so [glass] (the default) is the translucent dark [SurfaceMaterial.glass], hairline
     * edge included; [scrim] is the flat dark backing alone. Camera's buttons force [scrim]: glass didn't read well
     * floating directly over a live camera feed, unlike Processing's buttons over a paused frame.
     */
    enum class Style { glass, scrim }

    /** `.body.weight(.semibold)`: the glyph size of a full-size overlay button. */
    val defaultFont: TextStyle get() = TurnipTheme.typography.body.weight(FontWeight.SemiBold)
}

/**
 * [ScrimIconButton]'s drawn circle on its own, for a control whose label has to be a bare glyph rather than a nested
 * button: a menu's anchor, which a nested button would fight for the tap.
 *
 * [tint] is the circle's color while a toggle is on, in place of the glass or scrim; `null` while it is off, and for
 * a button that isn't a toggle. [isBusy] shows a spinner in place of the glyph while the button's work runs.
 */
@Composable
fun ScrimIconGlyph(
    systemImage: ImageVector,
    modifier: Modifier = Modifier,
    diameter: Dp = 44.dp,
    font: TextStyle = ScrimIconButton.defaultFont,
    style: ScrimIconButton.Style = ScrimIconButton.Style.glass,
    tint: Color? = null,
    isBusy: Boolean = false,
) {
    val backing = when (style) {
        // Tinted glass rather than a flat fill, so an on toggle keeps the same edge as the buttons beside it.
        ScrimIconButton.Style.glass -> Modifier
            .background(tint ?: SurfaceMaterial.glass.fill, CircleShape)
            .border(Dp.Hairline, SurfaceMaterial.glass.hairline, CircleShape)
        ScrimIconButton.Style.scrim -> Modifier.background(tint ?: TurnipTheme.colors.scrim, CircleShape)
    }
    Box(modifier.size(diameter).then(backing), contentAlignment = Alignment.Center) {
        if (isBusy) {
            CircularProgressIndicator(modifier = Modifier.size(20.dp), color = Color.White, strokeWidth = 2.dp)
        } else {
            Icon(
                imageVector = systemImage,
                contentDescription = null,
                modifier = Modifier.size(glyphSize(font)),
                tint = Color.White,
            )
        }
    }
}

/**
 * The size a Material icon is drawn at to stand where an SF Symbol set in [font] would: SF Symbols scale with the
 * text style they're set in (and with Dynamic Type), and a Material icon's glyph fills about three quarters of its
 * box, so the box is a little larger than the font. Scales with the font scale, as the symbols do.
 */
@Composable
internal fun glyphSize(font: TextStyle): Dp {
    val fontSize = if (font.fontSize.isSpecified) font.fontSize else TurnipTheme.typography.body.fontSize
    return with(LocalDensity.current) { fontSize.toDp() } * 1.3f
}
