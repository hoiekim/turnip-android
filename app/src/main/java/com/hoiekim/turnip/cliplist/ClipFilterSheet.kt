package com.hoiekim.turnip.cliplist

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Help
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.hoiekim.turnip.designsystem.TurnipTheme
import com.hoiekim.turnip.designsystem.weight
import com.hoiekim.turnip.trickdetection.ClipDurationFormatter
import kotlinx.coroutines.launch

/**
 * Clip List's filters (`docs/UIUX.md` § "Clip List", [ClipFilter]), in a sheet over the grid, which changes behind it
 * as they do: a confidence slider, and the colour of the top the person in a clip wears — read from clips picked
 * here, or chosen in the colour picker. The count along the bottom says how many clips are left. "Reset" clears both;
 * "Done" closes the sheet. Half height to start and drawn up to full, as iOS's medium and large detents.
 *
 * While it is up, and only then, it reads the clips' shirt colours ([ClipListViewModel.readTorsoColors]). A reading
 * can hide a clip, so none lands once the sheet has gone: Name Clips, pushed from the grid, never has a clip vanish
 * under it. [onDismiss] removes the sheet, after it has slid away.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ClipFilterSheet(viewModel: ClipListViewModel, onDismiss: () -> Unit, modifier: Modifier = Modifier) {
    val sheetState = rememberBottomSheetState(
        initialValue = SheetValue.Hidden,
        enabledValues = setOf(SheetValue.Hidden, SheetValue.PartiallyExpanded, SheetValue.Expanded),
    )
    val scope = rememberCoroutineScope()
    var isPickingColor by remember { mutableStateOf(false) }
    fun dismiss() {
        scope.launch { sheetState.hide() }.invokeOnCompletion { onDismiss() }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        modifier = modifier,
        sheetState = sheetState,
        containerColor = TurnipTheme.colors.secondarySystemBackground,
    ) {
        LaunchedEffect(Unit) { viewModel.readTorsoColors() }
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(
                onClick = { viewModel.clearFilter() },
                enabled = viewModel.filter.isActive,
                modifier = Modifier.testTag("clip-filter-reset"),
            ) { Text("Reset", style = TurnipTheme.typography.body) }
            Text(
                "Filter Clips",
                style = TurnipTheme.typography.headline,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .weight(1f)
                    .semantics { heading() },
            )
            TextButton(onClick = ::dismiss, modifier = Modifier.testTag("clip-filter-done")) {
                Text("Done", style = TurnipTheme.typography.body.weight(FontWeight.SemiBold))
            }
        }
        LazyVerticalGrid(
            columns = GridCells.Adaptive(72.dp),
            modifier = Modifier.weight(1f, fill = false),
            contentPadding = PaddingValues(16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            fullWidth { ConfidenceSection(viewModel) }
            fullWidth { Spacer(Modifier.height(20.dp)) }
            fullWidth { ShirtColorHeader(viewModel, openPicker = { isPickingColor = true }) }
            items(viewModel.filterableClips, key = { it.id }) { item ->
                ShirtColorClipTile(
                    item = item,
                    viewModel = viewModel,
                    isShown = viewModel.clipsToName.any { it.id == item.id },
                )
            }
        }
        ShownCount(viewModel)
    }

    if (isPickingColor) {
        ShirtColorPicker(viewModel = viewModel, onDismiss = { isPickingColor = false })
    }
}

/** [ClipFilterSheet]'s statics. */
object ClipFilterSheet {
    /** What the colour picker shows before there is a shirt colour: mid-grey. */
    val unpickedColor: Color = Color(0.5f, 0.5f, 0.5f)

    /**
     * The colour picker's palette, iOS's grid: a row of greys from white to black, then twelve hues each from deep to
     * pale. Rows of twelve.
     */
    val palette: List<List<Color>> by lazy {
        val greys = (0 until 12).map { column ->
            val value = 1f - column / 11f
            Color(value, value, value)
        }
        val hues = (0 until 12).map { it * 30f }
        val shades = listOf(0.18f, 0.27f, 0.36f, 0.45f, 0.54f, 0.63f, 0.72f, 0.81f, 0.9f)
        listOf(greys) + shades.map { lightness -> hues.map { hue -> Color.hsl(hue, 1f, lightness) } }
    }
}

private fun LazyGridScope.fullWidth(content: @Composable () -> Unit) {
    item(span = { GridItemSpan(maxLineSpan) }) { content() }
}

// Confidence

