package com.hoiekim.turnip.nameclips

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import com.hoiekim.turnip.contribution.ClipName
import com.hoiekim.turnip.contribution.LabelOrigin
import com.hoiekim.turnip.contribution.TrickVocabulary
import com.hoiekim.turnip.designsystem.ChipButton
import com.hoiekim.turnip.designsystem.ChipFlow
import com.hoiekim.turnip.designsystem.TrailingIconLabel
import com.hoiekim.turnip.designsystem.TurnipTheme
import com.hoiekim.turnip.designsystem.weight
import com.hoiekim.turnip.personalization.PersonalSuggestions

/**
 * Naming one clip (`docs/PROFILE_DESIGN.md` §4): the names given as removable chips, "Did you mean", the trick-name
 * field, suggestions, and who is in the clip. The same controls on Name Clips, on the Profile's "Needs a name" and on
 * its Clip view.
 *
 * [suggested] is what the suggestions lead with: the names already given on this clip's video, the user's own names
 * closest to it, the model's below-bar names for it, and the user's recent names ([NamingSuggestions.ordered]).
 * `@Binding var draft` → [draft] + [onDraftChange]; the `FocusState<Bool>.Binding` → [isFieldFocused] +
 * [onIsFieldFocusedChange]: the field requests focus when it turns true and clears it when false, and reports its own
 * focus changes. [isEnabled] is false on a page beside the current one, whose field mustn't take focus.
 */
@Composable
fun ClipNamingFields(
    names: List<ClipName>,
    isMe: Boolean,
    suggested: PersonalSuggestions,
    vocabulary: TrickVocabulary,
    draft: String,
    onDraftChange: (String) -> Unit,
    isFieldFocused: Boolean,
    onIsFieldFocusedChange: (Boolean) -> Unit,
    isEnabled: Boolean,
    commitDraft: () -> Unit,
    actions: ClipNamingActions,
    modifier: Modifier = Modifier,
) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        NameChips(names, actions)
        Correction(names, vocabulary, actions)
        NameField(draft, onDraftChange, isFieldFocused, onIsFieldFocusedChange, isEnabled, commitDraft)
        SuggestionChips(
            suggestions = NamingSuggestions.ordered(draft, names, suggested, vocabulary),
            vocabulary = vocabulary,
            actions = actions,
            onDraftChange = onDraftChange,
        )
        WhoIsIn(isMe, actions)
    }
}

@Composable
private fun NameChips(names: List<ClipName>, actions: ClipNamingActions) {
    if (names.isEmpty()) return
    ChipFlow(Modifier.testTag("name-clips-names")) {
        for (name in names) {
            Box(
                // The chip reads as its name, with what a tap does after it.
                Modifier.clearAndSetSemantics {
                    contentDescription = name.name
                    role = Role.Button
                    onClick(label = "Removes this name") {
                        actions.remove(name)
                        true
                    }
                },
            ) {
                ChipButton(isProminent = true, onClick = { actions.remove(name) }) {
                    TrailingIconLabel(title = name.name, systemImage = Icons.Filled.Close)
                }
            }
        }
    }
}

/** "Did you mean": for the newest typed name that is a near miss of a vocabulary name. */
@Composable
private fun Correction(names: List<ClipName>, vocabulary: TrickVocabulary, actions: ClipNamingActions) {
    val typed = names.lastOrNull { it.origin == LabelOrigin.typed } ?: return
    val canonical = vocabulary.suggestedCorrection(typed.name) ?: return
    if (TrickVocabulary.normalized(canonical) == TrickVocabulary.normalized(typed.name)) return
    TextButton(
        onClick = { actions.replace(typed, canonical) },
        modifier = Modifier
            .heightIn(min = 32.dp)
            .testTag("name-clips-did-you-mean"),
    ) {
        Text(
            buildAnnotatedString {
                append("Did you mean ")
                withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(canonical) }
                append("?")
            },
            style = TurnipTheme.typography.subheadline,
            color = TurnipTheme.colors.accent,
        )
    }
}

