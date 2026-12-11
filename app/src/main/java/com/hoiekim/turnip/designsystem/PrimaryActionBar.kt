package com.hoiekim.turnip.designsystem

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

/**
 * The app's one full-width prominent call-to-action, pinned to the bottom of a screen: "Analyze clips", "Done". Shared
 * so every caller gets the same full-width filled button rather than each screen hand-rolling one that drifts.
 *
 * An optional [PrimaryActionBar.SecondaryAction] draws a plain text button under the prominent one, inside the same
 * material bar — the quieter alternative to the main call ("Clip manually" under "Analyze clips"). Part of this
 * component rather than a sibling the caller stacks below it: a button outside the bar would sit on the screen's own
 * backdrop between the bar and the navigation bar, reading as a stray link rather than the bar's second choice.
 *
 * Place it at the bottom of the screen (iOS's `.safeAreaInset(edge: .bottom)`): its material reaches under the
 * system navigation bar and the keyboard while its buttons stay above them.
 */
@Composable
fun PrimaryActionBar(
    title: String,
    modifier: Modifier = Modifier,
    isEnabled: Boolean = true,
    secondary: PrimaryActionBar.SecondaryAction? = null,
    action: () -> Unit,
) {
    val hairline = SurfaceMaterial.thin.hairline
    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(SurfaceMaterial.thin.fill)
            .drawBehind { drawLine(hairline, Offset.Zero, Offset(size.width, 0f), strokeWidth = 1f) }
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Button(
            onClick = action,
            enabled = isEnabled,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 52.dp),
        ) {
            Text(title, style = TurnipTheme.typography.body.weight(FontWeight.SemiBold))
        }
        if (secondary != null) {
            TextButton(onClick = secondary.action, enabled = isEnabled) {
                Text(secondary.title, style = TurnipTheme.typography.body)
            }
        }
    }
}

object PrimaryActionBar {
    /** The quieter second choice under the prominent button. */
    class SecondaryAction(val title: String, val action: () -> Unit)
}