@Composable
private fun ConfidenceSection(viewModel: ClipListViewModel) {
    val setting = ClipListAccessibility.minimumConfidence(viewModel.filter.minimumConfidence)
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        // The slider reads its name and setting itself.
        Row(Modifier.clearAndSetSemantics {}, verticalAlignment = Alignment.CenterVertically) {
            Text("Confidence", style = TurnipTheme.typography.headline, modifier = Modifier.weight(1f))
            Text(setting, style = TurnipTheme.typography.subheadline, color = TurnipTheme.colors.secondary)
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Any", style = TurnipTheme.typography.body, modifier = Modifier.clearAndSetSemantics {})
            Slider(
                value = viewModel.filter.minimumConfidence,
                onValueChange = { viewModel.filter = viewModel.filter.copy(minimumConfidence = it) },
                valueRange = 0f..1f,
                modifier = Modifier
                    .weight(1f)
                    .semantics {
                        contentDescription = "Confidence"
                        stateDescription = setting
                    }
                    .testTag("clip-filter-confidence"),
            )
            Text("Surest", style = TurnipTheme.typography.body, modifier = Modifier.clearAndSetSemantics {})
        }
        Text(
            "Hides the clips detection is least sure are tricks, like someone walking off.",
            style = TurnipTheme.typography.footnote,
            color = TurnipTheme.colors.secondary,
        )
    }
}

// Shirt color

