package com.hoiekim.turnip.app

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.node.CompositionLocalConsumerModifierNode
import androidx.compose.ui.node.LayoutModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.currentValueOf
import androidx.compose.ui.node.invalidateMeasurement
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.constrainWidth
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.offset
import com.hoiekim.turnip.camera.CameraCaptureView
import com.hoiekim.turnip.camera.CameraCaptureViewModel
import com.hoiekim.turnip.camera.CameraRecording
import com.hoiekim.turnip.contribution.VocabularyStore
import com.hoiekim.turnip.designsystem.AnimationCurve
import com.hoiekim.turnip.designsystem.ErrorAlert
import com.hoiekim.turnip.designsystem.ScreenHeaderMetrics
import com.hoiekim.turnip.designsystem.SurfaceMaterial
import com.hoiekim.turnip.designsystem.TurnipTheme
import com.hoiekim.turnip.designsystem.frameInWindow
import com.hoiekim.turnip.designsystem.screenHeaderItemPlacement
import com.hoiekim.turnip.designsystem.surfaceMaterial
import com.hoiekim.turnip.foundation.AppEnvironment
import com.hoiekim.turnip.foundation.CGFloat
import com.hoiekim.turnip.foundation.CGPoint
import com.hoiekim.turnip.foundation.CGSize
import com.hoiekim.turnip.home.GalleryFilterButton
import com.hoiekim.turnip.home.HomeSettingsButton
import com.hoiekim.turnip.home.HomeView
import com.hoiekim.turnip.home.VideoLibraryViewModel
import com.hoiekim.turnip.media.AVURLAsset
import com.hoiekim.turnip.photos.PhotoLibrary
import com.hoiekim.turnip.processing.VideoPoseArchive
import com.hoiekim.turnip.profile.ClipLibrary
import com.hoiekim.turnip.profile.ProfileRoute
import com.hoiekim.turnip.profile.ProfileView
import com.hoiekim.turnip.settings.SettingsView
import com.hoiekim.turnip.settings.TurnipSettingsStore
import com.hoiekim.turnip.trickdetection.ClipPhotosSaver
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.PI
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Which of the app's root pages is showing, in the order the tab bar draws its icons — left to right, or top to bottom
 * down the vertical bar — and the order `RootTabView`'s pager lays the pages out: swiping right from Home reaches the
 * Profile, the same way tapping its icon does. [ordinal] is the page's index in the pager.
 */
enum class MainTab {
    profile,
    home,
    ;

    /**
     * The tab bar's test tag for this tab. The home tab's is "tab-videos": it names what the tab shows, not the enum
     * case, and UI tests drive it.
     */
    val accessibilityIdentifier: String
        get() = when (this) {
            profile -> "tab-profile"
            home -> "tab-videos"
        }

    companion object {
        /**
         * The page the app opens on: the Profile once [library] holds a saved clip, since a returning user's training
         * log is what they come back to, and the gallery before that, since a new user's first step is a video and the
         * Profile has nothing to show yet. Main thread.
         */
        fun landing(library: ClipLibrary): MainTab = if (library.clips.isEmpty()) home else profile
    }
}

/**
 * The floating bar's approximate footprint, shared with the gallery grid (scroll room) and `ProfileView` so each can
 * reserve clearance for the bar — it overlays their content rather than pushing it up, so without this their
 * bottom-most content would be permanently stuck underneath it.
 */
object FloatingTabBarMetrics {
    const val clearance: CGFloat = 100.0
}

/**
 * Keeps a root page's last content scrollable out from under the floating tab bar, which overlays the page rather than
 * reserving space for itself: applied to whichever view ends the page, so [applies] is false on one that only
 * sometimes does. Nothing when the tab bar sits in the vertical bar beside the page instead
 * ([LocalRootControlsInVerticalBar]).
 */
fun Modifier.floatingTabBarClearance(applies: Boolean = true): Modifier =
    this then FloatingTabBarClearanceElement(applies)

