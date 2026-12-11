package com.hoiekim.turnip.profile

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.hoiekim.turnip.contribution.FarmAccount
import com.hoiekim.turnip.contribution.TrickSynonym
import com.hoiekim.turnip.contribution.TrickVocabulary
import com.hoiekim.turnip.contribution.VocabularyStore
import com.hoiekim.turnip.designsystem.TurnipTheme
import com.hoiekim.turnip.designsystem.weight
import com.hoiekim.turnip.foundation.AppEnvironment
import com.hoiekim.turnip.settings.TurnipSettingsStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * "Same Trick As…" (`docs/PROFILE_DESIGN.md` §4.5): marks the trick on screen as one with another the user picks,
 * from their own tricks or the whole vocabulary, and lists the names already grouped under it, each of which can be
 * separated again. The two tricks' clips, reps and levels count together on this phone at once; while the user
 * contributes, the pair also goes to the farm as a suggestion for everyone's vocabulary.
 *
 * The sheet's content: its presenter puts it in a full-height `ModalBottomSheet` and [onDismiss] takes it down.
 * [ownTricks] are the tricks the user's clips resolve to, the gallery's order. [merged] is called with the trick the
 * screen shows once two are one; [separated] once a synonym grouped under the trick is separated.
 */
@Composable
fun TrickSynonymSheet(
    trick: Trick,
    ownTricks: List<Trick>,
    vocabulary: VocabularyStore,
    merged: (Trick) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    separated: () -> Unit = {},
    account: FarmAccount = FarmAccount.shared,
    contributes: () -> Boolean = { TurnipSettingsStore.shared.contributesClips },
) {
    var query by rememberSaveable { mutableStateOf("") }
    var picked by remember { mutableStateOf<Trick?>(null) }
    val current = vocabulary.current
    val groupedSynonyms = vocabulary.synonyms(trick)
    val matchingOwn = TrickSynonymSheet.matchingOwn(trick, ownTricks, query, current)
    val matchingVocabulary = TrickSynonymSheet.matchingVocabulary(trick, ownTricks, query, current)

    /** [name]'s trick goes under [kept]'s, which keeps its name, and the screen follows to it. */
    fun merge(name: Trick, kept: Trick) {
        val suggests = contributes()
        vocabulary.addSynonym(TrickSynonym(name = name.name, sameAs = kept.name), suggest = suggests)
        merged(TrickSynonymSheet.keptTrick(kept, vocabulary.current))
        if (suggests) {
            AppEnvironment.appScope.launch(Dispatchers.Main) {
                vocabulary.sendSynonyms(account = account, contributes = true)
            }
        }
        onDismiss()
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .imePadding()
            .testTag("trick-synonyms"),
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .padding(horizontal = 8.dp),
        ) {
            TextButton(onClick = onDismiss, modifier = Modifier.align(Alignment.CenterStart)) { Text("Cancel") }
            Text(
                "Same Trick As…",
                style = TurnipTheme.typography.headline,
                modifier = Modifier
                    .align(Alignment.Center)
                    .semantics { heading() },
            )
        }
        TextField(
            value = query,
            onValueChange = { query = it },
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp),
            placeholder = { Text("Search tricks") },
            leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
            singleLine = true,
            shape = RoundedCornerShape(10.dp),
            colors = TextFieldDefaults.colors(
                focusedContainerColor = TurnipTheme.colors.systemFill,
                unfocusedContainerColor = TurnipTheme.colors.systemFill,
                focusedIndicatorColor = Color.Transparent,
                unfocusedIndicatorColor = Color.Transparent,
            ),
        )
        Box(
            Modifier
                .weight(1f)
                .fillMaxWidth(),
        ) {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp),
            ) {
                if (groupedSynonyms.isNotEmpty()) {
                    listSection(
                        title = "Grouped Under ${trick.title}",
                        items = groupedSynonyms,
                        key = { "grouped-${it.name}-${it.sameAs}" },
                        testTag = "trick-synonyms-grouped",
                        footer = "Names you marked as this trick. Separating one counts it as its own trick again.",
                    ) { synonym ->
                        GroupedRow(synonym) {
                            vocabulary.removeSynonym(synonym)
                            separated()
                        }
                    }
                }
                if (matchingOwn.isNotEmpty()) {
                    listSection(
                        title = "Your Tricks",
                        items = matchingOwn,
                        key = { "own-${it.key}" },
                        testTag = "trick-synonyms-own",
                    ) { other -> TrickRow(other, current) { picked = other } }
                }
                if (matchingVocabulary.isNotEmpty()) {
                    listSection(
                        title = "All Tricks",
                        items = matchingVocabulary,
                        key = { "vocabulary-${it.key}" },
                        testTag = "trick-synonyms-vocabulary",
                    ) { other -> TrickRow(other, current) { picked = other } }
                }
            }
            if (matchingOwn.isEmpty() && matchingVocabulary.isEmpty() && groupedSynonyms.isEmpty()) {
                Text(
                    "No other tricks.",
                    style = TurnipTheme.typography.subheadline,
                    color = TurnipTheme.colors.secondary,
                    modifier = Modifier.align(Alignment.Center),
                )
            }
        }
    }

    picked?.let { other ->
        ConfirmationDialog(
            title = TrickSynonymSheet.pickedTitle(trick, other),
            message = TrickSynonymSheet.pickedMessage(contributes()),
            actions = listOf(
                ConfirmationAction("Keep “${other.title}”") { merge(trick, other) },
                ConfirmationAction("Keep “${trick.title}”") { merge(other, trick) },
            ),
            onDismiss = { picked = null },
        )
    }
}

