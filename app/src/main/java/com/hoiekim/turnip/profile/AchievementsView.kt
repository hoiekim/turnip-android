package com.hoiekim.turnip.profile

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsBottomHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.LocalFireDepartment
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.CalendarToday
import androidx.compose.material.icons.outlined.SportsGymnastics
import androidx.compose.material.icons.outlined.VideoLibrary
import androidx.compose.material.icons.outlined.WorkspacePremium
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.hoiekim.turnip.app.ProfileScreenShape
import com.hoiekim.turnip.app.VerticalBarSlotControls
import com.hoiekim.turnip.contribution.TrickVocabulary
import com.hoiekim.turnip.contribution.VocabularyStore
import com.hoiekim.turnip.designsystem.TurnipTheme
import com.hoiekim.turnip.designsystem.weight
import java.text.NumberFormat
import java.time.ZoneId

/**
 * Every achievement the Profile counts, as tiles (`docs/PROFILE_DESIGN.md` §6.7): what the Profile's achievements
 * carousel opens with "Show More". The user's totals lead; then a tile per trick, its level and reps each toward its
 * next step and the days it was first and last practiced, which opens that trick's clips; then what was earned most
 * recently, and how each ladder climbs.
 *
 * [shape] is the phone's shape ([ProfileScreenShape]): the top controls go down the vertical bar instead. [push] is
 * iOS's `NavigationLink(value:)`: it pushes a tile's trick's clips onto the Profile's stack.
 */
@Composable
fun AchievementsView(
    library: ClipLibrary,
    vocabulary: VocabularyStore,
    close: () -> Unit,
    shape: ProfileScreenShape,
    push: (ProfileRoute) -> Unit,
    modifier: Modifier = Modifier,
) {
    val verticalBar = shape.verticalBar
    val clips = library.clips
    val earned = library.earned
    val current = vocabulary.current
    val progress = remember(clips, earned, current) {
        val counts = Achievements.counts(clips, current, ZoneId.systemDefault())
        Achievements.progress(counts = counts, earned = earned, vocabulary = current)
    }
    val backButton: @Composable () -> Unit = {
        ProfileBackButton(accessibilityLabel = "Back to Profile", testTag = "achievements-back", action = close)
    }
    BackHandler(onBack = close)
    VerticalBarSlotControls(slot = shape.controls) { backButton() }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(Color.Black)
            .testTag("achievements-screen"),
    ) {
        ProfileScreenBar(
            title = "Achievements",
            navigationIcon = { if (verticalBar == null) backButton() },
        )
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(28.dp),
        ) {
            if (progress.isEmpty()) {
                Text(
                    "Name a clip of yourself to start that trick's levels.",
                    style = TurnipTheme.typography.subheadline,
                    color = TurnipTheme.colors.secondary,
                )
            } else {
                Totals(clips = clips, progress = progress, vocabulary = current)
                Tricks(progress = progress, push = push)
                RecentlyEarned(earned = earned, vocabulary = current)
            }
            Ladders()
            Spacer(Modifier.windowInsetsBottomHeight(WindowInsets.navigationBars))
        }
    }
}

/** [AchievementsView]'s statics. */
object AchievementsView {
    /** How many achievements "Recently earned" lists. */
    const val recentLimit: Int = 5

    /** An earned record's trick as it now reads: through the vocabulary, else its key as stored. */
    fun earnedTrickTitle(record: EarnedAchievement, vocabulary: TrickVocabulary): String =
        TrickNaming.tricks(record.trick, vocabulary).firstOrNull()?.title
            ?: Trick(key = record.trick, name = record.trick).title
}

// Totals

@Composable
private fun Totals(clips: List<LibraryClip>, progress: List<TrickProgress>, vocabulary: TrickVocabulary) {
    val summary = remember(clips, progress, vocabulary) {
        Achievements.summary(clips, progress, vocabulary, ZoneId.systemDefault())
    }
    TwoColumns(
        items = listOf(
            Triple(summary.achievements, "Achievements", Icons.Outlined.WorkspacePremium),
            Triple(summary.tricks, "Tricks", Icons.Outlined.SportsGymnastics),
            Triple(summary.sessions, "Days practiced", Icons.Outlined.CalendarToday),
            Triple(summary.clips, "Clips of you", Icons.Outlined.VideoLibrary),
        ),
        modifier = Modifier.testTag("achievements-totals"),
    ) { (value, label, image) ->
        AchievementStat(value = value, label = label, systemImage = image)
    }
}

// Tricks

@Composable
private fun Tricks(progress: List<TrickProgress>, push: (ProfileRoute) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SectionHeader("By trick")
        TwoColumns(items = progress) { trick ->
            if (trick.reps > 0) {
                val scope = TrickGallery.Scope(
                    filter = TrickGallery.Filter.mine,
                    day = null,
                    trickKey = trick.trick.key,
                )
                AchievementTile(
                    progress = trick,
                    modifier = Modifier
                        .clip(RoundedCornerShape(12.dp))
                        .clickable(role = Role.Button, onClickLabel = "Opens the trick's clips") {
                            push(ProfileRoute.Gallery(scope))
                        },
                )
            } else {
                // Earned, but no clip of it is left to open.
                AchievementTile(progress = trick)
            }
        }
    }
}

// Recently earned

