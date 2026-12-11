package com.hoiekim.turnip.profile

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.spring
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsBottomHeight
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.windowInsetsTopHeight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBackIos
import androidx.compose.material.icons.automirrored.filled.ArrowForwardIos
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.SportsGymnastics
import androidx.compose.material.icons.outlined.CalendarToday
import androidx.compose.material.icons.outlined.People
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.Sell
import androidx.compose.material.icons.outlined.SportsGymnastics
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.hoiekim.turnip.app.FloatingTabBarMetrics
import com.hoiekim.turnip.app.LocalRootControlsInVerticalBar
import com.hoiekim.turnip.app.LocalRootTopControlsOutsidePages
import com.hoiekim.turnip.app.ProfileScreenShape
import com.hoiekim.turnip.contribution.VocabularyStore
import com.hoiekim.turnip.designsystem.ScrimIconButton
import com.hoiekim.turnip.designsystem.TurnipTheme
import com.hoiekim.turnip.designsystem.screenHeaderItemPlacement
import com.hoiekim.turnip.designsystem.touchTarget
import com.hoiekim.turnip.designsystem.weight
import com.hoiekim.turnip.foundation.CGFloat
import com.hoiekim.turnip.foundation.KeyValueStore
import com.hoiekim.turnip.home.HomeHeader
import com.hoiekim.turnip.home.SettingsToolbarButton
import com.hoiekim.turnip.home.WordmarkNavigationBar
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale
import java.util.UUID
import kotlin.math.min

/** A screen pushed from the Profile page (`docs/PROFILE_DESIGN.md` §5.2). */
sealed class ProfileRoute {
    /** The clips saved without a name, in the order "Needs a name" opened them. */
    data class NeedsAName(val value: List<UUID>) : ProfileRoute()

    /** A gallery row's clips: the gallery's filter, narrowed to the row's day and trick. */
    data class Gallery(val value: TrickGallery.Scope) : ProfileRoute()

    /**
     * A saved clip, played full screen, among the clips a swipe sideways reaches: its row's grid in the grid's order,
     * as it was when the clip was opened.
     */
    data class Clip(val value: UUID, val among: List<UUID>) : ProfileRoute()

    /** Every achievement as tiles: the achievements carousel's "Show More". */
    data object Achievements : ProfileRoute()
}

/**
 * The Profile tab (`docs/PROFILE_DESIGN.md` §5): the root pager's first page, and the one the app opens on once a
 * clip is saved (`MainTab.landing`), computed on the device from the clip library and never sent anywhere. One
 * scrolling page under the same "Turnip" wordmark header Home leads with: "Needs a name" while any saved clip has no
 * name, a carousel of the achievements each trick has earned, and the gallery, grouped by trick and by date as the
 * user chooses. Its pushed screens own the full screen, so `RootTabView` hides the floating bar and stops the pager
 * while [path] holds one.
 *
 * iOS's `NavigationStack(path:)` is a state-driven stack here: [path] picks the screen shown, a push slides the new
 * screen in from the trailing edge over the one under it, and system Back does what the screen's back chevron does.
 * A screen under a pushed one leaves the composition, as iOS's disappears, and comes back with what it showed (a
 * saveable state holder per place in the stack; the root page's own state is kept here).
 */