/** [TrickSynonymSheet]'s lists and words. */
object TrickSynonymSheet {
    /** The user's own tricks but this one, that match [query]. */
    fun matchingOwn(trick: Trick, ownTricks: List<Trick>, query: String, vocabulary: TrickVocabulary): List<Trick> =
        ownTricks.filter { it.key != trick.key && matches(it, query, vocabulary) }

    /**
     * Every canonical name the vocabulary has, the farm's and the user's own, without this trick or the user's tricks
     * listed above, that matches [query].
     */
    fun matchingVocabulary(
        trick: Trick,
        ownTricks: List<Trick>,
        query: String,
        vocabulary: TrickVocabulary,
    ): List<Trick> {
        val own = ownTricks.map { it.key }.toSet()
        return vocabulary.entries
            .map { Trick(key = TrickVocabulary.normalized(it.canonical), name = it.canonical) }
            .filter { it.key != trick.key && it.key !in own && matches(it, query, vocabulary) }
    }

    /** Whether [other]'s name, or another of its spellings, contains [query], both normalized; any trick for none. */
    fun matches(other: Trick, query: String, vocabulary: TrickVocabulary): Boolean {
        val key = TrickVocabulary.normalized(query)
        if (key.isEmpty()) return true
        return (listOf(other.name) + otherSpellings(other, vocabulary)).any {
            TrickVocabulary.normalized(it).contains(key)
        }
    }

    /** The other spellings the vocabulary has for [other], each once, without its own. */
    fun otherSpellings(other: Trick, vocabulary: TrickVocabulary): List<String> {
        val entry = vocabulary.entries.firstOrNull { TrickVocabulary.normalized(it.canonical) == other.key }
            ?: return emptyList()
        val seen = mutableSetOf(other.key)
        return entry.aliases.filter { seen.add(TrickVocabulary.normalized(it)) }
    }

    fun pickedTitle(trick: Trick, picked: Trick): String =
        "Are “${trick.title}” and “${picked.title}” the same trick?"

    fun pickedMessage(contributes: Boolean): String = if (contributes) {
        "Their clips, reps and levels count together on this phone. The two names also go to the farm as a " +
            "suggestion for everyone's trick names."
    } else {
        "Their clips, reps and levels count together on this phone."
    }

    /** The trick a merge into [kept] leaves on screen: [kept] as the vocabulary now spells it. */
    fun keptTrick(kept: Trick, vocabulary: TrickVocabulary): Trick {
        val canonical = vocabulary.canonicalName(kept.name) ?: kept.name
        return Trick(key = TrickVocabulary.normalized(canonical), name = canonical)
    }
}

/**
 * An inset grouped list's section: its header, its rows on one rounded card with a separator between each, and an
 * optional footer.
 */
private fun <T> LazyListScope.listSection(
    title: String,
    items: List<T>,
    key: (T) -> Any,
    testTag: String,
    footer: String? = null,
    row: @Composable (T) -> Unit,
) {
    item(key = "$testTag-header") {
        Text(
            title,
            style = TurnipTheme.typography.footnote.weight(FontWeight.SemiBold),
            color = TurnipTheme.colors.secondary,
            modifier = Modifier
                .padding(start = 16.dp, top = 16.dp, bottom = 6.dp)
                .semantics { heading() }
                .testTag(testTag),
        )
    }
    items.forEachIndexed { index, item ->
        item(key = key(item)) {
            val shape = RoundedCornerShape(
                topStart = if (index == 0) 12.dp else 0.dp,
                topEnd = if (index == 0) 12.dp else 0.dp,
                bottomStart = if (index == items.size - 1) 12.dp else 0.dp,
                bottomEnd = if (index == items.size - 1) 12.dp else 0.dp,
            )
            Column(
                Modifier
                    .fillMaxWidth()
                    .clip(shape)
                    .background(TurnipTheme.colors.secondarySystemBackground),
            ) {
                row(item)
                if (index < items.size - 1) {
                    HorizontalDivider(Modifier.padding(start = 16.dp), color = TurnipTheme.colors.separator)
                }
            }
        }
    }
    if (footer != null) {
        item(key = "$testTag-footer") {
            Text(
                footer,
                style = TurnipTheme.typography.footnote,
                color = TurnipTheme.colors.secondary,
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 6.dp),
            )
        }
    }
}

/** A name grouped under the trick, with the button that separates it again. */
@Composable
private fun GroupedRow(synonym: TrickSynonym, separate: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .padding(start = 16.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(synonym.name, style = TurnipTheme.typography.body, modifier = Modifier.weight(1f))
        TextButton(
            onClick = separate,
            modifier = Modifier.semantics { contentDescription = "Separate ${synonym.name}" },
        ) {
            Text("Separate", modifier = Modifier.clearAndSetSemantics {})
        }
    }
}

/** A trick to pick: its name, and under it the other spellings the vocabulary has for it. */
@Composable
private fun TrickRow(other: Trick, vocabulary: TrickVocabulary, pick: () -> Unit) {
    val spellings = TrickSynonymSheet.otherSpellings(other, vocabulary)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClick = pick)
            .heightIn(min = 48.dp)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterVertically),
    ) {
        Text(other.title, style = TurnipTheme.typography.body)
        if (spellings.isNotEmpty()) {
            Text(
                spellings.joinToString(" · "),
                style = TurnipTheme.typography.caption,
                color = TurnipTheme.colors.secondary,
            )
        }
    }
}
