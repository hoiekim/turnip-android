package com.hoiekim.turnip.nameclips

import android.graphics.Bitmap
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import com.hoiekim.turnip.cliplist.ClipCard
import com.hoiekim.turnip.cliplist.ClipListItem
import com.hoiekim.turnip.cliplist.ClipListViewModel
import com.hoiekim.turnip.cliplist.OnValueChange
import com.hoiekim.turnip.contribution.TrickVocabulary
import com.hoiekim.turnip.foundation.CGFloat
import com.hoiekim.turnip.foundation.CGRect
import com.hoiekim.turnip.foundation.TimeInterval
import kotlinx.coroutines.delay

/** `NamingFieldsAboveKeyboard`'s statics. */
object NamingFieldsAboveKeyboard {
    const val targetID: String = "naming-fields"

    /**
     * How long after the field takes focus the fields scroll up: once the keyboard's own animation has moved the page.
     */
    const val keyboardDelayMillis: Long = 350

    /**
     * How long the keyboard's height has to hold still before the fields scroll up again: Android's keyboard can still
     * be growing when [keyboardDelayMillis] has passed, and the page's bottom edge with it.
     */
    const val keyboardSettleMillis: Long = 100
}

/**
 * Keeps a naming page's controls above the keyboard while its name field has focus (iOS's `NamingFieldsAboveKeyboard`
 * modifier together with `namingFieldsScrollTarget()`): applied to the naming controls, from the names given down to
 * who's in it, it scrolls them up in their scrolling page once the keyboard has moved the page's bottom edge, and
 * again as a name added while typing grows the chips above the field. Name Clips and "Needs a name" share it, so the
 * card scrolls up with the page rather than shrinking on either.
 *
 * It marks the controls as the scroll target with a little room between who's in it and the keyboard (an 8 dp bottom
 * padding, `namingFieldsScrollTarget()`'s), so apply it in that modifier's place. [isCurrent] is false for a page
 * beside the current one, which never scrolls. No scroll proxy is needed: the element brings itself into view in its
 * scrolling parent.
 */
@Composable
fun Modifier.namingFieldsAboveKeyboard(isFieldFocused: Boolean, isCurrent: Boolean, namesCount: Int): Modifier {
    val requester = remember { BringIntoViewRequester() }
    val focused by rememberUpdatedState(isFieldFocused)
    val current by rememberUpdatedState(isCurrent)
    OnValueChange(isFieldFocused) { isFocused ->
        if (!isFocused || !current) return@OnValueChange
        // After the keyboard's own animation has moved the page's bottom edge up.
        delay(NamingFieldsAboveKeyboard.keyboardDelayMillis)
        requester.bringIntoView()
    }
    OnValueChange(namesCount) {
        if (!focused || !current) return@OnValueChange
        requester.bringIntoView()
    }
    val keyboardHeight = WindowInsets.ime.getBottom(LocalDensity.current)
    LaunchedEffect(keyboardHeight) {
        if (keyboardHeight == 0 || !focused || !current) return@LaunchedEffect
        delay(NamingFieldsAboveKeyboard.keyboardSettleMillis)
        requester.bringIntoView()
    }
    return this
        .bringIntoViewRequester(requester)
        .padding(bottom = 8.dp)
}

/**
 * One clip's page on Name Clips: its card on top at the screen's fixed size, and under it the trick-name field, the
 * names given as removable chips, suggestions, and who is in the clip. The page scrolls, so the keyboard moves the
 * controls into view instead of squeezing the card — but not while a swipe is paging ([isPaging]), which holds it
 * still. A drag down the page puts the keyboard away (iOS's `.scrollDismissesKeyboard(.interactively)`).
 *
 * [isCardTapEnabled] is asked on the card's tap: false while the touch is one the pager has read as a drag
 * ([ClipCard]'s `isTapEnabled`). [goToPrevious] and [goToNext] are the card's TalkBack actions for the swipe.
 */
@Composable
fun NameClipPage(
    item: ClipListItem,
    cardSide: CGFloat,
    viewModel: ClipListViewModel,
    vocabulary: TrickVocabulary,
    draft: String,
    onDraftChange: (String) -> Unit,
    isFieldFocused: Boolean,
    onIsFieldFocusedChange: (Boolean) -> Unit,
    isCurrent: Boolean,
    isCardPlaying: Boolean,
    isCardHidden: Boolean,
    isPaging: Boolean,
    isCardTapEnabled: () -> Boolean,
    commitDraft: () -> Unit,
    openEditor: (CGRect, Bitmap?, TimeInterval?) -> Unit,
    goToPrevious: (() -> Unit)?,
    goToNext: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val scroll = rememberScrollState()
    val latestFocused by rememberUpdatedState(isFieldFocused)
    val latestOnFocusChange by rememberUpdatedState(onIsFieldFocusedChange)
    val dismissesKeyboard = remember {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                // A finger dragging the page down, toward the keyboard.
                if (source == NestedScrollSource.UserInput && available.y > 0 && latestFocused) {
                    latestOnFocusChange(false)
                }
                return Offset.Zero
            }
        }
    }
    Column(
        modifier
            .fillMaxSize()
            .nestedScroll(dismissesKeyboard)
            .verticalScroll(scroll, enabled = !isPaging)
            .padding(horizontal = NameClipsLayout.horizontalInset.dp)
            .padding(top = 8.dp, bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        ClipCard(
            item = item,
            side = cardSide,
            placement = ClipCard.Placement.page,
            viewModel = viewModel,
            isPlaying = isCardPlaying,
            isHidden = isCardHidden,
            onOpen = openEditor,
            onPrevious = goToPrevious,
            onNext = goToNext,
            isTapEnabled = isCardTapEnabled,
        )
        ClipNamingFields(
            names = item.names,
            isMe = item.isMe,
            suggested = viewModel.suggestions(item),
            vocabulary = vocabulary,
            draft = draft,
            onDraftChange = onDraftChange,
            isFieldFocused = isFieldFocused,
            onIsFieldFocusedChange = onIsFieldFocusedChange,
            isEnabled = isCurrent,
            commitDraft = commitDraft,
            actions = namingActions(viewModel, item),
            modifier = Modifier
                .fillMaxWidth()
                .namingFieldsAboveKeyboard(isFieldFocused, isCurrent, item.names.size),
        )
    }
}

/** What the page's naming controls do: the list's view model, on this page's clip. */
private fun namingActions(viewModel: ClipListViewModel, item: ClipListItem): ClipNamingActions = ClipNamingActions(
    add = { name, origin -> viewModel.addName(name, origin, item.id) },
    remove = { name -> viewModel.removeName(name, item.id) },
    replace = { name, canonical -> viewModel.replaceName(name, canonical, item.id) },
    setIsMe = { isMe -> viewModel.setIsMe(isMe, item.id) },
)