@Composable
fun ProfileView(
    library: ClipLibrary,
    vocabulary: VocabularyStore,
    path: List<ProfileRoute>,
    onPathChange: (List<ProfileRoute>) -> Unit,
    openSettings: () -> Unit,
    screenShape: ProfileScreenShape,
    modifier: Modifier = Modifier,
) {
    // The root page's `@State`, kept here rather than in the page so a pushed screen's return finds it as it was.
    val filter = remember { mutableStateOf(TrickGallery.Filter.mine) }
    val groupsByDate = rememberAppStorage(ProfileView.groupsByDateKey, default = true)
    val groupsByTrick = rememberAppStorage(ProfileView.groupsByTrickKey, default = true)
    val listState = rememberLazyListState()

    val latestPath by rememberUpdatedState(path)
    val latestOnPathChange by rememberUpdatedState(onPathChange)
    val push: (ProfileRoute) -> Unit = remember { { route -> latestOnPathChange(latestPath + route) } }
    // Only the screen on top pops: a screen still sliding away can't take the one now up with it.
    val closer: (Int) -> () -> Unit = remember {
        { depth -> { if (latestPath.size == depth) latestOnPathChange(latestPath.dropLast(1)) } }
    }

    // A newer vocabulary can merge two names' counts without the library changing; the first run is `onAppear`'s.
    LaunchedEffect(vocabulary.current) { library.refreshEarned() }
    // Points saved clips at their videos on this device: after a restore onto a new phone the videos arrive over
    // time, so it runs again whenever the app comes back.
    LaunchedEffect(library) { library.relinkAssetsIfDue() }
    val scope = rememberCoroutineScope()
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, library) {
        // The registry replays the events up to its current state to a new observer: that is the appearance the
        // effect above covers, not the app becoming active again.
        var isAttached = false
        val observer = LifecycleEventObserver { _, event ->
            if (isAttached && event == Lifecycle.Event.ON_RESUME) scope.launch { library.relinkAssetsIfDue() }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        isAttached = true
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // A fallback for a screen without its own: each pushed screen's own Back, composed later, does what its chevron
    // does.
    BackHandler(enabled = path.isNotEmpty()) { closer(path.size)() }

    val stateHolder = rememberSaveableStateHolder()
    val knownKeys = remember { mutableSetOf<String>() }
    LaunchedEffect(path) {
        val live = path.indices.map { ProfileView.stateKey(path.subList(0, it + 1)) }.toSet()
        (knownKeys - live).forEach(stateHolder::removeState)
        knownKeys.retainAll(live)
    }

    AnimatedContent(
        targetState = path,
        modifier = modifier
            .fillMaxSize()
            .background(Color.Black),
        transitionSpec = { ProfileView.stackTransition(isPush = targetState.size >= initialState.size, targetState) },
        label = "profile-stack",
    ) { shown ->
        val depth = shown.size
        val route = shown.lastOrNull()
        val key = ProfileView.stateKey(shown)
        if (route != null) knownKeys.add(key)
        stateHolder.SaveableStateProvider(key) {
            when (route) {
                null -> ProfileNavigationBar(showSettings = openSettings, isScrolled = listState.isScrolled()) {
                    ProfilePage(
                        library = library,
                        vocabulary = vocabulary,
                        filter = filter,
                        groupsByDate = groupsByDate,
                        groupsByTrick = groupsByTrick,
                        listState = listState,
                        push = push,
                    )
                }
                is ProfileRoute.NeedsAName -> LibraryNamingView(
                    clipIDs = route.value,
                    library = library,
                    vocabulary = vocabulary,
                    close = closer(depth),
                    shape = screenShape,
                )
                is ProfileRoute.Gallery -> TrickClipsView(
                    scope = route.value,
                    library = library,
                    vocabulary = vocabulary,
                    open = { id, among -> push(ProfileRoute.Clip(id, among)) },
                    close = closer(depth),
                    shape = screenShape,
                )
                is ProfileRoute.Clip -> LibraryClipView(
                    clipID = route.value,
                    among = route.among,
                    library = library,
                    vocabulary = vocabulary,
                    close = closer(depth),
                    shape = screenShape,
                )
                ProfileRoute.Achievements -> AchievementsView(
                    library = library,
                    vocabulary = vocabulary,
                    close = closer(depth),
                    shape = screenShape,
                    push = push,
                )
            }
        }
    }
}

/** [ProfileView]'s statics: its metrics, and the identifiers its gallery's rows and headings carry. */
object ProfileView {
    /** The page's side margin, which the achievements carousel scrolls out past to the screen's edges. */
    const val margin: CGFloat = 16.0
    const val achievementCardWidth: CGFloat = 160.0

    /**
     * The floating tab bar's footprint (`RootTabView`'s `FloatingTabBarMetrics.clearance`): it overlays the page
     * rather than reserving space for itself, so the page's end keeps this much room to scroll out from under it.
     */
    const val floatingTabBarClearance: CGFloat = FloatingTabBarMetrics.clearance

    /** How far the page scrolls, in dp, before the wordmark bar shows its glass over the status bar. */
    const val scrolledThreshold: CGFloat = 0.5

    const val groupsByDateKey = "profile.gallery.groupsByDate"
    const val groupsByTrickKey = "profile.gallery.groupsByTrick"

    /**
     * `gallery-trick-gainer` grouped by trick alone, `gallery-day-2026-12-01` by date alone,
     * `gallery-day-2026-12-01-trick-gainer` by both, `gallery-all` by neither.
     */
    fun identifier(scope: TrickGallery.Scope): String {
        val parts = listOfNotNull(
            scope.day?.let { dayIdentifier(it) },
            scope.trickKey?.let { "trick-" + Trick(key = it, name = it).identifier },
        )
        return "gallery-" + if (parts.isEmpty()) "all" else parts.joinToString("-")
    }

    fun dayIdentifier(day: LocalDate): String =
        String.format(Locale.ROOT, "day-%04d-%02d-%02d", day.year, day.monthValue, day.dayOfMonth)

    /** The gallery's line when its filter keeps no named clip. */
    fun galleryEmptyMessage(filter: TrickGallery.Filter): String =
        if (filter == TrickGallery.Filter.mine) {
            "No named clips of yours yet."
        } else {
            "No named clips of someone else yet."
        }

    /** Where a pushed screen's saved state is kept: one per place in the stack and route there. */
    internal fun stateKey(path: List<ProfileRoute>): String = "${path.size}/${path.lastOrNull()}"

    /** The push slide's spring: critically damped, settling in about the 0.35 s a UIKit push takes. */
    private val slideSpring = spring(
        dampingRatio = Spring.DampingRatioNoBouncy,
        stiffness = 320f,
        visibilityThreshold = IntOffset.VisibilityThreshold,
    )

    /**
     * The navigation stack's push and pop: the screen pushed slides in from the trailing edge over the one under it,
     * which drifts a third of the way off the other side, and a pop plays it back. The deeper screen is drawn on top.
     */
    internal fun stackTransition(isPush: Boolean, target: List<ProfileRoute>): ContentTransform {
        val transform = if (isPush) {
            slideInHorizontally(slideSpring) { it } togetherWith slideOutHorizontally(slideSpring) { -it / 3 }
        } else {
            slideInHorizontally(slideSpring) { -it / 3 } togetherWith slideOutHorizontally(slideSpring) { it }
        }
        return ContentTransform(
            targetContentEnter = transform.targetContentEnter,
            initialContentExit = transform.initialContentExit,
            targetContentZIndex = target.size.toFloat(),
        )
    }
}

/**
 * The Profile root's bar (`ProfileNavigationBar`): the shared transparent wordmark bar ([WordmarkNavigationBar]) plus
 * the settings gear at its trailing end, over [content]. The gear rides the bar rather than the page, as iOS 26's
 * toolbar item does; it is left out where `RootTabView` draws the gear outside the pages instead
 * ([LocalRootTopControlsOutsidePages]: down the vertical bar, or beside the status UI's corner block).
 *
 * [isScrolled] is whether the page has moved up past its rest position, which iOS's bar reads from the scroll view
 * itself: the bar's glass shows over the status bar only then.
 */
@Composable
fun ProfileNavigationBar(
    showSettings: () -> Unit,
    isScrolled: Boolean,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val controlsOutsidePages = LocalRootTopControlsOutsidePages.current
    Box(modifier.fillMaxSize()) {
        WordmarkNavigationBar(isScrolled = isScrolled, content = content)
        if (!controlsOutsidePages) {
            SettingsToolbarButton(
                action = showSettings,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .windowInsetsPadding(WindowInsets.statusBars.union(WindowInsets.displayCutout))
                    .screenHeaderItemPlacement(hangsFromStatusBar = false),
            )
        }
    }
}

/**
 * One achievement card (`docs/PROFILE_DESIGN.md` §6): a trick's level, or the highest rep milestone it has earned,
 * with a bar toward the next step that reads from today's count.
 */
@Composable
fun AchievementCard(progress: TrickProgress, kind: AchievementKind, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(TurnipTheme.colors.secondarySystemBackground, RoundedCornerShape(12.dp))
            .testTag("achievement-${progress.trick.identifier}-${kind.rawValue}")
            .clearAndSetSemantics {
                contentDescription = AchievementCard.label(progress, kind)
                stateDescription = AchievementCard.value(progress, kind)
            }
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            progress.trick.title,
            style = TurnipTheme.typography.subheadline,
            color = TurnipTheme.colors.secondary,
        )
        Text(AchievementCard.headline(progress, kind), style = TurnipTheme.typography.title3.weight(FontWeight.Bold))
        ProfileProgressBar(
            value = AchievementCard.fraction(progress, kind),
            tint = if (kind == AchievementKind.level) TurnipTheme.colors.accent else TurnipTheme.colors.orange,
        )
        Text(
            AchievementCard.value(progress, kind),
            style = TurnipTheme.typography.caption,
            color = TurnipTheme.colors.secondary,
        )
    }
}