@Composable
private fun RecentlyEarned(earned: List<EarnedAchievement>, vocabulary: TrickVocabulary) {
    val records = remember(earned) { Achievements.recentlyEarned(earned, limit = AchievementsView.recentLimit) }
    if (records.isEmpty()) return
    Column(
        modifier = Modifier.testTag("achievements-recent"),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        SectionHeader("Recently earned")
        Column(
            Modifier
                .fillMaxWidth()
                .background(TurnipTheme.colors.secondarySystemBackground, RoundedCornerShape(12.dp)),
        ) {
            records.forEachIndexed { offset, record ->
                EarnedRow(record = record, vocabulary = vocabulary)
                if (offset < records.size - 1) {
                    HorizontalDivider(
                        modifier = Modifier.padding(start = 52.dp),
                        color = TurnipTheme.colors.separator,
                    )
                }
            }
        }
    }
}

@Composable
private fun EarnedRow(record: EarnedAchievement, vocabulary: TrickVocabulary) {
    val title = AchievementsView.earnedTrickTitle(record, vocabulary)
    val isLevel = record.kind == AchievementKind.level
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) {}
            .padding(horizontal = 12.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(28.dp), contentAlignment = Alignment.Center) {
            Icon(
                if (isLevel) Icons.Filled.Star else Icons.Filled.LocalFireDepartment,
                contentDescription = null,
                tint = if (isLevel) TurnipTheme.colors.accent else TurnipTheme.colors.orange,
                modifier = Modifier.size(glyph(TurnipTheme.typography.body)),
            )
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                ProfileAccessibility.earnedTitle(record, trickTitle = title),
                style = TurnipTheme.typography.body.weight(FontWeight.SemiBold),
            )
            Text(
                ProfileAccessibility.galleryDay(record.earnedAt.atZone(ZoneId.systemDefault()).toLocalDate()),
                style = TurnipTheme.typography.subheadline,
                color = TurnipTheme.colors.secondary,
            )
        }
    }
}

// Ladders

@Composable
private fun Ladders() {
    Column(
        modifier = Modifier.testTag("achievements-ladders"),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        SectionHeader("How levels and reps work")
        Column(
            Modifier
                .fillMaxWidth()
                .background(TurnipTheme.colors.secondarySystemBackground, RoundedCornerShape(12.dp))
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val style = TurnipTheme.typography.subheadline
            Text(ProfileAccessibility.levelLadder, style = style)
            Text(ProfileAccessibility.repLadder, style = style)
            Text(ProfileAccessibility.ladderNote, style = style, color = TurnipTheme.colors.secondary)
        }
    }
}

/**
 * SwiftUI's two flexible `LazyVGrid` columns, 12 apart, inside the page's scroll: [items] in rows of two, each cell
 * half the width, a row as tall as its taller cell with the other centred beside it.
 */
@Composable
private fun <T> TwoColumns(
    items: List<T>,
    modifier: Modifier = Modifier,
    cell: @Composable ColumnScope.(T) -> Unit,
) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        for (pair in items.chunked(2)) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                for (item in pair) {
                    Column(Modifier.weight(1f)) { cell(item) }
                }
                if (pair.size == 1) Spacer(Modifier.weight(1f))
            }
        }
    }
}

/** One of the achievements page's totals: a figure over what it counts. */
@Composable
private fun AchievementStat(value: Int, label: String, systemImage: ImageVector, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(TurnipTheme.colors.secondarySystemBackground, RoundedCornerShape(12.dp))
            .semantics(mergeDescendants = true) {}
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Icon(
            systemImage,
            contentDescription = null,
            tint = TurnipTheme.colors.accent,
            modifier = Modifier.size(glyph(TurnipTheme.typography.subheadline)),
        )
        Text(
            NumberFormat.getIntegerInstance().format(value),
            style = TurnipTheme.typography.title2.weight(FontWeight.Bold),
        )
        Text(label, style = TurnipTheme.typography.caption, color = TurnipTheme.colors.secondary)
    }
}

/**
 * One trick's tile on the achievements page: its level and reps, each with a bar toward the next step that reads from
 * today's count (as [AchievementCard]'s do), and its first and last day.
 */
@Composable
private fun AchievementTile(progress: TrickProgress, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(TurnipTheme.colors.secondarySystemBackground, RoundedCornerShape(12.dp))
            .testTag("achievement-tile-${progress.trick.identifier}")
            .clearAndSetSemantics {
                contentDescription = ProfileAccessibility.levelCardLabel(progress)
                stateDescription = ProfileAccessibility.tileValue(progress)
            }
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            progress.trick.title,
            style = TurnipTheme.typography.headline,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("Level ${progress.level}", style = TurnipTheme.typography.title3.weight(FontWeight.Bold))
            ProfileProgressBar(
                value = AchievementCard.fraction(progress, AchievementKind.level),
                tint = TurnipTheme.colors.accent,
            )
            Text(
                ProfileAccessibility.levelCardValue(progress),
                style = TurnipTheme.typography.caption,
                color = TurnipTheme.colors.secondary,
            )
        }
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                ProfileAccessibility.repsHeadline(progress),
                style = TurnipTheme.typography.subheadline.weight(FontWeight.SemiBold),
            )
            ProfileProgressBar(
                value = AchievementCard.fraction(progress, AchievementKind.reps),
                tint = TurnipTheme.colors.orange,
            )
            Text(
                ProfileAccessibility.repsCardValue(progress),
                style = TurnipTheme.typography.caption,
                color = TurnipTheme.colors.secondary,
            )
        }
        ProfileAccessibility.practicedDays(progress)?.let { days ->
            Text(days, style = TurnipTheme.typography.caption2, color = TurnipTheme.colors.secondary)
        }
    }
}