private data class FloatingTabBarClearanceElement(val applies: Boolean) :
    ModifierNodeElement<FloatingTabBarClearanceNode>() {
    override fun create() = FloatingTabBarClearanceNode(applies)

    override fun update(node: FloatingTabBarClearanceNode) {
        node.applies = applies
        node.invalidateMeasurement()
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "floatingTabBarClearance"
        properties["applies"] = applies
    }
}

/** Bottom padding of [FloatingTabBarMetrics.clearance], read against the vertical bar where it is laid out. */
private class FloatingTabBarClearanceNode(var applies: Boolean) :
    Modifier.Node(),
    LayoutModifierNode,
    CompositionLocalConsumerModifierNode {
    override fun MeasureScope.measure(measurable: Measurable, constraints: Constraints): MeasureResult {
        val inVerticalBar = currentValueOf(LocalRootControlsInVerticalBar)
        val bottom = if (applies && !inVerticalBar) FloatingTabBarMetrics.clearance.dp.roundToPx() else 0
        val placeable = measurable.measure(constraints.offset(vertical = -bottom))
        return layout(
            constraints.constrainWidth(placeable.width),
            constraints.constrainHeight(placeable.height + bottom),
        ) { placeable.place(0, 0) }
    }
}

/**
 * The app's root screen: a swipeable, two-page pager (the Profile, then the gallery) with a custom floating pill in
 * place of a docked bottom bar, which would label every icon. The camera isn't a page: the gallery's first tile opens
 * it, sliding up over everything.
 *
 * The pager is Compose's [HorizontalPager], whose swipe the root can switch off itself (`userScrollEnabled`): iOS's
 * `PageSwipeLock`, which digs the page `TabView`'s collection view out of UIKit to stop its pan recognizer, has no
 * work left to do here, so it is folded into this one flag ([swipeEnabled]).
 *
 * With a vertical bar ([VerticalBar]), the pager stays inside the safe area beside it, and the tab bar, Home's filter,
 * and the settings control move into that column. Every screen past the root lays its top controls down the column
 * too: the camera and Home's destinations over their own full-window frames, and the Profile's pushed screens, which
 * keep to the pager beside it, through [ProfileScreenShape]. With the status UI's corner block instead
 * ([StatusCorner]), Home's filter and the settings control move out of the pages to the block's side; the Profile's
 * pushed screens put their bar's trailing items in a row under the bar there.
 *
 * Owns the one [VideoLibraryViewModel] shared by the camera and Home, since a finished camera recording needs to hand
 * its take to the same gallery and navigation state a tapped tile would. Owns the Profile's navigation path too, since
 * whether a Profile screen is pushed decides the pager's swipe and the bar's visibility here, and the Settings sheet,
 * shared by both root tabs and the vertical bar.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RootTabView(modifier: Modifier = Modifier) {
    val viewModel = remember { VideoLibraryViewModel() }
    // The camera's session, pose model and picked lens and format, kept for the launch while the camera screen itself
    // comes and goes. Not read here: it publishes the live pose many times a second while recording, which only the
    // camera screen draws. The screen starts the session as it appears, and this view stops it as the camera closes.
    val camera = remember { CameraCaptureViewModel() }
    // The shape for the screens the Profile pushes, and where they hand their top controls for the vertical bar's
    // column here. This view writes the shape, and only the column draws the controls ([ProfileScreenColumn]).
    val profileScreen = remember { ProfileScreenShape() }
    val pagerState = rememberPagerState(initialPage = MainTab.landing(ClipLibrary.shared).ordinal) {
        MainTab.entries.size
    }
    var profilePath by remember { mutableStateOf(emptyList<ProfileRoute>()) }
    var showsCamera by remember { mutableStateOf(false) }
    // Whether the camera's next arrival or departure slides; a finished take drops it at once.
    var cameraSlides by remember { mutableStateOf(true) }
    // A fresh camera screen for every opening, as iOS inserts a new view: one opened while the last still slides away
    // starts the session again rather than inheriting a screen whose session was just stopped.
    var cameraOpening by remember { mutableIntStateOf(0) }
    val cameraProgress = remember { Animatable(0f) }
    var showsSettings by remember { mutableStateOf(false) }
    var recordingSaveError by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val selectedTab = MainTab.entries[pagerState.currentPage]

    DisposableEffect(Unit) {
        onDispose {
            viewModel.close()
            camera.stop()
            camera.close()
        }
    }

    // The page swipe belongs to the pages' roots alone. While Home presents a destination (true from the tap on), the
    // Profile has a screen pushed, or the camera is up, that screen owns its own horizontal gestures — Processing
    // browses videos with one, Needs a name pages clips with one — and the pager would otherwise take every one of
    // them first.
    val swipeEnabled = !viewModel.isPresentingDestination &&
        !viewModel.hasSpinachSelection &&
        profilePath.isEmpty() &&
        !showsCamera

    // Pages to `tab` the way a swipe does: a control that leads to another page plays the same slide the page swipe
    // plays (docs/UIUX.md, "A gesture and its button play one animation").
    fun slide(tab: MainTab) {
        scope.launch { pagerState.animateScrollToPage(tab.ordinal) }
    }

    // Slides the camera up over the gallery, from the gallery's camera tile.
    fun openCamera() {
        cameraOpening += 1
        cameraSlides = true
        showsCamera = true
    }

    // Drops the camera: sliding back down from its cancel chevron, at once for a finished take. The session stops here
    // as the camera closes, not as the closing screen goes: that is once its slide ends, and a camera opened again
    // meanwhile is a new screen on the same session, which the old one's late stop would freeze under it.
    fun hideCamera(slides: Boolean) {
        cameraSlides = slides
        showsCamera = false
        camera.stop()
    }

    // Where a take goes when it can't be a draft: the gallery, through the same `ClipPhotosSaver` Save Clips uses,
    // then on to `viewModel.select` as a tapped tile goes. The file is removed only once it's safely in the gallery:
    // removed on a failed save, such as with gallery access denied, it would take the user's only copy of the footage
    // with it. Saved with no album whatever Settings' "Save to an album" says: that names where saved clips go, and
    // this is the raw take.
    suspend fun saveToPhotos(recording: CameraRecording) {
        try {
            val identifier = ClipPhotosSaver().saveVideo(recording.fileURL)
            // What the camera scored live is the take's pose from now on, so analyzing it again reuses it
            // (`VideoPoseArchive`): fingerprinted off the recording, the same bytes the gallery now holds, which goes
            // once that is done. Off the way to the clip list, so the take lands as soon as it is saved; the launch
            // sweep takes a recording a session left behind.
            val fileURL = recording.fileURL
            val livePose = recording.livePose
            if (livePose != null) {
                AppEnvironment.appScope.launch(Dispatchers.IO) {
                    VideoPoseArchive.Fingerprint.of(AVURLAsset(fileURL))?.let { fingerprint ->
                        VideoPoseArchive.shared.keep(livePose, identifier, fingerprint)
                    }
                    fileURL.delete()
                }
            } else {
                withContext(Dispatchers.IO) { fileURL.delete() }
            }
            val asset = withContext(Dispatchers.IO) {
                PhotoLibrary.shared.fetchAssets(listOf(identifier)).firstObject
            } ?: return
            hideCamera(slides = false)
            pagerState.scrollToPage(MainTab.home.ordinal)
            viewModel.select(asset, detectedClips = recording.detectedClips, partialPose = recording.partialPose)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            recordingSaveError = error.message ?: error.toString()
        }
    }

    // A recording finished: keep it as a draft (`DraftStore`), out of the gallery until Save Clips puts it there, and
    // open it the way a tapped tile opens its video, with the clips the camera detected live; then drop the camera so
    // the user sees it land. The draft is a file of the app's own from that moment, so a kill afterwards finds it in
    // Home's Drafts row. What the camera scored live goes into the draft's own pose archive, so Processing scores only
    // what live inference missed, today or on a reopen. Should no draft be possible, the take goes to the gallery as
    // it stops, so it is never lost.
    fun handleRecorded(recording: CameraRecording) {
        scope.launch {
            val draft = try {
                viewModel.drafts.create(recording.fileURL)
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                saveToPhotos(recording)
                return@launch
            }
            recording.livePose?.let { viewModel.drafts.keepLivePose(it, draft) }
            // At once, unlike the cancel chevron and a tab tap: `open` opens the expansion cover over Home in this same
            // update, and a camera still sliding away, or a page still sliding in, underneath it would hand the
            // cover's flight a moving backdrop.
            hideCamera(slides = false)
            pagerState.scrollToPage(MainTab.home.ordinal)
            viewModel.open(draft, detectedClips = recording.detectedClips, partialPose = recording.partialPose)
        }
    }

    LaunchedEffect(showsCamera) {
        val target = if (showsCamera) 1f else 0f
        if (cameraSlides) {
            cameraProgress.animateTo(target, AnimationCurve.easeInOut(0.3).spec())
        } else {
            cameraProgress.snapTo(target)
        }
    }
    val isCameraOnScreen by remember { derivedStateOf { showsCamera || cameraProgress.value > 0f } }

    BackHandler(enabled = showsCamera) { hideCamera(slides = true) }

    BoxWithConstraints(modifier.fillMaxSize().background(Color.Black)) {
        val windowSize = CGSize(maxWidth.value.toDouble(), maxHeight.value.toDouble())
        val insets = rememberSafeAreaInsets()
        val verticalBar = VerticalBar(safeAreaInsets = insets)
        // The status UI's corner block, or nil. Measured over the whole window, which this root spans.
        val occlusions = rememberWindowOcclusions()
        val corner = if (verticalBar == null) {
            StatusCorner(occlusions = occlusions, windowSize = windowSize, safeAreaTop = insets.top)
        } else {
            null
        }
        val screenShape = ProfileScreenShape.Value(verticalBar = verticalBar, statusCorner = corner)
        // Written here, after the composition that measured it: never during one.
        LaunchedEffect(screenShape) { profileScreen.update(screenShape) }
        val openSettings = { showsSettings = true }
        val controlsFade = AnimationCurve.easeInOut(0.2)

        Box(
            Modifier
                .fillMaxSize()
                // The keyboard's room comes from here, as iOS's root keeps the keyboard's safe area: without it a
                // screen the Profile pushes types under the keyboard.
                .imePadding()
                .then(if (showsCamera) Modifier.clearAndSetSemantics {} else Modifier),
        ) {
            CompositionLocalProvider(
                LocalRootControlsInVerticalBar provides (verticalBar != null),
                LocalRootTopControlsOutsidePages provides (verticalBar != null || corner != null),
                LocalVerticalBar provides verticalBar,
            ) {
                HorizontalPager(
                    state = pagerState,
                    // Inside the side insets, so a page settles beside the vertical bar rather than under it. No side
                    // insets on any other phone held upright, so this changes nothing there.
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(start = insets.leading.dp, end = insets.trailing.dp),
                    userScrollEnabled = swipeEnabled,
                    // Both pages stay composed, as the page `TabView` keeps them: the page off screen keeps its scroll
                    // and state for the swipe back.
                    beyondViewportPageCount = 1,
                    key = { MainTab.entries[it] },
                ) { page ->
                    // Only the Profile's pushed screens hand their controls to the column here: Home's destinations
                    // cover the window and lay their own down it.
                    when (MainTab.entries[page]) {
                        MainTab.profile -> ProfileView(
                            library = ClipLibrary.shared,
                            vocabulary = VocabularyStore.shared,
                            videoLibrary = viewModel,
                            path = profilePath,
                            onPathChange = { profilePath = it },
                            openSettings = openSettings,
                            screenShape = profileScreen,
                        )
                        MainTab.home -> HomeView(
                            viewModel = viewModel,
                            openCamera = ::openCamera,
                            openSettings = openSettings,
                        )
                    }
                }
            }

            val barAlignment = if (verticalBar?.edge == HorizontalEdge.leading) Alignment.TopStart else Alignment.TopEnd
            AnimatedVisibility(
                visible = verticalBar != null && swipeEnabled,
                modifier = Modifier.align(barAlignment),
                enter = fadeIn(controlsFade.spec()),
                exit = fadeOut(controlsFade.spec()),
            ) {
                val bar = verticalBar ?: return@AnimatedVisibility
                VerticalBarControls(
                    selectedTab = selectedTab,
                    viewModel = viewModel,
                    bottomInset = insets.bottom,
                    openSettings = openSettings,
                    onSelect = ::slide,
                    modifier = Modifier.width(bar.width.dp).fillMaxHeight(),
                )
            }
            AnimatedVisibility(
                visible = verticalBar != null && !swipeEnabled && profilePath.isNotEmpty(),
                modifier = Modifier.fillMaxSize(),
                enter = fadeIn(controlsFade.spec()),
                exit = fadeOut(controlsFade.spec()),
            ) {
                // The pushed screen's own top controls, which it can't reach from the page.
                val bar = verticalBar ?: return@AnimatedVisibility
                ProfileScreenColumn(slot = profileScreen.controls, bar = bar)
            }
            AnimatedVisibility(
                visible = corner != null && swipeEnabled,
                modifier = Modifier.align(Alignment.TopEnd),
                enter = fadeIn(controlsFade.spec()),
                exit = fadeOut(controlsFade.spec()),
            ) {
                StatusCornerControls(
                    selectedTab = selectedTab,
                    viewModel = viewModel,
                    openSettings = openSettings,
                    // Level with the wordmark, which each page lays out this far from the top of the window
                    // (`WordmarkNavigationBar`): the page's bar shares the top inset with the block here.
                    modifier = Modifier.padding(
                        top = max(insets.top - ScreenHeaderMetrics.barHeight.value, 0.0).dp,
                        end = (corner?.width ?: 0.0).dp,
                    ),
                )
            }
            // An overlay, not an inset: the grid scrolls underneath it rather than stopping short, so it reads as
            // floating over the content instead of a docked bar. Visible on every page's root so its selection marker
            // has something to slide between. Hidden once Home opens a destination, the Profile pushes a screen or the
            // camera is up, each of which has its own way back and needs the full screen — and beside a vertical bar,
            // which holds it instead.
            AnimatedVisibility(
                visible = verticalBar == null && swipeEnabled,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom)),
                enter = fadeIn(controlsFade.spec()) + slideInVertically(controlsFade.spec()) { it },
                exit = fadeOut(controlsFade.spec()) + slideOutVertically(controlsFade.spec()) { it },
            ) {
                FloatingTabBar(selectedTab = selectedTab, axis = TabBarAxis.horizontal, onSelect = ::slide)
            }
        }

        if (isCameraOnScreen) {
            key(cameraOpening) {
                CompositionLocalProvider(LocalVerticalBar provides verticalBar) {
                    CameraCaptureView(
                        viewModel = camera,
                        onFinished = ::handleRecorded,
                        onCancel = { hideCamera(slides = true) },
                        // The whole window's height: the camera's black reaches under the status bar and the
                        // navigation bar, and a shorter move would leave that strip showing.
                        modifier = Modifier.graphicsLayer {
                            translationY = (1f - cameraProgress.value) * size.height
                        },
                    )
                }
            }
        }
    }

    if (showsSettings) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { showsSettings = false },
            sheetState = sheetState,
            containerColor = TurnipTheme.colors.secondarySystemBackground,
            // One detent, as iOS's Settings sheet has: no grabber.
            dragHandle = null,
        ) {
            SettingsView(
                settings = TurnipSettingsStore.shared,
                onDismiss = {
                    scope.launch { sheetState.hide() }.invokeOnCompletion { showsSettings = false }
                },
            )
        }
    }

    // A distinct alert from Home's "Couldn't open video" — that one is about resolving an existing library video, not
    // about this just-recorded file failing to save. Sharing it would misname the failure to the user.
    ErrorAlert(
        title = "Couldn't Save Recording",
        message = recordingSaveError,
        onMessageChange = { recordingSaveError = it },
    )
}

/** Across the bottom of the screen, or down the vertical bar's column: SwiftUI's `Axis`. */
private enum class TabBarAxis { horizontal, vertical }