/** [AchievementCard]'s words and its bar's fill. */
object AchievementCard {
    fun headline(progress: TrickProgress, kind: AchievementKind): String = when (kind) {
        AchievementKind.level -> "Level ${progress.level}"
        AchievementKind.reps -> "${progress.repMilestone ?: 0} reps"
    }

    fun label(progress: TrickProgress, kind: AchievementKind): String = when (kind) {
        AchievementKind.level -> ProfileAccessibility.levelCardLabel(progress)
        AchievementKind.reps -> ProfileAccessibility.repsCardLabel(progress, milestone = progress.repMilestone ?: 0)
    }

    fun value(progress: TrickProgress, kind: AchievementKind): String = when (kind) {
        AchievementKind.level -> ProfileAccessibility.levelCardValue(progress)
        AchievementKind.reps -> ProfileAccessibility.repsCardValue(progress)
    }

    /** Today's count against the next step; a full bar at the top of the ladder. */
    fun fraction(progress: TrickProgress, kind: AchievementKind): Double = when (kind) {
        AchievementKind.level -> {
            val next = progress.nextLevel
            if (next == null) 1.0 else min(progress.sessions.toDouble() / next.sessions, 1.0)
        }
        AchievementKind.reps -> {
            val next = progress.nextRepMilestone
            if (next == null) 1.0 else min(progress.reps.toDouble() / next, 1.0)
        }
    }
}

