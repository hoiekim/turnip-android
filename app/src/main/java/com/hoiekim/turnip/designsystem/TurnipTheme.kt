package com.hoiekim.turnip.designsystem

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.sp

/**
 * The app's Compose theme: always dark (the iOS app forces `.preferredColorScheme(.dark)`, a v1 product decision,
 * docs/UIUX.md), black backgrounds, white text, and the iOS system accent — the asset catalog's `AccentColor` is
 * left unset, so iOS draws systemBlue, `#0A84FF` in dark mode. Wrap the whole app in it once, at the root.
 *
 * Material components (alerts, sheets, menus, buttons) keep Material's own type roles and shapes, since they are
 * the operating system's components; the theme only gives them the app's neutral dark surfaces and accent. Text the
 * app sets itself reads [TurnipTheme.typography], named after the iOS text styles so ported views read the same
 * (`.font(.headline)` → `style = TurnipTheme.typography.headline`), and defaults to [TurnipTypography.body] as a
 * SwiftUI `Text` does.
 *
 * It also makes this composition the host of [postAccessibilityAnnouncement]'s announcements.
 */
@Composable
fun TurnipTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = TurnipColorScheme) {
        CompositionLocalProvider(
            LocalContentColor provides TurnipTheme.colors.primary,
            LocalTextStyle provides TurnipTheme.typography.body,
        ) {
            AccessibilityAnnouncement.Host()
            content()
        }
    }
}

/** [TurnipTheme]'s values, read as `TurnipTheme.colors.accent` / `TurnipTheme.typography.headline`. */
object TurnipTheme {
    val colors: TurnipColors = TurnipColors
    val typography: TurnipTypography = TurnipTypography
}

/**
 * The iOS semantic colors the app uses, at their dark-mode values (the only mode it has). `primary` … `quaternary`
 * are SwiftUI's hierarchical foreground styles (`.foregroundStyle(.secondary)` → `TurnipTheme.colors.secondary`).
 */
object TurnipColors {
    /** systemBlue in dark mode: the app's tint, `Color.accentColor`. */
    val accent = Color(0xFF0A84FF)

    /** `systemBackground`: every screen's black. */
    val background = Color.Black
    val secondarySystemBackground = Color(0xFF1C1C1E)
    val tertiarySystemBackground = Color(0xFF2C2C2E)

    /** `label` / `.primary`. */
    val primary = Color.White

    /** `secondaryLabel` / `.secondary`. */
    val secondary = Color(0xEB, 0xEB, 0xF5).copy(alpha = 0.6f)

    /** `tertiaryLabel` / `.tertiary`. */
    val tertiary = Color(0xEB, 0xEB, 0xF5).copy(alpha = 0.3f)

    /** `quaternaryLabel` / `.quaternary`. */
    val quaternary = Color(0xEB, 0xEB, 0xF5).copy(alpha = 0.16f)

    val systemFill = Color(0x78, 0x78, 0x80).copy(alpha = 0.36f)
    val secondarySystemFill = Color(0x78, 0x78, 0x80).copy(alpha = 0.32f)
    val tertiarySystemFill = Color(0x76, 0x76, 0x80).copy(alpha = 0.24f)
    val quaternarySystemFill = Color(0x76, 0x76, 0x80).copy(alpha = 0.18f)
    val separator = Color(0x54, 0x54, 0x58).copy(alpha = 0.6f)

    val red = Color(0xFFFF453A)
    val orange = Color(0xFFFF9F0A)
    val yellow = Color(0xFFFFD60A)
    val green = Color(0xFF30D158)
    val gray = Color(0xFF8E8E93)

    /**
     * The flat translucent dark backing the app puts behind white glyphs and text over media
     * (`Color.black.opacity(0.4)`): the scrim buttons, the playback pill, the saving overlay.
     */
    val scrim = Color.Black.copy(alpha = 0.4f)
}

/**
 * The iOS text styles at the default Dynamic Type size, in `sp` so the system font scale grows them as Dynamic Type
 * does. Each keeps the style's iOS size, leading and weight; the font is the platform's own.
 */