/**
 * The root pages' controls in the vertical bar's column ([VerticalBar]), stacked the way the system stacks its own bar
 * items there: the page's controls at the top, under the status bar, and the tab bar at the foot. Home shows the filter
 * above the settings gear; the Profile shows the gear alone.
 */
@Composable
private fun VerticalBarControls(
    selectedTab: MainTab,
    viewModel: VideoLibraryViewModel,
    // The window's bottom safe-area inset, kept clear under the tab bar.
    bottomInset: CGFloat,
    openSettings: () -> Unit,
    onSelect: (MainTab) -> Unit,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    val occlusions = rememberWindowOcclusions()
    var origin by remember { mutableStateOf(CGPoint.zero) }
    val fade = AnimationCurve.easeInOut(0.2)
    // Measures the column itself, which reaches the top of the window, for the status UI's region over it.
    BoxWithConstraints(modifier.onGloballyPositioned { origin = it.frameInWindow(density).origin }) {
        val columnSize = CGSize(maxWidth.value.toDouble(), maxHeight.value.toDouble())
        val local = occlusions.map { it.offsetBy(-origin.x, -origin.y) }
        val top = VerticalBar.controlsTop(below = local, columnSize = columnSize)
        Column(
            Modifier
                .fillMaxSize()
                .padding(top = top.dp, bottom = max(bottomInset, MINIMUM_BOTTOM_PADDING).dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            AnimatedVisibility(
                visible = selectedTab == MainTab.home,
                enter = fadeIn(fade.spec()) + expandVertically(fade.spec()),
                exit = fadeOut(fade.spec()) + shrinkVertically(fade.spec()),
            ) {
                GalleryFilterButton(viewModel = viewModel, placement = GalleryFilterButton.Placement.rootControls)
            }
            HomeSettingsButton(action = openSettings)
            Spacer(Modifier.weight(1f))
            FloatingTabBar(selectedTab = selectedTab, axis = TabBarAxis.vertical, onSelect = onSelect)
        }
    }
}

/** The least room under the vertical bar's tab bar, on a display with no bottom inset. */
private const val MINIMUM_BOTTOM_PADDING: CGFloat = 16.0

/**
 * The root pages' top controls beside the status UI's corner block ([StatusCorner]), where the pages' own bars would
 * leave them under it: in the row a bar lays its items in, filter then gear as on Home's bar, ending as far from the
 * block as a bar's items end from the screen's edge.
 */
@Composable
private fun StatusCornerControls(
    selectedTab: MainTab,
    viewModel: VideoLibraryViewModel,
    openSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val fade = AnimationCurve.easeInOut(0.2)
    Row(
        modifier.screenHeaderItemPlacement(hangsFromStatusBar = false),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AnimatedVisibility(
            visible = selectedTab == MainTab.home,
            enter = fadeIn(fade.spec()) + expandHorizontally(fade.spec()),
            exit = fadeOut(fade.spec()) + shrinkHorizontally(fade.spec()),
        ) {
            GalleryFilterButton(viewModel = viewModel, placement = GalleryFilterButton.Placement.rootControls)
        }
        HomeSettingsButton(action = openSettings)
    }
}

/**
 * The top controls of the screen the Profile pushed, down the vertical bar's column: whatever the screen last handed
 * [slot] ([VerticalBarSlotControls]).
 */
@Composable
private fun ProfileScreenColumn(slot: VerticalBarSlot, bar: VerticalBar) {
    val controls = slot.controls ?: return
    VerticalBarColumn(bar = bar) { controls() }
}

/**
 * The floating tab bar: the Profile, then the gallery grid. A custom capsule rather than a docked bottom bar, which
 * would label every icon. [axis] is across the bottom of the screen, or down the vertical bar's column: the same pill
 * turned a quarter turn, as the system turns its own tab bar there. [onSelect] pages to the tapped tab; the bar never
 * writes the selection itself, so a tap can't skip the slide a swipe to the same page plays.
 *
 * One selection pill slides between the icons: its place follows [selectedTab] on one spring whichever way the
 * selection changed — a tap or a page swipe — so the pill moves the same way for both, rather than one fading out
 * while another fades in.
 */
@Composable
private fun FloatingTabBar(
    selectedTab: MainTab,
    axis: TabBarAxis,
    onSelect: (MainTab) -> Unit,
    modifier: Modifier = Modifier,
) {
    val indicator by animateFloatAsState(
        targetValue = selectedTab.ordinal.toFloat(),
        // SwiftUI's `.spring(response: 0.35, dampingFraction: 0.8)`.
        animationSpec = spring(dampingRatio = 0.8f, stiffness = (2 * PI / 0.35).pow(2).toFloat()),
        label = "tab-indicator",
    )
    val isHorizontal = axis == TabBarAxis.horizontal
    // The long side gets the wide padding whichever way the pill runs.
    val along = 28.dp
    val across = 8.dp
    Box(
        modifier
            .surfaceMaterial(SurfaceMaterial.glass, RoundedCornerShape(percent = 50))
            .padding(horizontal = if (isHorizontal) along else across, vertical = if (isHorizontal) across else along),
    ) {
        // The selected tab's pill. A plain translucent fill, not a second glass surface: the outer capsule is already
        // the bar's material.
        Box(
            Modifier
                .offset {
                    val step = ((TAB_BUTTON_SIZE + TAB_SPACING).dp.toPx() * indicator).roundToInt()
                    if (isHorizontal) IntOffset(step, 0) else IntOffset(0, step)
                }
                .size(TAB_BUTTON_SIZE.dp)
                .background(Color.White.copy(alpha = 0.2f), CircleShape),
        )
        val buttons: @Composable () -> Unit = {
            TabButton(MainTab.profile, Icons.Filled.AccountCircle, "Profile", selectedTab, onSelect)
            TabButton(MainTab.home, Icons.Filled.GridView, "Videos", selectedTab, onSelect)
        }
        if (isHorizontal) {
            Row(horizontalArrangement = Arrangement.spacedBy(TAB_SPACING.dp)) { buttons() }
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(TAB_SPACING.dp)) { buttons() }
        }
    }
}