// The page

@Composable
private fun ProfilePage(
    library: ClipLibrary,
    vocabulary: VocabularyStore,
    filter: MutableState<TrickGallery.Filter>,
    groupsByDate: MutableState<Boolean>,
    groupsByTrick: MutableState<Boolean>,
    listState: LazyListState,
    push: (ProfileRoute) -> Unit,
) {
    val clips = library.clips
    val earned = library.earned
    val current = vocabulary.current
    val progress = remember(clips, earned, current) {
        val counts = Achievements.counts(clips, current, ZoneId.systemDefault())
        Achievements.progress(counts = counts, earned = earned, vocabulary = current)
    }
    val grouping = TrickGallery.Grouping(byDate = groupsByDate.value, byTrick = groupsByTrick.value)
    val sections = remember(clips, filter.value, grouping, current) {
        TrickGallery.sections(clips, filter.value, grouping, current, ZoneId.systemDefault())
    }
    val unnamed = library.unnamedClips
    val margin = ProfileView.margin.dp
    val inVerticalBar = LocalRootControlsInVerticalBar.current

    LazyColumn(
        state = listState,
        modifier = Modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
            .testTag("profile"),
    ) {
        // The status bar's room, unless the wordmark bar already keeps it: the header sits right under it at rest.
        item(key = "status-bar") { Spacer(Modifier.windowInsetsTopHeight(WindowInsets.statusBars)) }
        // Scroll content, not chrome, as on Home: it leads the page and scrolls away with it.
        item(key = "header") { HomeHeader() }
        item(key = "privacy") {
            PrivacyNote(
                Modifier
                    .padding(horizontal = margin)
                    .padding(top = 8.dp),
            )
        }
        if (clips.isEmpty() && earned.isEmpty()) {
            item(key = "empty") {
                EmptyState(
                    Modifier
                        .padding(horizontal = margin)
                        .padding(top = sectionSpacing),
                )
            }
        } else {
            if (unnamed.isNotEmpty()) {
                item(key = "needs-a-name") {
                    NeedsANameRow(
                        count = unnamed.size,
                        open = { push(ProfileRoute.NeedsAName(unnamed.map { it.id })) },
                        modifier = Modifier
                            .padding(horizontal = margin)
                            .padding(top = sectionSpacing),
                    )
                }
            }
            item(key = "achievements-header") {
                AchievementsHeader(
                    showsMore = progress.isNotEmpty(),
                    showMore = { push(ProfileRoute.Achievements) },
                    modifier = Modifier
                        .padding(horizontal = margin)
                        .padding(top = sectionSpacing),
                )
            }
            if (progress.isEmpty()) {
                item(key = "achievements-empty") {
                    Text(
                        "Name a clip of yourself to start that trick's levels.",
                        style = TurnipTheme.typography.subheadline,
                        color = TurnipTheme.colors.secondary,
                        modifier = Modifier
                            .padding(horizontal = margin)
                            .padding(top = 12.dp),
                    )
                }
            } else {
                // Out to the screen's edges, so a card scrolls off the side rather than being cut at the page's
                // margin; the first card still starts at it.
                item(key = "achievements-carousel") { AchievementsCarousel(progress, Modifier.padding(top = 12.dp)) }
            }
            item(key = "gallery-header") {
                GalleryHeader(
                    filter = filter,
                    groupsByDate = groupsByDate,
                    groupsByTrick = groupsByTrick,
                    modifier = Modifier
                        .padding(horizontal = margin)
                        .padding(top = sectionSpacing),
                )
            }
            if (sections.isEmpty()) {
                item(key = "gallery-empty") {
                    Text(
                        ProfileView.galleryEmptyMessage(filter.value),
                        style = TurnipTheme.typography.subheadline,
                        color = TurnipTheme.colors.secondary,
                        modifier = Modifier
                            .padding(horizontal = margin)
                            .padding(top = 12.dp),
                    )
                }
            } else {
                // Lazy, as grouping by date can give hundreds of rows, each loading a still.
                sections.forEachIndexed { sectionIndex, section ->
                    val sectionTop = if (sectionIndex == 0) 12.dp else 16.dp
                    val day = section.day
                    if (day != null) {
                        item(key = "heading-$day") {
                            DayHeading(
                                day,
                                Modifier
                                    .padding(horizontal = margin)
                                    .padding(top = sectionTop),
                            )
                        }
                    }
                    section.rows.forEachIndexed { rowIndex, row ->
                        val top = when {
                            rowIndex > 0 -> 0.dp
                            day != null -> 8.dp
                            else -> sectionTop
                        }
                        item(key = "row-${row.scope.day}-${row.scope.trickKey}") {
                            GalleryRow(
                                row = row,
                                isFirst = rowIndex == 0,
                                isLast = rowIndex == section.rows.lastIndex,
                                open = { push(ProfileRoute.Gallery(row.scope)) },
                                modifier = Modifier
                                    .padding(horizontal = margin)
                                    .padding(top = top),
                            )
                        }
                    }
                }
            }
        }
        // The floating tab bar overlays this page rather than reserving space for itself.
        item(key = "clearance") {
            Column {
                Spacer(Modifier.windowInsetsBottomHeight(WindowInsets.navigationBars))
                Spacer(Modifier.height(if (inVerticalBar) 0.dp else ProfileView.floatingTabBarClearance.dp))
            }
        }
    }
}

