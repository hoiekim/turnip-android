package com.hoiekim.turnip.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsBottomHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.hoiekim.turnip.contribution.*
import com.hoiekim.turnip.designsystem.*

/**
 * Configuration screen (`docs/UIUX.md` § "Settings"): the preferences the app exposes, each taking effect the next
 * time its integration point runs rather than needing a restart — analysis mode on the next Record tap, the album
 * and contributing on the next save, granularity on the next analysis run. Presented as a sheet from Home's gear
 * button rather than pushed onto the main flow, since it isn't part of "pick a video, get clips" and has nothing to
 * hand back to that flow.
 *
 * Draws the sheet's whole content, header included — the title with "Done" ([onDismiss]) at its trailing end — over
 * the grouped list's own background; the sheet presenting it places it below the status bar and handles system Back.
 */
@Suppress("ModifierParameter") // The UI contract's fixed order: the Swift init's parameters, then modifier.
@Composable
fun SettingsView(
    settings: TurnipSettingsStore,
    account: FarmAccount = FarmAccount.shared,
    outbox: ContributionOutbox = ContributionOutbox.shared,
    onDismiss: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    // Not offered until the device's region has been read, so the switch never shows and then vanishes.
    var contributionAvailability by remember { mutableStateOf(ContributionRegion.Availability.unavailableHere) }
    LaunchedEffect(Unit) {
        contributionAvailability = ContributionRegion.currentAvailability()
        if (contributionAvailability != ContributionRegion.Availability.available) settings.contributesClips = false
    }

    Column(modifier.fillMaxSize().background(SettingsList.background)) {
        SettingsHeader(onDismiss = onDismiss)
        Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState())) {
            SettingsSection(
                header = "Camera",
                footer = "Real-time scores pose while you record and skips analysis for a take it fully covers. " +
                    "Offline always analyzes after you stop recording.",
            ) {
                AnalysisModePicker(
                    selection = settings.analysisMode,
                    onSelectionChange = { settings.analysisMode = it },
                )
            }

            SettingsSection(
                header = "Saved clips",
                footer = "Off saves clips the way Gallery saves any new video, with no album.",
            ) {
                SettingsToggle(
                    title = "Save to an album",
                    checked = settings.autoAddToAlbum,
                    onCheckedChange = { settings.autoAddToAlbum = it },
                    modifier = Modifier.testTag("settings-auto-add-album"),
                )
                if (settings.autoAddToAlbum) {
                    SettingsDivider()
                    AlbumNameField(value = settings.albumName, onValueChange = { settings.albumName = it })
                }
            }

            SettingsSection(
                header = "Analysis",
                footer = "Frames sampled per second of footage. Higher can catch faster motion; lower analyzes " +
                    "faster. Defaults to ${TurnipSettings.defaultGranularity}.",
            ) {
                GranularityStepper(
                    value = settings.analysisGranularity,
                    onValueChange = { settings.setAnalysisGranularity(it) },
                )
            }

            SettingsSection(
                header = null,
                footer = "Proposals and name suggestions adapt to the clips you save. This stays on this phone.",
            ) {
                SettingsToggle(
                    title = "Learn from my clips",
                    checked = settings.learnsFromClips,
                    onCheckedChange = { settings.learnsFromClips = it },
                    modifier = Modifier.testTag("settings-learn-from-clips"),
                )
            }

            if (account.isAvailable) {
                FarmAccountSection(
                    account = account,
                    outbox = outbox,
                    contributesClips = settings.contributesClips,
                    onContributesClipsChange = { settings.contributesClips = it },
                    availability = contributionAvailability,
                )
            }
            Spacer(Modifier.height(SettingsList.sectionSpacing))
            Spacer(Modifier.windowInsetsBottomHeight(WindowInsets.safeDrawing))
        }
    }
}

/**
 * The look of [SettingsView]'s list: iOS's inset grouped form in a dark sheet — the elevated grouped background,
 * sections as rounded cards of rows, a small header over each and a footnote under it. [SettingsSection],
 * [SettingsToggle] and [SettingsDivider] build on it; a section another screen part contributes to the list
 * (`FarmAccountSection`) lays itself out with them too, so the list reads as one.
 */
object SettingsList {
    /** `systemGroupedBackground`, elevated as a sheet draws it in dark mode. */
    val background = TurnipColors.secondarySystemBackground

    /** `secondarySystemGroupedBackground`, elevated: a section's card. */
    val cardBackground = TurnipColors.tertiarySystemBackground
    val cardShapeRadius = 26.dp
    val cardShape = RoundedCornerShape(cardShapeRadius)
    val horizontalMargin = 16.dp
    val rowHorizontalPadding = 20.dp
    val rowMinHeight = 52.dp
    val sectionSpacing = 24.dp
}

/**
 * One section of [SettingsView]'s list: [header] (upper-cased, as a grouped form shows it) over a card holding
 * [content]'s rows, separated by [SettingsDivider]s, and [footer] under it.
 */