@Composable
private fun ShirtColorHeader(viewModel: ClipListViewModel, openPicker: () -> Unit) {
    val total = viewModel.filterableClips.size
    val read = viewModel.readTorsoColorCount
    val shirtColor = viewModel.filter.shirtColor
    Column(
        Modifier.padding(bottom = 4.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Shirt Color", style = TurnipTheme.typography.headline, modifier = Modifier.weight(1f))
            if (shirtColor != null) {
                TextButton(
                    onClick = { viewModel.clearShirtColor() },
                    modifier = Modifier
                        .heightIn(min = 24.dp)
                        .testTag("clip-filter-any-color"),
                ) { Text("Any Color", style = TurnipTheme.typography.subheadline) }
            }
        }
        // The colour picker's row, as iOS's `ColorPicker` draws it: its label, and a swatch that opens the picker.
        val pickerLabel = if (shirtColor == null) "Choose a color" else "Color"
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 44.dp)
                .clickable(role = Role.Button, onClickLabel = pickerLabel, onClick = openPicker)
                .testTag("clip-filter-color"),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(pickerLabel, style = TurnipTheme.typography.body, modifier = Modifier.weight(1f))
            Box(
                Modifier
                    .size(28.dp)
                    .border(3.dp, TurnipTheme.colors.tertiary, CircleShape)
                    .padding(5.dp)
                    .background(shirtColor?.color?.cgColor ?: ClipFilterSheet.unpickedColor, CircleShape),
            )
        }
        Text(
            "Or tap clips of the person to keep: the color of their top is read from them.",
            style = TurnipTheme.typography.footnote,
            color = TurnipTheme.colors.secondary,
        )
        if (read < total) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    ClipListAccessibility.readingShirtColors(read, total),
                    style = TurnipTheme.typography.footnote,
                    color = TurnipTheme.colors.secondary,
                )
                LinearProgressIndicator(
                    progress = { if (total > 0) read.toFloat() / total else 0f },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

/**
 * One clip in the filter sheet's picker: its poster, with a swatch of its person's top once that has been read. A tap
 * picks it as one of the user's clips, or takes it back ([ClipListViewModel.toggleShirtColorSource]), reading it
 * first if it hasn't been. A clip the filters hide is dimmed, so one of the user's own that the colour leaves out
 * stands out to tap.
 */
@Composable
private fun ShirtColorClipTile(item: ClipListItem, viewModel: ClipListViewModel, isShown: Boolean) {
    var thumbnail by remember { mutableStateOf<Bitmap?>(null) }
    // From a tap until the pick lands. The pick runs in an effect, so the sheet going away cancels it and no reading
    // lands after it.
    var isToggling by remember { mutableStateOf(false) }
    val reading = viewModel.torsoColors[item.id]
    val isPicked = viewModel.isShirtColorSource(item.id)
    val isUnreadable = reading != null && reading.color == null
    val isEnabled = !isToggling && !isUnreadable
    val shape = RoundedCornerShape(ShirtColorClipTileMetrics.cornerRadius)

    LaunchedEffect(item.id) {
        thumbnail = viewModel.cachedThumbnail(item)
        if (thumbnail == null) thumbnail = viewModel.thumbnail(item)
    }
    LaunchedEffect(isToggling) {
        if (!isToggling) return@LaunchedEffect
        viewModel.toggleShirtColorSource(item)
        isToggling = false
    }

    val label = ClipListAccessibility.shirtColorClipLabel(
        spokenDuration = ClipDurationFormatter.accessibilityString(item.window.endTime - item.window.startTime),
        isUnreadable = isUnreadable,
    )
    Box(
        Modifier
            .aspectRatio(1f)
            .alpha(if (isShown) 1f else 0.45f)
            .clip(shape)
            .clickable(enabled = isEnabled) { isToggling = true }
            .background(TurnipTheme.colors.secondary.copy(alpha = 0.2f))
            .clearAndSetSemantics {
                contentDescription = label
                role = Role.Button
                if (isPicked) selected = true
                if (!isEnabled) disabled()
                onClick(label = "Keeps the clips of whoever wears this clip's top") {
                    if (isEnabled) isToggling = true
                    true
                }
            },
    ) {
        thumbnail?.let { image ->
            Image(
                bitmap = image.asImageBitmap(),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        }
        if (isPicked) {
            Box(
                Modifier
                    .fillMaxSize()
                    .border(3.dp, TurnipTheme.colors.accent, shape),
            )
        }
        Swatch(reading, Modifier.align(Alignment.BottomStart).padding(5.dp))
        if (isPicked) {
            Box(
                Modifier
                    .align(Alignment.TopEnd)
                    .padding(5.dp)
                    .size(20.dp)
                    .background(Color.White, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.Filled.CheckCircle,
                    contentDescription = null,
                    tint = TurnipTheme.colors.accent,
                    modifier = Modifier.size(22.dp),
                )
            }
        }
        if (isToggling && reading == null) {
            CircularProgressIndicator(
                modifier = Modifier
                    .align(Alignment.Center)
                    .size(24.dp),
                color = Color.White,
                strokeWidth = 2.dp,
            )
        }
    }
}

private object ShirtColorClipTileMetrics {
    val cornerRadius = 8.dp
}

@Composable
private fun Swatch(reading: TorsoColorReading?, modifier: Modifier = Modifier) {
    val color = reading?.color
    if (color != null) {
        Box(
            modifier
                .size(18.dp)
                .background(color.cgColor, CircleShape)
                .border(2.dp, Color.White, CircleShape),
        )
    } else if (reading != null) {
        Box(
            modifier
                .size(20.dp)
                .background(Color.Black.copy(alpha = 0.5f), CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                Icons.AutoMirrored.Filled.Help,
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

/**
 * The colour picker iOS's `ColorPicker` opens, as a dialog: Android has no system one. It shows the shirt colour, or
 * mid-grey before there is one; what it hands back is picked by hand ([ClipListViewModel.pickShirtColor]), and stays
 * up for another pick until "Done", as iOS's panel does.
 */
@Composable
private fun ShirtColorPicker(viewModel: ClipListViewModel, onDismiss: () -> Unit) {
    val shown = viewModel.filter.shirtColor?.color?.cgColor ?: ClipFilterSheet.unpickedColor
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = onDismiss) { Text("Done") } },
        title = { Text("Colors") },
        containerColor = TurnipTheme.colors.secondarySystemBackground,
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                for (row in ClipFilterSheet.palette) {
                    Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                        for (color in row) {
                            val isCurrent = isSameColor(color, shown)
                            Box(
                                Modifier
                                    .weight(1f)
                                    .aspectRatio(1f)
                                    .background(color)
                                    .border(if (isCurrent) 2.dp else 0.dp, Color.White)
                                    .clickable { viewModel.pickShirtColor(color, shown) }
                                    .semantics { if (isCurrent) selected = true },
                            )
                        }
                    }
                }
                HorizontalDivider(Modifier.padding(top = 10.dp), color = Color.Transparent)
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(36.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(shown)
                        .clearAndSetSemantics {},
                )
            }
        },
    )
}

/** Whether two colours are the same 8-bit colour: the picker's palette and the shirt colour round-tripped. */
private fun isSameColor(a: Color, b: Color): Boolean {
    fun channel(value: Float) = (value * 255).toInt()
    return channel(a.red) == channel(b.red) && channel(a.green) == channel(b.green) &&
        channel(a.blue) == channel(b.blue)
}

@Composable
private fun ShownCount(viewModel: ClipListViewModel) {
    Text(
        ClipListAccessibility.shownClips(shown = viewModel.clipsToName.size, total = viewModel.allClips.size),
        style = TurnipTheme.typography.subheadline.weight(FontWeight.SemiBold),
        textAlign = TextAlign.Center,
        modifier = Modifier
            .fillMaxWidth()
            .background(TurnipTheme.colors.tertiarySystemBackground)
            .navigationBarsPadding()
            .padding(vertical = 12.dp)
            .testTag("clip-filter-shown-count"),
    )
}