/** The page's blocks are 28 apart, as iOS's stack spaces them. */
private val sectionSpacing: Dp = 28.dp

@Composable
private fun LazyListState.isScrolled(): Boolean {
    val threshold = with(LocalDensity.current) { ProfileView.scrolledThreshold.dp.toPx() }
    val scrolled by remember(this, threshold) {
        derivedStateOf { firstVisibleItemIndex > 0 || firstVisibleItemScrollOffset > threshold }
    }
    return scrolled
}

@Composable
private fun PrivacyNote(modifier: Modifier = Modifier) {
    Row(
        modifier = modifier
            .semantics(mergeDescendants = true) {}
            .testTag("profile-privacy-note"),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            Icons.Filled.Lock,
            contentDescription = null,
            tint = TurnipTheme.colors.secondary,
            modifier = Modifier.size(glyph(TurnipTheme.typography.footnote)),
        )
        Text(
            "Your Profile stays on this phone.",
            style = TurnipTheme.typography.footnote,
            color = TurnipTheme.colors.secondary,
        )
    }
}

@Composable
private fun EmptyState(modifier: Modifier = Modifier) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) {}
            .testTag("profile-empty")
            .padding(vertical = 48.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(
            Icons.Filled.SportsGymnastics,
            contentDescription = null,
            tint = TurnipTheme.colors.secondary,
            modifier = Modifier.size(glyph(TurnipTheme.typography.largeTitle)),
        )
        Text("No clips yet", style = TurnipTheme.typography.headline)
        Text(
            "Save clips from a video and name their tricks. Each trick's levels, reps and clips gather here.",
            style = TurnipTheme.typography.subheadline,
            color = TurnipTheme.colors.secondary,
            textAlign = TextAlign.Center,
        )
    }
}

// Needs a name

