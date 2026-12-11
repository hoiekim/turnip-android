package com.hoiekim.turnip.nameclips

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.hoiekim.turnip.contribution.ClipName
import com.hoiekim.turnip.contribution.TrickVocabulary
import com.hoiekim.turnip.personalization.PersonalSuggestions

// UI contract (wave 2): the cliplist-ui part replaces these with the real declarations, same signatures.

/**
 * Naming one clip. `@Binding var draft` → [draft] + [onDraftChange]; the `FocusState<Bool>.Binding` →
 * [isFieldFocused] + [onIsFieldFocusedChange] (the field requests focus when it turns true and clears it when false).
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
): Unit = TODO("stub")

object NamingFieldsAboveKeyboard {
    const val targetID: String = "naming-fields"
}

/**
 * The `NamingFieldsAboveKeyboard` view modifier: keeps the naming fields above the keyboard while the field is focused
 * on the current page. The `ScrollViewProxy` isn't needed: the element brings itself into view in its scrolling parent.
 */
@Composable
fun Modifier.namingFieldsAboveKeyboard(isFieldFocused: Boolean, isCurrent: Boolean, namesCount: Int): Modifier =
    TODO("stub")
