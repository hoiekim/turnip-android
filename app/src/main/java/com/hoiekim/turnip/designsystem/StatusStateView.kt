package com.hoiekim.turnip.designsystem

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

/**
 * The app's one "nothing to show, here's why" layout — an icon, a title, a message, and optional actions below.
 * Every empty/denied/error state in the app (Home's empty grid, gallery/camera access denied, Processing's failure,
 * the editor's load failure) is this same shape, so icon size and title style can't drift apart across screens that
 * otherwise agree. [systemImage] is the SF Symbol's nearest Material icon.
 */
@Composable
fun StatusStateView(
    systemImage: ImageVector,
    title: String,
    message: String,
    modifier: Modifier = Modifier,
    actions: @Composable ColumnScope.() -> Unit = {},
) {
    Column(
        modifier = modifier.padding(32.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(
            imageVector = systemImage,
            // The title below says in words what the glyph says in a picture, so leaving it in the tree makes a
            // listener sit through the glyph's name before reaching the sentence that matters.
            contentDescription = null,
            modifier = Modifier.size(44.dp),
            tint = TurnipTheme.colors.secondary,
        )
        Text(
            text = title,
            style = TurnipTheme.typography.title3.weight(FontWeight.SemiBold),
            textAlign = TextAlign.Center,
        )
        Text(
            text = message,
            style = TurnipTheme.typography.subheadline,
            color = TurnipTheme.colors.secondary,
            textAlign = TextAlign.Center,
        )
        actions()
    }
}