@Composable
private fun NeedsANameRow(count: Int, open: () -> Unit, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(TurnipTheme.colors.secondarySystemBackground)
            .clickable(role = Role.Button, onClick = open)
            .semantics { contentDescription = ProfileAccessibility.needsANameLabel(count) }
            .testTag("needs-a-name")
            .padding(16.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            Icons.Outlined.Sell,
            contentDescription = null,
            tint = TurnipTheme.colors.accent,
            modifier = Modifier.size(glyph(TurnipTheme.typography.title3)),
        )
        Column(
            modifier = Modifier
                .weight(1f)
                .clearAndSetSemantics {},
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text("Needs a name", style = TurnipTheme.typography.headline)
            Text(
                ProfileAccessibility.clipCount(count),
                style = TurnipTheme.typography.subheadline,
                color = TurnipTheme.colors.secondary,
            )
        }
        RowChevron()
    }
}

// Achievements

/** The section's heading, and "Show More" to every achievement as tiles ([AchievementsView]). */
@Composable
private fun AchievementsHeader(showsMore: Boolean, showMore: () -> Unit, modifier: Modifier = Modifier) {
    Row(modifier = modifier.fillMaxWidth()) {
        SectionHeader("Achievements", Modifier.alignByBaseline())
        Spacer(Modifier.weight(1f))
        if (showsMore) {
            Text(
                "Show More",
                style = TurnipTheme.typography.subheadline.weight(FontWeight.SemiBold),
                color = TurnipTheme.colors.accent,
                modifier = Modifier
                    .alignByBaseline()
                    .clickable(role = Role.Button, onClick = showMore)
                    .touchTarget(insetBy = 10.dp)
                    .testTag("achievements-show-more"),
            )
        }
    }
}

/** A carousel of each trick's cards, the trick practiced most recently first. */
@Composable
private fun AchievementsCarousel(progress: List<TrickProgress>, modifier: Modifier = Modifier) {
    LazyRow(
        modifier = modifier
            .fillMaxWidth()
            .testTag("achievements-carousel"),
        contentPadding = PaddingValues(horizontal = ProfileView.margin.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.Top,
    ) {
        progress.forEach { trick ->
            item(key = "${trick.id}-level") {
                AchievementCard(trick, AchievementKind.level, Modifier.width(ProfileView.achievementCardWidth.dp))
            }
            if (trick.repMilestone != null) {
                item(key = "${trick.id}-reps") {
                    AchievementCard(trick, AchievementKind.reps, Modifier.width(ProfileView.achievementCardWidth.dp))
                }
            }
        }
    }
}

// Gallery

@Composable
private fun GalleryHeader(
    filter: MutableState<TrickGallery.Filter>,
    groupsByDate: MutableState<Boolean>,
    groupsByTrick: MutableState<Boolean>,
    modifier: Modifier = Modifier,
) {
    Row(modifier = modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        SectionHeader("Gallery")
        Spacer(Modifier.weight(1f))
        GalleryMenu(filter, groupsByDate, groupsByTrick)
    }
}

/**
 * Whose clips the gallery shows and how it groups them, in a menu beside its heading so they take no room of their
 * own. The menu's glyph is filled while it shows someone else's clips, as Home's filter glyph is while it filters:
 * with the filter inside the menu, nothing else on the page says so.
 */
@Composable
private fun GalleryMenu(
    filter: MutableState<TrickGallery.Filter>,
    groupsByDate: MutableState<Boolean>,
    groupsByTrick: MutableState<Boolean>,
) {
    var isExpanded by remember { mutableStateOf(false) }
    val grouping = TrickGallery.Grouping(byDate = groupsByDate.value, byTrick = groupsByTrick.value)
    Box {
        FilterGlyph(
            isFilled = filter.value != TrickGallery.Filter.mine,
            modifier = Modifier
                .clickable(role = Role.Button) { isExpanded = true }
                .touchTarget(insetBy = 10.dp)
                .semantics {
                    contentDescription = "Gallery options"
                    stateDescription = ProfileAccessibility.galleryOptionsValue(filter.value, grouping)
                }
                .testTag("gallery-options"),
        )
        DropdownMenu(expanded = isExpanded, onDismissRequest = { isExpanded = false }) {
            Column(
                Modifier
                    .selectableGroup()
                    .testTag("gallery-filter"),
            ) {
                GalleryMenuItem("Me", Icons.Outlined.Person, isChecked = filter.value == TrickGallery.Filter.mine) {
                    filter.value = TrickGallery.Filter.mine
                    isExpanded = false
                }
                GalleryMenuItem(
                    "Someone else",
                    Icons.Outlined.People,
                    isChecked = filter.value == TrickGallery.Filter.someoneElse,
                ) {
                    filter.value = TrickGallery.Filter.someoneElse
                    isExpanded = false
                }
            }
            HorizontalDivider(color = TurnipTheme.colors.separator)
            GalleryMenuItem(
                "Group by date",
                Icons.Outlined.CalendarToday,
                isChecked = groupsByDate.value,
                isToggle = true,
                modifier = Modifier.testTag("gallery-group-by-date"),
            ) {
                groupsByDate.value = !groupsByDate.value
                isExpanded = false
            }
            GalleryMenuItem(
                "Group by trick",
                Icons.Outlined.SportsGymnastics,
                isChecked = groupsByTrick.value,
                isToggle = true,
                modifier = Modifier.testTag("gallery-group-by-trick"),
            ) {
                groupsByTrick.value = !groupsByTrick.value
                isExpanded = false
            }
        }
    }
}

/**
 * A menu row as iOS lays a picker's choice or a toggle out in a menu: the check leading while it's chosen or on, the
 * title, its glyph trailing. Read as a choice that's selected or not, or as a switch with its state.
 */
@Composable
private fun GalleryMenuItem(
    title: String,
    icon: ImageVector,
    isChecked: Boolean,
    modifier: Modifier = Modifier,
    isToggle: Boolean = false,
    action: () -> Unit,
) {
    DropdownMenuItem(
        text = { Text(title) },
        onClick = action,
        modifier = modifier.semantics {
            if (isToggle) {
                stateDescription = if (isChecked) "On" else "Off"
            } else {
                selected = isChecked
            }
        },
        leadingIcon = {
            if (isChecked) {
                Icon(Icons.Filled.Check, contentDescription = null)
            } else {
                Spacer(Modifier.size(24.dp))
            }
        },
        trailingIcon = { Icon(icon, contentDescription = null) },
    )
}

/** `line.3.horizontal.decrease.circle`, outlined or filled, at the menu label's title-2 size, in the tint. */
@Composable
private fun FilterGlyph(isFilled: Boolean, modifier: Modifier = Modifier) {
    val accent = TurnipTheme.colors.accent
    val side = glyph(TurnipTheme.typography.title2)
    Box(
        modifier = modifier
            .size(side)
            .then(
                if (isFilled) {
                    Modifier.background(accent, CircleShape)
                } else {
                    Modifier.border(1.5.dp, accent, CircleShape)
                },
            ),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            Icons.Filled.FilterList,
            contentDescription = null,
            tint = if (isFilled) Color.Black else accent,
            modifier = Modifier.size(side * 0.6f),
        )
    }
}