object TurnipTypography {
    val largeTitle = textStyle(size = 34, leading = 41)
    val title = textStyle(size = 28, leading = 34)
    val title2 = textStyle(size = 22, leading = 28)
    val title3 = textStyle(size = 20, leading = 25)
    val headline = textStyle(size = 17, leading = 22, weight = FontWeight.SemiBold)
    val body = textStyle(size = 17, leading = 22)
    val callout = textStyle(size = 16, leading = 21)
    val subheadline = textStyle(size = 15, leading = 20)
    val footnote = textStyle(size = 13, leading = 18)
    val caption = textStyle(size = 12, leading = 16)
    val caption2 = textStyle(size = 11, leading = 13)

    private fun textStyle(size: Int, leading: Int, weight: FontWeight = FontWeight.Normal) =
        TextStyle(fontSize = size.sp, lineHeight = leading.sp, fontWeight = weight, letterSpacing = 0.sp)
}

/** SwiftUI's `Font.weight(_:)`: `.subheadline.weight(.semibold)` → `typography.subheadline.weight(SemiBold)`. */
fun TextStyle.weight(weight: FontWeight): TextStyle = copy(fontWeight = weight)

/**
 * The iOS materials and Liquid Glass, as translucent dark surfaces: Android has no system glass, and a blur would be
 * a dependency of its own, so each is a dark fill at partial opacity with a hairline edge that separates it from
 * whatever bright frame sits under it. Contrast for white text and glyphs over arbitrary video is the job they keep.
 */
enum class SurfaceMaterial(val fill: Color, val hairline: Color) {
    /** Liquid Glass (`.glassEffect`): the floating controls over media. */
    glass(Color.Black.copy(alpha = 0.4f), Color.White.copy(alpha = 0.16f)),

    /** `.ultraThinMaterial`. */
    ultraThin(Color(0xFF1C1C1E).copy(alpha = 0.6f), Color.White.copy(alpha = 0.1f)),

    /** `.thinMaterial`. */
    thin(Color(0xFF1C1C1E).copy(alpha = 0.82f), Color.White.copy(alpha = 0.1f)),
}

/** Draws [material] behind the content, in [shape], with its hairline edge. */
fun Modifier.surfaceMaterial(material: SurfaceMaterial, shape: Shape = RectangleShape): Modifier =
    background(material.fill, shape).border(Dp.Hairline, material.hairline, shape)

/** Material's roles filled from the iOS dark palette, so system components sit on neutral greys, not tinted ones. */
private val TurnipColorScheme = darkColorScheme(
    primary = TurnipColors.accent,
    onPrimary = Color.White,
    primaryContainer = TurnipColors.accent,
    onPrimaryContainer = Color.White,
    secondary = TurnipColors.accent,
    onSecondary = Color.White,
    secondaryContainer = TurnipColors.tertiarySystemBackground,
    onSecondaryContainer = Color.White,
    tertiary = TurnipColors.accent,
    onTertiary = Color.White,
    background = TurnipColors.background,
    onBackground = Color.White,
    surface = TurnipColors.background,
    onSurface = Color.White,
    surfaceVariant = TurnipColors.tertiarySystemBackground,
    // `.secondary` over black, opaque: Material reads this role as text.
    onSurfaceVariant = Color(0xFF8D8D93),
    surfaceTint = Color.Transparent,
    inverseSurface = Color.White,
    inverseOnSurface = Color.Black,
    error = TurnipColors.red,
    onError = Color.White,
    outline = Color(0xFF545458),
    outlineVariant = Color(0xFF38383A),
    scrim = Color.Black,
    surfaceBright = Color(0xFF3A3A3C),
    surfaceDim = TurnipColors.background,
    surfaceContainerLowest = TurnipColors.background,
    surfaceContainerLow = TurnipColors.secondarySystemBackground,
    surfaceContainer = TurnipColors.secondarySystemBackground,
    surfaceContainerHigh = TurnipColors.tertiarySystemBackground,
    surfaceContainerHighest = Color(0xFF3A3A3C),
)