@Composable
fun SettingsSection(
    header: String?,
    footer: String?,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(modifier.fillMaxWidth().padding(top = SettingsList.sectionSpacing)) {
        if (header != null) {
            Text(
                header.uppercase(),
                modifier = Modifier
                    .padding(horizontal = SettingsList.horizontalMargin + SettingsList.rowHorizontalPadding)
                    .padding(bottom = 8.dp)
                    .semantics {
                        heading()
                        contentDescription = header
                    },
                style = TurnipTheme.typography.footnote,
                color = TurnipTheme.colors.secondary,
            )
        }
        Column(
            Modifier
                .padding(horizontal = SettingsList.horizontalMargin)
                .fillMaxWidth()
                .clip(SettingsList.cardShape)
                .background(SettingsList.cardBackground),
            content = content,
        )
        if (footer != null) {
            Text(
                footer,
                modifier = Modifier
                    .padding(horizontal = SettingsList.horizontalMargin + SettingsList.rowHorizontalPadding)
                    .padding(top = 8.dp),
                style = TurnipTheme.typography.footnote,
                color = TurnipTheme.colors.secondary,
            )
        }
    }
}

/** A switch row: [title] with the system switch at its trailing end, the whole row toggling it. */
@Composable
fun SettingsToggle(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier
            .fillMaxWidth()
            .heightIn(min = SettingsList.rowMinHeight)
            .toggleable(value = checked, role = Role.Switch, onValueChange = onCheckedChange)
            .padding(horizontal = SettingsList.rowHorizontalPadding),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, modifier = Modifier.weight(1f), style = TurnipTheme.typography.body)
        Switch(checked = checked, onCheckedChange = null)
    }
}

/** The hairline between two rows of a section, inset from the leading edge as the rows' text is. */
@Composable
fun SettingsDivider() {
    HorizontalDivider(
        modifier = Modifier.padding(start = SettingsList.rowHorizontalPadding),
        thickness = 0.5.dp,
        color = TurnipTheme.colors.separator,
    )
}

/** The title row, standing in for the sheet's inline navigation bar: "Settings" centered, "Done" trailing. */
@Composable
private fun SettingsHeader(onDismiss: () -> Unit) {
    Box(Modifier.fillMaxWidth().height(ScreenHeaderMetrics.barHeight)) {
        Text(
            "Settings",
            modifier = Modifier.align(Alignment.Center).semantics { heading() },
            style = TurnipTheme.typography.headline,
        )
        TextButton(
            onClick = onDismiss,
            modifier = Modifier
                .align(Alignment.CenterEnd)
                .padding(end = 8.dp)
                .testTag("settings-done"),
        ) {
            Text("Done", style = TurnipTheme.typography.body.weight(FontWeight.SemiBold))
        }
    }
}

/** "Analysis mode": the segmented Real-time / Offline control, its label read rather than shown, as on iOS. */
@Composable
private fun AnalysisModePicker(selection: AnalysisMode, onSelectionChange: (AnalysisMode) -> Unit) {
    SingleChoiceSegmentedButtonRow(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 8.dp)
            .semantics { contentDescription = "Analysis mode" }
            .testTag("settings-analysis-mode"),
    ) {
        val modes = AnalysisMode.entries
        modes.forEachIndexed { index, mode ->
            SegmentedButton(
                selected = selection == mode,
                onClick = { onSelectionChange(mode) },
                shape = SegmentedButtonDefaults.itemShape(index = index, count = modes.size),
                // A segmented control marks its choice with the segment's fill alone, no check mark.
                icon = {},
                label = { Text(mode.label) },
            )
        }
    }
}

/** "Album name": the album the saved clips go into, a plain text row with no autocorrection. */
@Composable
private fun AlbumNameField(value: String, onValueChange: (String) -> Unit) {
    BasicTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = SettingsList.rowMinHeight)
            .semantics { contentDescription = "Album name" }
            .testTag("settings-album-name"),
        textStyle = TurnipTheme.typography.body.copy(color = TurnipTheme.colors.primary),
        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
        singleLine = true,
        cursorBrush = SolidColor(TurnipTheme.colors.accent),
        decorationBox = { innerTextField ->
            Box(
                Modifier.padding(horizontal = SettingsList.rowHorizontalPadding),
                contentAlignment = Alignment.CenterStart,
            ) {
                if (value.isEmpty()) {
                    Text("Album name", style = TurnipTheme.typography.body, color = TurnipTheme.colors.tertiary)
                }
                innerTextField()
            }
        },
    )
}

/**
 * "Granularity: N" with a stepper at its trailing end, within [TurnipSettings.granularityRange]. The steps go through
 * the store's clamping setter, so an out-of-range value never reaches storage.
 */
@Composable
private fun GranularityStepper(value: Int, onValueChange: (Int) -> Unit) {
    val range = TurnipSettings.granularityRange
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = SettingsList.rowMinHeight)
            .padding(start = SettingsList.rowHorizontalPadding, end = 12.dp)
            .testTag("settings-granularity"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("Granularity: $value", modifier = Modifier.weight(1f), style = TurnipTheme.typography.body)
        Row(
            Modifier.clip(RoundedCornerShape(50)).background(TurnipTheme.colors.tertiarySystemFill),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            IconButton(onClick = { onValueChange(value - 1) }, enabled = value > range.first) {
                Icon(Icons.Filled.Remove, contentDescription = "Decrement")
            }
            Box(Modifier.width(0.5.dp).height(18.dp).background(TurnipTheme.colors.separator))
            IconButton(onClick = { onValueChange(value + 1) }, enabled = value < range.last) {
                Icon(Icons.Filled.Add, contentDescription = "Increment", modifier = Modifier.size(24.dp))
            }
        }
    }
}
