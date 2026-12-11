package com.hoiekim.turnip.designsystem

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

/**
 * [ScrimIconButton]'s text counterpart: a short label in a capsule floating directly over media, where a top bar would
 * put a text action — Processing's "Clip it". The same translucent dark glass as the icon button, for the same
 * reasons; the same 44 dp drawn height as the icon button's circle, so the two sit level in one header row (its
 * touch target reaches 48 dp, Compose's minimum, past the capsule).
 */
@Composable
fun ScrimTextButton(title: String, modifier: Modifier = Modifier, action: () -> Unit) {
    Box(
        modifier = modifier
            .clip(CircleShape)
            .clickable(interactionSource = null, indication = ripple(), role = Role.Button, onClick = action)
            .heightIn(min = 44.dp)
            .surfaceMaterial(SurfaceMaterial.glass, CircleShape)
            .padding(horizontal = 16.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text = title, style = TurnipTheme.typography.body.weight(FontWeight.SemiBold), color = Color.White)
    }
}
