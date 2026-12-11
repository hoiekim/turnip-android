package com.hoiekim.turnip.contribution

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.hoiekim.turnip.designsystem.TurnipTheme
import com.hoiekim.turnip.settings.SettingsList

/**
 * SwiftUI's inset-grouped `List` as the contribution screens use it, inside a sheet: an uppercase header, rounded
 * cells on the sheet's `secondarySystemBackground` divided by hairlines, then a footer. The caller insets the section
 * from the screen's edges. [GroupedSection] collects its rows the way
 * a SwiftUI `Section` does, so rows can come and go with the state that shows them, each keyed so its state follows
 * it.
 */
internal object GroupedList {
    // The same metrics as Settings' list (`settings.SettingsList`), which the account section sits in.
    val cornerRadius = SettingsList.cardShapeRadius
    val rowMinHeight = SettingsList.rowMinHeight
    val rowHorizontalPadding = SettingsList.rowHorizontalPadding
    val rowVerticalPadding = 11.dp

    /** How far a section sits in from the screen's edges. */
    val sectionInset = SettingsList.horizontalMargin

    /** The gap between one section's footer and the next section's header. */
    val sectionSpacing = SettingsList.sectionSpacing
}

/** The rows of a [GroupedSection], in order. */
internal class GroupedRows {
    val rows = mutableListOf<Pair<Any, @Composable () -> Unit>>()

    fun row(key: Any, content: @Composable () -> Unit) {
        rows += key to content
    }
}

@Composable
internal fun GroupedSection(
    modifier: Modifier = Modifier,
    header: String? = null,
    footer: (@Composable () -> Unit)? = null,
    rows: GroupedRows.() -> Unit,
) {
    val entries = GroupedRows().apply(rows).rows
    Column(modifier.fillMaxWidth()) {
        if (header != null) {
            // Grouped lists set their section headers in capitals, as SwiftUI's do.
            Text(
                header.uppercase(),
                style = TurnipTheme.typography.footnote,
                color = TurnipTheme.colors.secondary,
                modifier = Modifier
                    .padding(start = GroupedList.rowHorizontalPadding, end = GroupedList.rowHorizontalPadding)
                    .padding(bottom = 6.dp)
                    .semantics { heading() },
            )
        }
        if (entries.isNotEmpty()) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(GroupedList.cornerRadius))
                    .background(TurnipTheme.colors.tertiarySystemBackground),
            ) {
                entries.forEachIndexed { index, (rowKey, content) ->
                    key(rowKey) {
                        if (index > 0) {
                            HorizontalDivider(
                                modifier = Modifier.padding(start = GroupedList.rowHorizontalPadding),
                                thickness = Dp.Hairline,
                                color = TurnipTheme.colors.separator,
                            )
                        }
                        CompositionLocalProvider(
                            LocalTextStyle provides TurnipTheme.typography.body,
                            LocalContentColor provides TurnipTheme.colors.primary,
                        ) {
                            content()
                        }
                    }
                }
            }
        }
        if (footer != null) {
            Box(Modifier.padding(horizontal = GroupedList.rowHorizontalPadding).padding(top = 6.dp)) {
                CompositionLocalProvider(
                    LocalTextStyle provides TurnipTheme.typography.footnote,
                    LocalContentColor provides TurnipTheme.colors.secondary,
                ) {
                    footer()
                }
            }
        }
    }
}

/** A plain row of text: a `Text` in a `List`. */
@Composable
internal fun GroupedTextRow(text: String, modifier: Modifier = Modifier, style: TextStyle = LocalTextStyle.current) {
    Text(
        text,
        style = style,
        color = LocalContentColor.current,
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = GroupedList.rowMinHeight)
            .padding(horizontal = GroupedList.rowHorizontalPadding, vertical = GroupedList.rowVerticalPadding),
    )
}

/** A `Label` row: the icon, tinted like a list's, then the title. */
@Composable
internal fun GroupedLabelRow(
    icon: ImageVector,
    modifier: Modifier = Modifier,
    iconTint: Color = TurnipTheme.colors.accent,
    title: @Composable () -> Unit,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = GroupedList.rowMinHeight)
            .padding(horizontal = GroupedList.rowHorizontalPadding, vertical = GroupedList.rowVerticalPadding),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, tint = iconTint, modifier = Modifier.size(22.dp))
        Box(Modifier.weight(1f)) { title() }
    }
}

/** A `Toggle` row: the whole row flips the switch, which reads as one switch to accessibility. */
@Composable
internal fun GroupedToggleRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = GroupedList.rowMinHeight)
            .toggleable(value = checked, enabled = enabled, role = Role.Switch, onValueChange = onCheckedChange)
            .padding(horizontal = GroupedList.rowHorizontalPadding, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            title,
            style = TurnipTheme.typography.body,
            color = if (enabled) TurnipTheme.colors.primary else TurnipTheme.colors.tertiary,
            modifier = Modifier.weight(1f),
        )
        Switch(
            checked = checked,
            onCheckedChange = null,
            enabled = enabled,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Color.White,
                checkedTrackColor = TurnipTheme.colors.green,
                checkedBorderColor = Color.Transparent,
                uncheckedThumbColor = Color.White,
                uncheckedTrackColor = TurnipTheme.colors.systemFill,
                uncheckedBorderColor = Color.Transparent,
            ),
        )
    }
}

/** A `Button` row: accent text, or red for a destructive one, greyed while disabled. */
@Composable
internal fun GroupedButtonRow(
    title: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    isDestructive: Boolean = false,
) {
    val tint = when {
        !enabled -> TurnipTheme.colors.tertiary
        isDestructive -> TurnipTheme.colors.red
        else -> TurnipTheme.colors.accent
    }
    Text(
        title,
        style = TurnipTheme.typography.body,
        color = tint,
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = GroupedList.rowMinHeight)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = GroupedList.rowHorizontalPadding, vertical = GroupedList.rowVerticalPadding),
    )
}