private const val TAB_BUTTON_SIZE = 44
private const val TAB_SPACING = 40

/**
 * One tab's icon. The test tag derives from the tab, not the label — the home tab's is "tab-videos", naming what the
 * tab shows rather than the enum case, and UI tests drive it.
 */
@Composable
private fun TabButton(
    tab: MainTab,
    icon: ImageVector,
    label: String,
    selectedTab: MainTab,
    onSelect: (MainTab) -> Unit,
) {
    val isSelected = selectedTab == tab
    // `.title2.weight(.semibold)`: an SF Symbol set in that style, as a Material icon a little larger than the font.
    val glyph = with(LocalDensity.current) { TurnipTheme.typography.title2.fontSize.toDp() } * 1.3f
    Box(
        Modifier
            .size(TAB_BUTTON_SIZE.dp)
            .clickable(
                interactionSource = null,
                indication = ripple(bounded = false, radius = (TAB_BUTTON_SIZE / 2).dp),
                role = Role.Button,
            ) { onSelect(tab) }
            .semantics {
                contentDescription = label
                selected = isSelected
            }
            .testTag(tab.accessibilityIdentifier),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = if (isSelected) Color.White else Color.White.copy(alpha = 0.4f),
            modifier = Modifier.size(glyph),
        )
    }
}