@Composable
private fun DayHeading(day: LocalDate, modifier: Modifier = Modifier) {
    Text(
        ProfileAccessibility.galleryDay(day),
        style = TurnipTheme.typography.subheadline.weight(FontWeight.SemiBold),
        color = TurnipTheme.colors.secondary,
        modifier = modifier
            .semantics { heading() }
            .testTag("gallery-${ProfileView.dayIdentifier(day)}-heading"),
    )
}

/**
 * One gallery row, a segment of its section's rounded card: the newest clip's still, the row's title and count, and
 * a divider under it to the next row's text.
 */
@Composable
private fun GalleryRow(
    row: TrickGallery.Row,
    isFirst: Boolean,
    isLast: Boolean,
    open: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val title = ProfileAccessibility.galleryRowTitle(row)
    val radius = 12.dp
    val shape = RoundedCornerShape(
        topStart = if (isFirst) radius else 0.dp,
        topEnd = if (isFirst) radius else 0.dp,
        bottomStart = if (isLast) radius else 0.dp,
        bottomEnd = if (isLast) radius else 0.dp,
    )
    Column(
        modifier
            .fillMaxWidth()
            .clip(shape)
            .background(TurnipTheme.colors.secondarySystemBackground),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(role = Role.Button, onClick = open)
                .semantics { contentDescription = ProfileAccessibility.galleryRowLabel(title, row.clips.size) }
                .testTag(ProfileView.identifier(row.scope))
                .padding(horizontal = 12.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            row.clips.firstOrNull()?.let { newest ->
                LibraryClipThumbnail(
                    clip = newest,
                    modifier = Modifier
                        .size(44.dp)
                        .clip(RoundedCornerShape(8.dp)),
                )
            }
            Column(
                modifier = Modifier
                    .weight(1f)
                    .clearAndSetSemantics {},
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(title, style = TurnipTheme.typography.body.weight(FontWeight.SemiBold))
                Text(
                    ProfileAccessibility.clipCount(row.clips.size),
                    style = TurnipTheme.typography.subheadline,
                    color = TurnipTheme.colors.secondary,
                )
            }
            RowChevron()
        }
        if (!isLast) {
            HorizontalDivider(
                modifier = Modifier.padding(start = 68.dp),
                thickness = Dp.Hairline,
                color = TurnipTheme.colors.separator,
            )
        }
    }
}