@Composable
private fun NameField(
    draft: String,
    onDraftChange: (String) -> Unit,
    isFieldFocused: Boolean,
    onIsFieldFocusedChange: (Boolean) -> Unit,
    isEnabled: Boolean,
    commitDraft: () -> Unit,
) {
    val focusRequester = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    val focus = remember { FieldFocus() }
    val currentDraft = rememberUpdatedState(draft)
    LaunchedEffect(isFieldFocused, isEnabled) {
        if (isFieldFocused && isEnabled && !focus.isFocused) {
            focusRequester.requestFocus()
        } else if (!isFieldFocused && focus.isFocused) {
            focusManager.clearFocus()
        }
    }
    val placeholder = "What trick is this? e.g. cork"
    BasicTextField(
        value = draft,
        onValueChange = onDraftChange,
        enabled = isEnabled,
        singleLine = true,
        textStyle = TurnipTheme.typography.body.copy(color = TurnipTheme.colors.primary),
        cursorBrush = SolidColor(TurnipTheme.colors.accent),
        keyboardOptions = KeyboardOptions(
            capitalization = KeyboardCapitalization.None,
            autoCorrectEnabled = false,
            imeAction = ImeAction.Done,
        ),
        keyboardActions = KeyboardActions(
            onDone = {
                // Return adds the name and keeps the keyboard up for the next one in a combo; on an empty field it
                // puts the keyboard away.
                val addsName = currentDraft.value.isNotBlank()
                commitDraft()
                if (!(isEnabled && addsName)) {
                    focusManager.clearFocus()
                    onIsFieldFocusedChange(false)
                }
            },
        ),
        modifier = Modifier
            .fillMaxWidth()
            .focusRequester(focusRequester)
            .onFocusChanged { state ->
                if (state.isFocused == focus.isFocused) return@onFocusChanged
                focus.isFocused = state.isFocused
                onIsFieldFocusedChange(state.isFocused)
            }
            .semantics { contentDescription = placeholder }
            .testTag("name-clips-field"),
        decorationBox = { innerTextField ->
            Box(
                Modifier
                    .fillMaxWidth()
                    .background(TurnipTheme.colors.secondarySystemBackground, RoundedCornerShape(10.dp))
                    .padding(12.dp),
            ) {
                if (draft.isEmpty()) {
                    Text(
                        placeholder,
                        style = TurnipTheme.typography.body,
                        color = TurnipTheme.colors.tertiary,
                        maxLines = 1,
                    )
                }
                innerTextField()
            }
        },
    )
}

/** Whether the field holds focus, as it last reported: the focus changes the field reports, not the requests. */
private class FieldFocus {
    var isFocused = false
}

@Composable
private fun SuggestionChips(
    suggestions: List<String>,
    vocabulary: TrickVocabulary,
    actions: ClipNamingActions,
    onDraftChange: (String) -> Unit,
) {
    ChipFlow(Modifier.testTag("name-clips-suggestions")) {
        for (name in suggestions) {
            ChipButton(
                isProminent = false,
                onClick = {
                    actions.add(name, NamingSuggestions.origin(name, vocabulary))
                    onDraftChange("")
                },
            ) {
                Text(name)
            }
        }
    }
}

/**
 * Who's in it: iOS's segmented picker, which Material has no exact counterpart of, drawn as one — a track with the
 * chosen segment raised in it — and read by TalkBack as a group of two choices.
 */
@Composable
private fun WhoIsIn(isMe: Boolean, actions: ClipNamingActions) {
    val shape = RoundedCornerShape(9.dp)
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 36.dp)
            .background(TurnipTheme.colors.tertiarySystemFill, shape)
            .padding(2.dp)
            .selectableGroup()
            .semantics { contentDescription = "Who's in it" }
            .testTag("name-clips-who"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Segment("Me", isSelected = isMe) { actions.setIsMe(true) }
        Segment("Someone else", isSelected = !isMe) { actions.setIsMe(false) }
    }
}

@Composable
private fun RowScope.Segment(
    title: String,
    isSelected: Boolean,
    onSelect: () -> Unit,
) {
    val shape = RoundedCornerShape(7.dp)
    Box(
        Modifier
            .weight(1f)
            .heightIn(min = 32.dp)
            .background(if (isSelected) WhoIsInColors.selected else Color.Transparent, shape)
            .selectable(selected = isSelected, role = Role.RadioButton, onClick = onSelect),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            title,
            style = TurnipTheme.typography.footnote.weight(if (isSelected) FontWeight.SemiBold else FontWeight.Medium),
            color = TurnipTheme.colors.primary,
            textAlign = TextAlign.Center,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 8.dp),
        )
    }
}

private object WhoIsInColors {
    /** The raised segment of a dark segmented control. */
    val selected = Color(0xFF636366)
}