/** A row's `chevron.forward`: footnote-sized, semibold, in the tertiary color. */
@Composable
private fun RowChevron() {
    Icon(
        Icons.AutoMirrored.Filled.ArrowForwardIos,
        contentDescription = null,
        tint = TurnipTheme.colors.tertiary,
        modifier = Modifier.size(glyph(TurnipTheme.typography.footnote) * 0.8f),
    )
}

/** A section's title-3 heading, read as a heading. */
@Composable
internal fun SectionHeader(title: String, modifier: Modifier = Modifier) {
    Text(
        title,
        style = TurnipTheme.typography.title3.weight(FontWeight.SemiBold),
        modifier = modifier.semantics { heading() },
    )
}

// Shared by the Profile's screens

/**
 * SwiftUI's linear `ProgressView(value:)` tinted [tint]: a 4 dp rounded bar over the system fill. The figures it draws
 * are always printed beside it too.
 */
@Composable
internal fun ProfileProgressBar(value: Double, tint: Color, modifier: Modifier = Modifier) {
    LinearProgressIndicator(
        progress = { value.toFloat().coerceIn(0f, 1f) },
        modifier = modifier
            .fillMaxWidth()
            .height(4.dp),
        color = tint,
        trackColor = TurnipTheme.colors.systemFill,
        strokeCap = StrokeCap.Round,
        gapSize = 0.dp,
        drawStopIndicator = {},
    )
}

/**
 * The navigation bar of a screen the Profile pushes, as iOS's inline bar lays it out: the title centered in headline
 * type, the back chevron leading and the screen's items trailing, in Material's 64 dp band below the status bar
 * ([com.hoiekim.turnip.designsystem.ScreenHeaderMetrics]).
 */
@Composable
internal fun ProfileScreenBar(
    title: String,
    modifier: Modifier = Modifier,
    navigationIcon: @Composable () -> Unit = {},
    actions: @Composable RowScope.() -> Unit = {},
) {
    CenterAlignedTopAppBar(
        title = {
            Text(
                title,
                style = TurnipTheme.typography.headline,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.semantics { heading() },
            )
        },
        modifier = modifier,
        navigationIcon = navigationIcon,
        actions = actions,
        windowInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal),
        colors = TopAppBarDefaults.centerAlignedTopAppBarColors(
            containerColor = Color.Black,
            scrolledContainerColor = Color.Black,
            navigationIconContentColor = Color.White,
            titleContentColor = Color.White,
            actionIconContentColor = Color.White,
        ),
        contentPadding = TopAppBarDefaults.ContentPadding,
    )
}

/** The back chevron of a pushed screen, a glass circle as iOS 26's bar draws its back button. */
@Composable
internal fun ProfileBackButton(accessibilityLabel: String, testTag: String, action: () -> Unit) {
    ScrimIconButton(
        systemImage = Icons.AutoMirrored.Filled.ArrowBackIos,
        accessibilityLabel = accessibilityLabel,
        modifier = Modifier.testTag(testTag),
        action = action,
    )
}

/**
 * The size a Material icon stands at where an SF Symbol would be set in [font]: a little larger than the font, as a
 * Material glyph fills about three quarters of its box. Scales with the font scale, as the symbols do.
 */
@Composable
internal fun glyph(font: TextStyle): Dp = with(LocalDensity.current) { font.fontSize.toDp() } * 1.3f

/**
 * SwiftUI's `@AppStorage(key)` for a Boolean: state backed by [KeyValueStore.standard] under the same key, written
 * through on every change.
 */
@Composable
internal fun rememberAppStorage(key: String, default: Boolean): MutableState<Boolean> =
    remember(key) { AppStorageBoolean(key, default) }

private class AppStorageBoolean(private val key: String, default: Boolean) : MutableState<Boolean> {
    private val state = mutableStateOf(KeyValueStore.standard.getBoolean(key) ?: default)

    override var value: Boolean
        get() = state.value
        set(newValue) {
            state.value = newValue
            KeyValueStore.standard.putBoolean(key, newValue)
        }

    override fun component1(): Boolean = value

    override fun component2(): (Boolean) -> Unit = { value = it }
}
