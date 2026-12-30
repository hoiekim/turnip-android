package com.hoiekim.turnip.home

import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.outlined.FilterList
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.VideocamOff
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.max
import com.hoiekim.turnip.R
import com.hoiekim.turnip.app.FloatingTabBarMetrics
import com.hoiekim.turnip.app.LocalRootControlsInVerticalBar
import com.hoiekim.turnip.app.LocalRootTopControlsOutsidePages
import com.hoiekim.turnip.cliplist.ClipListDraft
import com.hoiekim.turnip.cliplist.ClipListItem
import com.hoiekim.turnip.cliplist.ClipListView
import com.hoiekim.turnip.designsystem.AccessDeniedStateView
import com.hoiekim.turnip.designsystem.AnimationCurve
import com.hoiekim.turnip.designsystem.AnyTransition
import com.hoiekim.turnip.designsystem.ErrorAlert
import com.hoiekim.turnip.designsystem.FullScreenCover
import com.hoiekim.turnip.designsystem.GalleryGrid
import com.hoiekim.turnip.designsystem.GlassNoticeView
import com.hoiekim.turnip.designsystem.ScreenHeaderMetrics
import com.hoiekim.turnip.designsystem.ScrimIconButton
import com.hoiekim.turnip.designsystem.StatusStateView
import com.hoiekim.turnip.designsystem.SurfaceMaterial
import com.hoiekim.turnip.designsystem.SystemTransition
import com.hoiekim.turnip.designsystem.TurnipTheme
import com.hoiekim.turnip.designsystem.expansionTransparentNavigationContainer
import com.hoiekim.turnip.designsystem.expansionVideoSurface
import com.hoiekim.turnip.designsystem.glyphSize
import com.hoiekim.turnip.designsystem.onNonZeroFrameChange
import com.hoiekim.turnip.designsystem.screenHeaderItemPlacement
import com.hoiekim.turnip.designsystem.weight
import com.hoiekim.turnip.drafts.Draft
import com.hoiekim.turnip.drafts.DraftAnalysis
import com.hoiekim.turnip.drafts.TakePoster
import com.hoiekim.turnip.foundation.CGRect
import com.hoiekim.turnip.foundation.CGSize
import com.hoiekim.turnip.media.AVURLAsset
import com.hoiekim.turnip.media.SelectedVideo
import com.hoiekim.turnip.photos.MediaAsset
import com.hoiekim.turnip.photos.PhotoLibraryAuthorization
import com.hoiekim.turnip.processing.BrowseNeighbor
import com.hoiekim.turnip.processing.DetectedClips
import com.hoiekim.turnip.processing.PosterLoader
import com.hoiekim.turnip.processing.ProcessingPipeline
import com.hoiekim.turnip.processing.ProcessingView
import com.hoiekim.turnip.processing.VideoPoseArchive
import com.hoiekim.turnip.processing.VideoTrash
import com.hoiekim.turnip.settings.TurnipSettingsStore
import com.hoiekim.turnip.spinach.SpinachSelectionBar
import com.hoiekim.turnip.spinach.SpinachView
import kotlinx.coroutines.delay
import java.util.UUID

/**
 * Home / Video Gallery per docs/UIUX.md: the gallery page *is* the video picker — a grid of every video in the
 * gallery, newest first, three columns across a phone and up to six across a wider screen, after a first tile that
 * opens the camera. Tapping a video tile is the "pick" action. The view model is owned by `RootTabView` (shared with
 * the camera, whose finished recordings feed into the same `select` a tapped tile calls) rather than by this view, and
 * so are the camera ([openCamera], from the grid's first tile) and the Settings sheet ([openSettings], from the gear in
 * Home's bar), which the vertical bar opens from outside Home.
 *
 * A tap flies the tile open into its destination — Processing, or Clip List for a video already analyzed — on a
 * [FullScreenCover] holding [HomeExpansionContainer], which reveals the grid through itself while its card flies.
 */
@Composable
fun HomeView(
    viewModel: VideoLibraryViewModel,
    openCamera: () -> Unit,
    openSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    // A plain reference: this view never displays a setting's value, it only reads `analysisGranularity` at
    // navigation time.
    val settings = TurnipSettingsStore.shared
    // Stable for the life of one tap-to-close cycle: its own `id` never changes even though the video showing inside
    // it can (`browse` replacing `path`'s top element while the cover is up). See docs/EXPANSION_TRANSITIONS.md,
    // "Stable presentation identity", for why a cover keyed to a changing video would re-open on every browse.
    var presentationSlot by remember { mutableStateOf<HomePresentationSlot?>(null) }
    // Whether the expanded video's tile is hidden under the cover's flying card. Not simply "is a slot presented":
    // the cover takes a moment to appear, and a tile hidden before its stand-in exists leaves an empty slot in the
    // grid meanwhile. Set by the container the instant its flight starts, cleared when it slides off sideways (the
    // grid shows through as it goes) and on every new presentation.
    var hidesSourceTile by remember { mutableStateOf(false) }
    // Every visible tile's own frame, keyed by asset identifier, reported up through `LocalVideoTileFrameReporter`.
    val tileFrames = remember { mutableStateMapOf<String, CGRect>() }
    val tileThumbnails = remember { mutableStateMapOf<String, Bitmap>() }
    val reportTileFrame = remember<(String, CGRect?) -> Unit> {
        { identifier, frame ->
            if (frame == null) tileFrames.remove(identifier) else tileFrames[identifier] = frame
        }
    }
    val gridState = rememberLazyGridState()
    val gridIsScrolled by remember(gridState) {
        derivedStateOf { gridState.firstVisibleItemIndex > 0 || gridState.firstVisibleItemScrollOffset > 0 }
    }

    // Sets `presentationSlot` with no system transition: `HomeExpansionContainer` plays its own flight from
    // `progress = 0`, which renders identically to the tile still sitting there (now hidden, replaced by the
    // container's own card at the same frame).
    fun presentSlot(slot: HomePresentationSlot) {
        hidesSourceTile = false
        SystemTransition.present { presentationSlot = slot }
    }

    var showsSpinachSavedNotice by remember { mutableStateOf(false) }
    val showsGrid = viewModel.authorization.canReadLibrary && viewModel.hasLoaded
    val statusBarTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    CompositionLocalProvider(LocalVideoTileFrameReporter provides reportTileFrame) {
        Box(modifier.fillMaxSize()) {
            // `HomeNavigationBar` places the leading Turnip/Spinach mode toggle and the trailing filter and settings
            // controls above the top gradient band.
            HomeNavigationBar(
                viewModel = viewModel,
                showSettings = openSettings,
                isScrolled = showsGrid && gridIsScrolled,
                showsModeToggle = viewModel.authorization != PhotoLibraryAuthorization.NotDetermined,
                modifier = Modifier
                    .fillMaxSize()
                    .background(TurnipTheme.colors.background),
            ) {
                when (val authorization = viewModel.authorization) {
                    // The system permission prompt is up; nothing useful to draw behind it.
                    PhotoLibraryAuthorization.NotDetermined -> Box(Modifier.fillMaxSize(), Alignment.Center) {
                        HomeSpinner()
                    }
                    is PhotoLibraryAuthorization.Denied -> Column(
                        Modifier
                            .fillMaxSize()
                            .padding(top = statusBarTop),
                    ) {
                        Spacer(Modifier.height(ScreenHeaderMetrics.itemRowHeight))
                        PhotosAccessDeniedView(restricted = authorization.restricted, modifier = Modifier.weight(1f))
                    }
                    PhotoLibraryAuthorization.Authorized, PhotoLibraryAuthorization.Limited -> VideoGalleryView(
                        viewModel = viewModel,
                        hiddenAssetIdentifier = presentationSlot
                            ?.takeIf { hidesSourceTile }
                            ?.let { currentIdentifier(viewModel, it) },
                        isCovered = presentationSlot != null || viewModel.spinachSession != null,
                        onCameraTapped = openCamera,
                        onTileTapped = onTileTapped@{ asset, thumbnail ->
                            if (viewModel.galleryMode == GalleryMode.spinach) {
                                if (thumbnail != null) tileThumbnails[asset.localIdentifier] = thumbnail
                                viewModel.toggleSpinachSelection(asset.localIdentifier)
                                return@onTileTapped
                            }
                            // A second tap before the cover is up must not replace the slot that's already presenting.
                            if (presentationSlot != null) return@onTileTapped
                            // A grid tap always lands on Processing once resolved, so it's always worth an aspect-ratio
                            // guess, known synchronously from the tapped asset itself (see `HomeExpansionContainer`'s
                            // `initialAspectRatio` for why this can't wait for the real measurement).
                            presentSlot(HomePresentationSlot(asset.localIdentifier, pixelAspectRatio(asset)))
                            if (thumbnail != null) tileThumbnails[asset.localIdentifier] = thumbnail
                            viewModel.select(asset)
                        },
                        onDraftTapped = onDraftTapped@{ draft, thumbnail ->
                            if (presentationSlot != null) return@onDraftTapped
                            // Only a draft never analyzed lands on Processing, the one that needs a guess; the poster is
                            // the take's own frame, upright, so it has the video's shape.
                            val aspectRatio = if (draft.clips == null && thumbnail != null) {
                                CGSize(thumbnail.width.toDouble(), thumbnail.height.toDouble())
                            } else {
                                null
                            }
                            presentSlot(HomePresentationSlot(draft.assetIdentifier, aspectRatio))
                            if (thumbnail != null) tileThumbnails[draft.assetIdentifier] = thumbnail
                            viewModel.reopen(draft)
                        },
                        onThumbnailLoaded = { identifier, image -> tileThumbnails[identifier] = image },
                        gridState = gridState,
                    )
                }
            }
            GlassNoticeView(
                message = "Saved to Gallery",
                isPresented = showsSpinachSavedNotice,
                onIsPresentedChange = { showsSpinachSavedNotice = it },
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = statusBarTop + ScreenHeaderMetrics.barHeight + 8.dp)
                    .testTag("spinach-saved-notice"),
            )
        }
    }

    LaunchedEffect(viewModel) { viewModel.start() }
    ErrorAlert(title = "Couldn't open video", message = viewModel.errorMessage) { viewModel.errorMessage = it }

    presentationSlot?.let { slot ->
        key(slot.id) {
            FullScreenCover {
                HomeExpansion(
                    slot = slot,
                    viewModel = viewModel,
                    settings = settings,
                    tileFrames = tileFrames,
                    tileThumbnails = tileThumbnails,
                    onFlightStarted = { hidesSourceTile = true },
                    onSlideOutStarted = { hidesSourceTile = false },
                    // The cover's own dismissal (its reverse flight's final step) only clears the slot, the thing it's
                    // bound to; the `presentationSlot` change below cleans up the rest of the selection behind it.
                    onDismiss = { SystemTransition.dismiss { presentationSlot = null } },
                )
            }
        }
    }

    viewModel.spinachSession?.let { session ->
        key(session.id) {
            FullScreenCover {
                SpinachView(
                    session = session,
                    libraryViewModel = viewModel,
                    initialThumbnails = tileThumbnails,
                    onDismiss = { saved ->
                        viewModel.dismissSpinachSession(clearSelection = saved)
                        if (saved) {
                            showsSpinachSavedNotice = true
                        }
                    },
                )
            }
        }
    }

    // `select`/`browse` both land here, including the camera's own finished recordings — which never went through a
    // tile tap, so nothing has created a slot yet. Creates one lazily in that case, with no tile frame to fly from
    // (the container's own fallback centers a small square instead).
    OnChange(viewModel.path.isEmpty()) { isEmpty ->
        if (isEmpty) {
            presentationSlot = null
        } else if (presentationSlot == null) {
            val video = viewModel.path.lastOrNull() ?: return@OnChange
            // Clips already detected land straight on Clip List (the full-screen fallback is right for that), so no
            // aspect-ratio guess — only a video headed for Processing needs one.
            val aspectRatio = if (video.detectedClips == null) {
                viewModel.asset(video.assetIdentifier)?.let(::pixelAspectRatio)
            } else {
                null
            }
            presentSlot(HomePresentationSlot(video.assetIdentifier, aspectRatio))
        }
    }
    OnChange(presentationSlot?.id) { id ->
        if (id != null) return@OnChange
        viewModel.path = emptyList()
        viewModel.cancelSelection()
    }
}

/** `HomeView`'s stable cover identity — see its `presentationSlot`. */
private class HomePresentationSlot(
    val tappedAssetIdentifier: String,
    /**
     * See `HomeExpansionContainer`'s `initialAspectRatio` — `null` when this slot's video is already known to land
     * straight on Clip List, which never letterboxes.
     */
    val initialAspectRatio: CGSize?,
) {
    val id: UUID = UUID.randomUUID()
}

/**
 * The identifier the cover is currently showing: the resolved video once `path` has one, else whichever tile the slot
 * was opened for.
 */
private fun currentIdentifier(viewModel: VideoLibraryViewModel, slot: HomePresentationSlot): String =
    viewModel.path.lastOrNull()?.assetIdentifier ?: slot.tappedAssetIdentifier

/**
 * The library's pixel dimensions already reflect display orientation — what `VideoTrackGeometry.displayedSize`
 * computes from a track, available synchronously with no resolve. `null` for the degenerate dimensions the library can
 * report while an asset's metadata is still settling.
 */
private fun pixelAspectRatio(asset: MediaAsset): CGSize? {
    if (asset.pixelWidth <= 0 || asset.pixelHeight <= 0) return null
    return CGSize(asset.pixelWidth.toDouble(), asset.pixelHeight.toDouble())
}

/**
 * SwiftUI's `.onChange(of:)`: [action] with the new value each time [value] changes, not on the first composition.
 */
@Composable
private fun <T> OnChange(value: T, action: suspend (T) -> Unit) {
    val latest by rememberUpdatedState(action)
    val seen = remember { arrayOf<Any?>(value) }
    LaunchedEffect(value) {
        if (seen[0] == value) return@LaunchedEffect
        seen[0] = value
        latest(value)
    }
}

// MARK: - The cover

/**
 * The cover's whole content: [HomeExpansionContainer]'s flying card and scrim, wrapping whichever of three states
 * applies — still resolving, resolved onto Processing, or resolved straight onto the clip list (a video the camera
 * already analyzed). All three read [viewModel] live, not a value captured at open time, so a browse mid-presentation
 * (changing `path`'s top) updates the content in place rather than needing a new slot.
 */
@Composable
private fun HomeExpansion(
    slot: HomePresentationSlot,
    viewModel: VideoLibraryViewModel,
    settings: TurnipSettingsStore,
    tileFrames: Map<String, CGRect>,
    tileThumbnails: Map<String, Bitmap>,
    onFlightStarted: () -> Unit,
    onSlideOutStarted: () -> Unit,
    onDismiss: () -> Unit,
) {
    val identifier = currentIdentifier(viewModel, slot)
    HomeExpansionContainer(
        sourceFrame = { tileFrames[identifier] },
        thumbnail = tileThumbnails[identifier],
        poster = viewModel.thumbnails.cachedPoster(identifier),
        initialAspectRatio = slot.initialAspectRatio,
        onFlightStarted = onFlightStarted,
        onSlideOutStarted = onSlideOutStarted,
        onDismiss = onDismiss,
    ) { handlers ->
        // See-through, so the container can fade this content in over its flying card; the container's scrim is the
        // backdrop until each destination's own (cut in with its video surface) takes over.
        Box(Modifier.fillMaxSize().expansionTransparentNavigationContainer()) {
            HomeDestination(identifier, handlers, viewModel, settings, tileThumbnails)
        }
    }
}

@Composable
private fun HomeDestination(
    identifier: String,
    handlers: HomeExpansionCloseHandlers,
    viewModel: VideoLibraryViewModel,
    settings: TurnipSettingsStore,
    tileThumbnails: Map<String, Bitmap>,
) {
    val video = viewModel.path.lastOrNull()
    if (video == null) {
        ResolvingDestination(
            thumbnail = tileThumbnails[identifier],
            resolution = viewModel.resolution,
            cancel = {
                viewModel.cancelSelection()
                handlers.onRequestClose()
            },
        )
        return
    }
    val detection = video.detectedClips
    if (detection != null) {
        // System Back does what the list's own back does here: a sideways pop to Home.
        BackHandler { handlers.onRequestSlideClose() }
        Box(Modifier.fillMaxSize()) {
            // The list has no backdrop of its own, so it gets one here — hidden, like a video surface, until the
            // flying card has landed.
            Box(
                Modifier
                    .fillMaxSize()
                    .expansionVideoSurface()
                    .background(TurnipTheme.colors.background),
            )
            Labeling(
                video = video,
                detection = detection,
                asset = video.asset,
                popToRoot = handlers.onRequestSlideClose,
                viewModel = viewModel,
            )
        }
    } else {
        // Ties the screen's identity to the video it's showing: without this, browsing to a neighbor replaces `path`'s
        // top element but the existing Processing screen would be reused, its state and player pointed at the video
        // that just left.
        key(video.assetIdentifier) {
            // Processing's chevron, unless a screen it pushed has Back of its own (composed later, so it wins).
            BackHandler { handlers.onRequestClose() }
            Processing(video, handlers, viewModel, settings, tileThumbnails)
        }
    }
}

/** Processing, for a video with no clips yet: a tapped tile's, or a draft never analyzed. */
@Composable
private fun Processing(
    video: SelectedVideo,
    handlers: HomeExpansionCloseHandlers,
    viewModel: VideoLibraryViewModel,
    settings: TurnipSettingsStore,
    tileThumbnails: Map<String, Bitmap>,
) {
    val isDraft = video.draftID != null
    val runner = remember {
        ProcessingPipeline(
            sampleRate = settings.analysisGranularity,
            poseArchive = video.draftID?.let { viewModel.drafts.poseArchive(it) } ?: VideoPoseArchive.shared,
        )
    }
    val dismissGestureHooks = remember(handlers) {
        ProcessingView.DismissGestureHooks(
            onChanged = handlers.dismissTranslationChanged,
            onEnded = handlers.dismissEnded,
            onCancelled = handlers.dismissCancelled,
        )
    }
    ProcessingView(
        video = video,
        runner = runner,
        autostart = false,
        // The clip list it pushes pops sideways back to Home; this screen's own chevron still flies back into the tile.
        popToRoot = handlers.onRequestSlideClose,
        // A draft's is its Drafts tile's own, the take's first frame too.
        initialPoster = if (!isDraft) {
            viewModel.thumbnails.cachedPoster(video.assetIdentifier)
        } else {
            tileThumbnails[video.assetIdentifier]
        },
        poster = if (!isDraft) {
            viewModel.asset(video.assetIdentifier)?.let { posterLoader(viewModel, it) }
        } else {
            takePosterLoader(video.asset)
        },
        previous = browseNeighbor(viewModel, video, offset = -1),
        next = browseNeighbor(viewModel, video, offset = 1),
        // Renders this screen's browse-in-flight overlay from the same `Resolution` the grid's banner shows. Almost
        // always the swipe this screen just triggered; showing it for the rare unrelated case too (a camera recording
        // resolving in the background) is harmless — it just dims an already-paused video.
        browsingNeighbor = viewModel.resolution,
        cancelBrowsing = viewModel::cancelSelection,
        // A video in the gallery is asked about by the system itself; a draft by this screen.
        trash = VideoTrash(asksFirst = isDraft) { viewModel.trash(video) },
        onRequestClose = handlers.onRequestClose,
        dismissGestureHooks = dismissGestureHooks,
        destination = { result, actions ->
            Labeling(
                video = video,
                detection = result.detection,
                asset = result.asset,
                analysisSkipped = result.analysisSkipped,
                popToRoot = actions.popToRoot,
                analyze = actions.analyze,
                viewModel = viewModel,
            )
        },
    )
}

/**
 * The video Processing's swipe reaches at [offset] (`-1` previous, `+1` next) — `null` when there's nothing there,
 * which is what makes the swipe give only a little at that end of the grid instead of wrapping around. `neighbor` is
 * a pure read, safe in composition; the actual browse — which can grow `videos` — happens only once the swipe lands.
 */
private fun browseNeighbor(viewModel: VideoLibraryViewModel, video: SelectedVideo, offset: Int): BrowseNeighbor? {
    val asset = viewModel.neighbor(video.assetIdentifier, offset) ?: return null
    return BrowseNeighbor(
        poster = posterLoader(viewModel, asset),
        browse = { viewModel.browseToNeighbor(video.assetIdentifier, offset) },
    )
}

private fun posterLoader(viewModel: VideoLibraryViewModel, asset: MediaAsset): PosterLoader =
    { pixelSize -> viewModel.thumbnails.poster(asset, pixelSize) }

/** A draft's poster: its take's first frame, the frame Processing opens on. */
private fun takePosterLoader(asset: AVURLAsset): PosterLoader =
    { pixelSize -> TakePoster.image(asset.url, maxPixelSize = pixelSize) }

/**
 * Where a video lands once it has clips to name: Clip List, over the detection's clips. [analysisSkipped] is
 * Processing's "Clip it" path: the detection is empty because nothing looked, not because nothing was found, so the
 * list doesn't say "No tricks found". The camera path never skips; it always has a real detection, and no Processing
 * screen under it to [analyze] on.
 *
 * A draft's list starts from the clips it was left with when it has them: those a reopened draft carries
 * (`SelectedVideo.draftClips`), or, past a "Clip it", whatever an earlier visit kept. It keeps a fresh analysis in the
 * draft, for a reopen to cut its clips from again.
 */
@Composable
private fun Labeling(
    video: SelectedVideo,
    detection: DetectedClips,
    asset: AVURLAsset,
    analysisSkipped: Boolean = false,
    popToRoot: () -> Unit,
    analyze: (() -> Unit)? = null,
    viewModel: VideoLibraryViewModel,
) {
    val draft = video.draftID?.let { viewModel.drafts.draft(it) }
    val keptClips = video.draftClips ?: if (analysisSkipped) draft?.clips else null
    // Built once per landing, as the list's own state is: a fresh item each composition would be a new clip identity.
    val items = remember(video, detection, keptClips) {
        keptClips ?: detection.clips.map {
            ClipListItem(
                window = it.window,
                cropRect = it.cropRect,
                personID = it.personID,
                names = it.proposal?.prefilledNames ?: emptyList(),
                isAutoDetected = true,
                proposal = it.proposal,
                proposedFrames = it.proposedFrames,
                confidence = it.confidence,
            )
        }
    }
    val listDraft = remember(draft, detection, analysisSkipped) {
        draft?.let {
            ClipListDraft(
                store = viewModel.drafts,
                draft = it,
                analysis = if (video.draftClips == null && !analysisSkipped) DraftAnalysis(detection) else null,
            )
        }
    }
    ClipListView(
        items = items,
        poseFrames = detection.poseFrames,
        people = detection.people,
        windowEmbeddings = detection.windowEmbeddings,
        asset = asset,
        assetIdentifier = video.assetIdentifier,
        duration = video.duration,
        draft = listDraft,
        showsNoTricksFound = video.draftClips == null && detection.clips.isEmpty() && !analysisSkipped,
        popToRoot = popToRoot,
        analyze = analyze,
    )
}

/**
 * The destination while a tapped tile's video is still resolving (a library fetch, possibly a download) — Photos-
 * faithful: the flight happens instantly on tap, onto this full-screen poster-plus-progress state, rather than waiting
 * for the resolve to finish before showing any motion. Shares [ResolutionProgressContent] with Processing's browsing
 * overlay, since this is the same situation (a swipe or tap landed on a video that needs a moment) for the first video
 * instead of a neighbor.
 */
@Composable
private fun ResolvingDestination(
    thumbnail: Bitmap?,
    resolution: VideoLibraryViewModel.Resolution?,
    cancel: () -> Unit,
) {
    // Whether the progress box is up. Lags this view's appearance by `progressDelay`, the way Processing's browsing
    // overlay lags a browse: a local video resolves during the opening flight, and a box that fades in with the
    // flight's chrome only to be replaced by Processing's controls a moment later would read as a flicker.
    var showsProgress by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        delay(RESOLVING_PROGRESS_DELAY_MILLIS)
        showsProgress = true
    }
    // The resolving state's way back is its Cancel.
    BackHandler(onBack = cancel)
    Box(Modifier.fillMaxSize()) {
        // The flying card draws the same poster until it lands.
        Box(
            Modifier
                .fillMaxSize()
                .expansionVideoSurface()
                .background(Color.Black),
        ) {
            thumbnail?.let {
                Image(
                    bitmap = it.asImageBitmap(),
                    contentDescription = null,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Fit,
                )
            }
        }
        val transition = AnyTransition.opacity(AnimationCurve.easeIn(0.15))
        AnimatedVisibility(
            visible = showsProgress,
            modifier = Modifier.align(Alignment.Center),
            enter = transition.enter,
            exit = transition.exit,
        ) {
            ResolutionProgressContent(
                resolution = resolution,
                cancel = cancel,
                modifier = Modifier.background(Color.Black.copy(alpha = 0.55f), RoundedCornerShape(16.dp)),
            )
        }
    }
}

private const val RESOLVING_PROGRESS_DELAY_MILLIS = 400L

// MARK: - The bar's controls

/**
 * The settings entry point as a floating glass circle: iOS's pre-26 corner overlay, and the gear the root draws
 * outside the pages (`RootTabView`) — down the vertical bar's column, or beside the status UI's corner block — for both
 * root tabs. Inside Home's and the Profile's bar it's [SettingsToolbarButton].
 */
@Composable
fun HomeSettingsButton(action: () -> Unit, modifier: Modifier = Modifier) {
    ScrimIconButton(
        systemImage = Icons.Outlined.Settings,
        accessibilityLabel = "Settings",
        modifier = modifier.testTag("settings-button"),
        action = action,
    )
}

/**
 * The settings gear as an item of a root page's bar ([HomeNavigationBar], the Profile's bar): at the trailing end of
 * the wordmark's row, riding the bar's material once scrolled. iOS 26 gives a bar item a glass circle of its own; here
 * that's the same glass circle a [ScrimIconButton] draws.
 */
@Composable
fun SettingsToolbarButton(action: () -> Unit, modifier: Modifier = Modifier) {
    ScrimIconButton(
        systemImage = Icons.Outlined.Settings,
        accessibilityLabel = "Settings",
        modifier = modifier.testTag("settings-button"),
        action = action,
    )
}

/** `GalleryFilterButton`'s nested types, beside `@Composable fun GalleryFilterButton` (docs/PORTING.md §5). */
object GalleryFilterButton {
    enum class Placement {
        /** An item of Home's bar ([HomeNavigationBar]): the bar item's glass circle. */
        toolbar,

        /** A manually styled corner overlay over content: the scrim circle. */
        overlay,

        /**
         * Among the root controls `RootTabView` draws outside the pages (the vertical bar, the status corner), beside
         * the gear [HomeSettingsButton] draws there: glass, the same as `ScrimIconButton`'s default style.
         */
        rootControls,
    }
}

/**
 * The gallery filter entry point: All Items / Favorites / a specific album. Dimmed and disabled without library
 * access, the same way the camera's format menu disables itself while recording — there is nothing for it to filter,
 * and a Favorites tap that silently changes nothing would be worse than an unavailable control.
 *
 * Placed by [HomeNavigationBar] just before the settings gear at the band's trailing end ([placement] `toolbar`), and
 * by `RootTabView` beside the gear outside the pages (`rootControls`). It mirrors [ScrimIconButton]'s look so it reads
 * as the same control family, around a glyph of its own: an outlined circle for All Items and a filled one for any
 * other filter — the outline/filled convention a gallery's own filter control uses — so a filtered grid with real
 * results still shows that a filter is on. TalkBack hears the same state as the control's state description.
 *
 * The iOS menu nests the albums in a submenu; a Material menu doesn't cascade, so the Album row swaps the menu's
 * contents for the album list, headed by a row back.
 */
@Composable
fun GalleryFilterButton(
    viewModel: VideoLibraryViewModel,
    placement: GalleryFilterButton.Placement,
    modifier: Modifier = Modifier,
) {
    var expanded by remember { mutableStateOf(false) }
    var showsAlbums by remember { mutableStateOf(false) }
    val canReadLibrary = viewModel.authorization.canReadLibrary
    val filter = viewModel.filter
    val isAlbumSelected = filter is GalleryFilter.Album
    Box(modifier) {
        Box(
            Modifier
                .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                .alpha(if (canReadLibrary) 1f else 0.4f)
                .clickable(
                    enabled = canReadLibrary,
                    interactionSource = null,
                    indication = ripple(bounded = false, radius = 22.dp),
                    role = Role.Button,
                ) {
                    showsAlbums = false
                    expanded = true
                }
                .semantics {
                    contentDescription = "Filter"
                    // The filled-vs-outline glyph is a purely visual signal; this carries the same state into the
                    // accessibility tree.
                    stateDescription = filter.label
                }
                .testTag("gallery-filter-button"),
            contentAlignment = Alignment.Center,
        ) {
            FilterGlyph(isActive = filter != GalleryFilter.All, placement = placement)
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            val select: (GalleryFilter) -> Unit = { row ->
                expanded = false
                viewModel.selectFilter(row)
            }
            if (!showsAlbums) {
                FilterRow(GalleryFilter.All, filter, select)
                FilterRow(GalleryFilter.Favorites, filter, select)
                if (viewModel.albums.isNotEmpty()) {
                    DropdownMenuItem(
                        text = { Text(if (isAlbumSelected) "Album: ${filter.label}" else "Album") },
                        leadingIcon = { CheckSlot(isSelected = isAlbumSelected) },
                        trailingIcon = {
                            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null)
                        },
                        onClick = { showsAlbums = true },
                    )
                }
            } else {
                DropdownMenuItem(
                    text = { Text("Album") },
                    leadingIcon = { Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, contentDescription = null) },
                    onClick = { showsAlbums = false },
                )
                HorizontalDivider()
                for (album in viewModel.albums) {
                    key(album.localIdentifier) { FilterRow(GalleryFilter.Album(album), filter, select) }
                }
            }
        }
    }
}

/** One filter in the menu, checked while it's the active one. */
@Composable
private fun FilterRow(row: GalleryFilter, active: GalleryFilter, select: (GalleryFilter) -> Unit) {
    DropdownMenuItem(
        text = { Text(row.label) },
        leadingIcon = { CheckSlot(isSelected = active == row) },
        onClick = { select(row) },
    )
}

/** A menu row's leading checkmark, or the same room empty, so the rows' titles line up. */
@Composable
private fun CheckSlot(isSelected: Boolean) {
    if (isSelected) {
        Icon(Icons.Filled.Check, contentDescription = null)
    } else {
        Spacer(Modifier.size(24.dp))
    }
}

/**
 * The filter control's circle — glass for a bar item or a root control, the scrim for an overlay — around a three-line
 * "decrease" glyph in a ring: outlined for All Items, filled (the lines cut out of a solid disc) for any other filter.
 */
@Composable
private fun FilterGlyph(isActive: Boolean, placement: GalleryFilterButton.Placement) {
    val backing = when (placement) {
        GalleryFilterButton.Placement.toolbar, GalleryFilterButton.Placement.rootControls -> Modifier
            .background(SurfaceMaterial.glass.fill, CircleShape)
            .border(Dp.Hairline, SurfaceMaterial.glass.hairline, CircleShape)
        GalleryFilterButton.Placement.overlay -> Modifier.background(TurnipTheme.colors.scrim, CircleShape)
    }
    Box(Modifier.size(44.dp).then(backing), contentAlignment = Alignment.Center) {
        Canvas(
            Modifier
                .size(glyphSize(TurnipTheme.typography.body.weight(FontWeight.SemiBold)))
                // Offscreen, so the filled glyph's cut-out lines clear the disc alone, not the circle behind it.
                .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen },
        ) {
            val side = size.minDimension
            val line = side * 0.085f
            val center = Offset(size.width / 2, size.height / 2)
            if (isActive) {
                drawCircle(Color.White, radius = side / 2, center = center)
            } else {
                drawCircle(Color.White, radius = side / 2 - line / 2, center = center, style = Stroke(width = line))
            }
            val lineColor = if (isActive) Color.Black else Color.White
            val blend = if (isActive) BlendMode.Clear else BlendMode.SrcOver
            for ((fraction, y) in listOf(0.5f to 0.35f, 0.34f to 0.5f, 0.18f to 0.65f)) {
                val half = side * fraction / 2
                drawLine(
                    color = lineColor,
                    start = Offset(center.x - half, side * y),
                    end = Offset(center.x + half, side * y),
                    strokeWidth = line,
                    cap = StrokeCap.Round,
                    blendMode = blend,
                )
            }
        }
    }
}

/**
 * A root page's title row: the "Turnip" wordmark image (mark and text in one image, 36 dp tall), leading, in a
 * bar-height row — on Home, one whose trailing end [HomeNavigationBar] fills with the filter and settings controls.
 * Scroll content (not a bar title) so it scrolls away with the page under it (docs/UIUX.md), on Home and on the
 * Profile alike, so the two pages' headers line up across the swipe between them. The row is the system bar's item
 * row ([ScreenHeaderMetrics.itemRowHeight]), so the bar's trailing controls sit level with the wordmark.
 */
@Composable
fun HomeHeader(modifier: Modifier = Modifier) {
    Box(
        modifier
            .fillMaxWidth()
            .heightIn(min = ScreenHeaderMetrics.itemRowHeight)
            .padding(horizontal = 16.dp)
            .clearAndSetSemantics {
                contentDescription = "Turnip"
                heading()
            },
        contentAlignment = Alignment.CenterStart,
    ) {
        Image(
            painter = painterResource(R.drawable.title_logo),
            contentDescription = null,
            modifier = Modifier.height(HOME_HEADER_LOGO_HEIGHT),
            contentScale = ContentScale.Fit,
        )
    }
}

private val HOME_HEADER_LOGO_HEIGHT = 36.dp

// MARK: - The gallery

/**
 * The grid plus its decorations: a "select more" banner under limited access, and a bottom banner with a cancel button
 * while a tapped video is being fetched. An ordinary full-screen scrollable grid, newest videos first — no
 * landing/reveal state — led by the wordmark, the Drafts section and the camera tile, which stays when there's no
 * video to show, so recording one is always a tap away.
 *
 * - [hiddenAssetIdentifier]: the video currently expanded, whose tile hides rather than leaving the grid:
 *   `HomeExpansionContainer`'s flying card stands in at its exact frame, so hiding avoids any reflow underneath it.
 * - [isCovered]: whether the expansion cover is over this grid. The grid shows through the cover while its card
 *   flies, so nothing here may change in response to the tap's own resolution meanwhile: the tiles stay enabled and
 *   the resolution banner stays down (the cover's own resolving state shows the same progress). The cover already
 *   blocks input.
 * - [onTileTapped]: opens the expansion on an asset, with the tile's already-decoded thumbnail (null if it hasn't
 *   finished its first decode), so the presenter can fly open from exactly here without a second image request.
 * - [onDraftTapped]: reopens a draft from the Drafts section, with its tile's poster.
 * - [gridState]: the grid's scroll state, hoisted so the page's bar can tell when content scrolls under it.
 *
 * Laid out edge to edge: the grid scrolls under the status bar and the banners, its content inset by them.
 */
@Composable
fun VideoGalleryView(
    viewModel: VideoLibraryViewModel,
    hiddenAssetIdentifier: String?,
    onCameraTapped: () -> Unit,
    onTileTapped: (MediaAsset, Bitmap?) -> Unit,
    onDraftTapped: (Draft, Bitmap?) -> Unit,
    onThumbnailLoaded: (String, Bitmap) -> Unit,
    modifier: Modifier = Modifier,
    isCovered: Boolean = false,
    gridState: LazyGridState = rememberLazyGridState(),
) {
    val density = LocalDensity.current
    val statusBarTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val navigationBarBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val isLimited = viewModel.authorization == PhotoLibraryAuthorization.Limited
    val resolution = viewModel.resolution
    val spinachResolution = viewModel.spinachResolution
    val showsSpinachBar = !isCovered && (viewModel.hasSpinachSelection || spinachResolution != null)
    val showsResolutionBanner = !isCovered && !showsSpinachBar && resolution != null
    var topBannerHeight by remember { mutableStateOf(0.dp) }
    var bottomBannerHeight by remember { mutableStateOf(0.dp) }
    val insets = PaddingValues(
        top = statusBarTop + if (isLimited) topBannerHeight else 0.dp,
        bottom = if (showsResolutionBanner || showsSpinachBar) {
            max(bottomBannerHeight, navigationBarBottom)
        } else {
            navigationBarBottom
        },
    )

    // The identifier the grid last recentered on, so the recentering below can tell a tap's own initial resolve (skip
    // — the tile's already on screen) from a real browse to a different one (recenter).
    var lastScrolledIdentifier by remember { mutableStateOf<String?>(null) }
    val hasDrafts = viewModel.drafts.drafts.isNotEmpty()
    OnChange(viewModel.path.lastOrNull()?.assetIdentifier) { identifier ->
        if (identifier == null) {
            lastScrolledIdentifier = null
            return@OnChange
        }
        val previous = lastScrolledIdentifier
        lastScrolledIdentifier = identifier
        // Skip the very first landing (a tap's own initial resolve): that tile is already on screen — it's why it was
        // tappable — and recentering it is both needless and visible, since it fires the instant resolution
        // completes, which for a local video can be well before the expansion's scrim has covered the grid. Only a
        // swipe-to-browse landing on a *different* tile needs the grid recentered on it — the gallery scrolls behind
        // the one-up, as Photos does.
        if (previous == null) return@OnChange
        val index = viewModel.videos.indexOfFirst { it.localIdentifier == identifier }
        if (index < 0 || !viewModel.hasLoaded) return@OnChange
        val hasHint = viewModel.galleryMode == GalleryMode.turnip && viewModel.videos.isNotEmpty()
        gridState.scrollToCentered(
            index + GALLERY_ITEMS_BEFORE_VIDEOS + (if (hasHint) 1 else 0) + (if (hasDrafts) 1 else 0),
        )
    }

    Box(modifier.fillMaxSize()) {
        if (!viewModel.hasLoaded) {
            // Not yet the same thing as "no videos" — the first fetch hasn't run.
            Column(Modifier.fillMaxSize().padding(insets)) {
                Spacer(Modifier.height(ScreenHeaderMetrics.itemRowHeight))
                Box(Modifier.fillMaxWidth().weight(1f), Alignment.Center) { HomeSpinner() }
            }
        } else {
            // Even with no videos: the camera tile leads the grid, and the empty state explains under it.
            BoxWithConstraints(Modifier.fillMaxSize()) {
                GalleryGridContent(
                    viewModel = viewModel,
                    columns = GalleryGrid.columnCount(maxWidth.value.toDouble()),
                    hasDrafts = hasDrafts,
                    hiddenAssetIdentifier = hiddenAssetIdentifier,
                    isDisabled = (viewModel.resolution != null || viewModel.spinachResolution != null) && !isCovered,
                    insets = insets,
                    gridState = gridState,
                    onCameraTapped = onCameraTapped,
                    onTileTapped = onTileTapped,
                    onDraftTapped = onDraftTapped,
                    onThumbnailLoaded = onThumbnailLoaded,
                )
            }
        }
        if (isLimited) {
            LimitedAccessBanner(
                selectMore = viewModel::presentLimitedLibraryPicker,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = statusBarTop + ScreenHeaderMetrics.itemRowHeight)
                    .onSizeChanged { topBannerHeight = with(density) { it.height.toDp() } },
            )
        }
        if (showsSpinachBar) {
            SpinachSelectionBar(
                selectedCount = viewModel.selectedSpinachIdentifiers.size,
                canPatch = viewModel.canStartSpinachPatch,
                resolution = spinachResolution,
                bottomInset = navigationBarBottom,
                onClear = viewModel::clearSpinachSelection,
                onPatch = viewModel::startSpinachPatch,
                onCancelResolution = viewModel::cancelSpinachResolution,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .onSizeChanged { bottomBannerHeight = with(density) { it.height.toDp() } },
            )
        } else if (resolution != null && showsResolutionBanner) {
            ResolutionBanner(
                resolution = resolution,
                cancel = viewModel::cancelSelection,
                bottomInset = navigationBarBottom,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .onSizeChanged { bottomBannerHeight = with(density) { it.height.toDp() } },
            )
        }
    }
}

/** The grid items ahead of the first video: the wordmark and the camera tile (the Drafts section adds one more). */
private const val GALLERY_ITEMS_BEFORE_VIDEOS = 2

/**
 * The extra gap between the grid's full-width sections — wordmark, Drafts, tiles, empty state — over the tiles' own
 * spacing: an iOS scroll view stacks its children with the system's 8 pt spacing.
 */
private val GALLERY_SECTION_SPACING = 8.dp - GalleryGrid.spacing.dp

@Composable
private fun GalleryGridContent(
    viewModel: VideoLibraryViewModel,
    columns: Int,
    hasDrafts: Boolean,
    hiddenAssetIdentifier: String?,
    isDisabled: Boolean,
    insets: PaddingValues,
    gridState: LazyGridState,
    onCameraTapped: () -> Unit,
    onTileTapped: (MediaAsset, Bitmap?) -> Unit,
    onDraftTapped: (Draft, Bitmap?) -> Unit,
    onThumbnailLoaded: (String, Bitmap) -> Unit,
) {
    // What each tile has reported through `onThumbnailLoaded`, kept here too so a tap can read the tapped tile's own
    // thumbnail synchronously.
    val thumbnailCache = remember { HashMap<String, Bitmap>() }
    val reportFrame = LocalVideoTileFrameReporter.current
    // Nothing when the tab bar sits in the vertical bar beside the page instead.
    val clearsTabBar = !LocalRootControlsInVerticalBar.current && !viewModel.hasSpinachSelection
    val isSpinach = viewModel.galleryMode == GalleryMode.spinach
    val videos = viewModel.videos
    // "1 video" / "N videos", announced on entering the grid: a TalkBack user otherwise has no sense of how many
    // videos they're swiping through.
    val gridLabel = if (videos.size == 1) "1 video" else "${videos.size} videos"
    val spacing = GalleryGrid.spacing.dp
    LazyVerticalGrid(
        columns = GridCells.Fixed(columns),
        modifier = Modifier
            .fillMaxSize()
            .semantics {
                contentDescription = gridLabel
                isTraversalGroup = true
            }
            .testTag("video-grid"),
        state = gridState,
        contentPadding = insets,
        verticalArrangement = Arrangement.spacedBy(spacing),
        horizontalArrangement = Arrangement.spacedBy(spacing),
    ) {
        // Reserves the header band's height so the first row sits clear of `HomeNavigationBar`'s leading mode toggle
        // and trailing controls at rest.
        item(key = "header", span = { GridItemSpan(maxLineSpan) }, contentType = "header") {
            Spacer(Modifier.height(ScreenHeaderMetrics.itemRowHeight + GALLERY_SECTION_SPACING))
        }
        if (isSpinach && viewModel.selectedSpinachIdentifiers.isEmpty() && videos.isNotEmpty()) {
            item(key = "spinach-hint", span = { GridItemSpan(maxLineSpan) }, contentType = "hint") {
                Text(
                    text = "Select videos to patch together",
                    style = TurnipTheme.typography.footnote,
                    color = TurnipTheme.colors.secondary,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp)
                        .padding(bottom = 4.dp)
                        .testTag("spinach-selection-hint"),
                )
            }
        } else if (!isSpinach && videos.isNotEmpty()) {
            item(key = "turnip-hint", span = { GridItemSpan(maxLineSpan) }, contentType = "hint") {
                Text(
                    text = "Select a video to snip & create clips",
                    style = TurnipTheme.typography.footnote,
                    color = TurnipTheme.colors.secondary,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp)
                        .padding(bottom = 4.dp)
                        .testTag("turnip-selection-hint"),
                )
            }
        }
        if (!isSpinach && hasDrafts) {
            item(key = "drafts", span = { GridItemSpan(maxLineSpan) }, contentType = "drafts") {
                DraftsSection(
                    drafts = viewModel.drafts,
                    columns = columns,
                    hiddenAssetIdentifier = hiddenAssetIdentifier,
                    isDisabled = isDisabled,
                    onTapped = onDraftTapped,
                    onThumbnailLoaded = onThumbnailLoaded,
                    modifier = Modifier.padding(bottom = GALLERY_SECTION_SPACING),
                )
            }
        }
        if (!isSpinach) {
            item(key = "camera", contentType = "camera") {
                // Disabled while a tapped video resolves, like the video tiles: the cover that resolve opens would land
                // over the camera.
                GalleryCameraTile(action = onCameraTapped, enabled = !isDisabled)
            }
        }
        itemsIndexed(
            videos,
            key = { _, asset -> asset.localIdentifier },
            contentType = { _, _ -> "video" },
        ) { index, asset ->
            GalleryVideoTile(
                asset = asset,
                index = index,
                viewModel = viewModel,
                isHidden = asset.localIdentifier == hiddenAssetIdentifier,
                isDisabled = isDisabled,
                isSpinach = isSpinach,
                reportFrame = reportFrame,
                onTapped = { onTileTapped(asset, thumbnailCache[asset.localIdentifier]) },
                onImageLoaded = { image ->
                    thumbnailCache[asset.localIdentifier] = image
                    onThumbnailLoaded(asset.localIdentifier, image)
                },
            )
        }
        if (videos.isEmpty()) {
            item(key = "empty", span = { GridItemSpan(maxLineSpan) }, contentType = "empty") {
                GalleryEmptyState(viewModel, Modifier.padding(top = GALLERY_SECTION_SPACING))
            }
        }
        // The floating tab bar overlays this screen rather than reserving its own space, so without this the last row
        // (or the empty state) would end up permanently stuck underneath it.
        if (clearsTabBar) {
            item(key = "tab-bar-clearance", span = { GridItemSpan(maxLineSpan) }, contentType = "clearance") {
                Spacer(Modifier.height(FloatingTabBarMetrics.clearance.dp - spacing))
            }
        }
    }
}

@Composable
private fun GalleryVideoTile(
    asset: MediaAsset,
    index: Int,
    viewModel: VideoLibraryViewModel,
    isHidden: Boolean,
    isDisabled: Boolean,
    isSpinach: Boolean,
    reportFrame: (String, CGRect?) -> Unit,
    onTapped: () -> Unit,
    onImageLoaded: (Bitmap) -> Unit,
) {
    val identifier = asset.localIdentifier
    // `.onAppear`: keeps the thumbnail prefetch centered on what's visible, and grows the loaded prefix near its end.
    LaunchedEffect(identifier) { viewModel.tileAppeared(index) }
    DisposableEffect(identifier, reportFrame) {
        onDispose { reportFrame(identifier, null) }
    }
    VideoTileView(
        asset = asset,
        thumbnails = viewModel.thumbnails,
        revision = viewModel.thumbnails.revision(asset),
        isResolving = viewModel.isResolving(asset),
        downloadProgress = viewModel.downloadProgress(asset),
        onImageLoaded = { image -> if (image != null) onImageLoaded(image) },
        showsSelectionBadge = isSpinach,
        selectionOrder = if (isSpinach) viewModel.spinachSelectionOrder(identifier) else null,
        modifier = Modifier
            .alpha(if (isHidden) 0f else 1f)
            .onNonZeroFrameChange { reportFrame(identifier, it) }
            .clickable(enabled = !isDisabled, role = Role.Button, onClick = onTapped),
    )
}

/**
 * A filter matching nothing must not read as an empty library — a user with hundreds of videos and none favorited
 * would otherwise see "No videos" / "Record a tricking session", which is simply false. Checked ahead of the
 * access-driven branch: a filter picked under limited access can still be the reason nothing shows.
 */
@Composable
private fun GalleryEmptyState(viewModel: VideoLibraryViewModel, modifier: Modifier = Modifier) {
    if (viewModel.filter != GalleryFilter.All) {
        StatusStateView(
            systemImage = Icons.Outlined.FilterList,
            title = "No matches",
            message = "No videos match \"${viewModel.filter.label}\".",
            modifier = modifier.fillMaxWidth(),
        ) {
            Button(
                onClick = { viewModel.selectFilter(GalleryFilter.All) },
                modifier = Modifier
                    .padding(top = 8.dp)
                    .testTag("clear-gallery-filter"),
            ) {
                Text("Clear Filter")
            }
        }
    } else {
        val isLimited = viewModel.authorization == PhotoLibraryAuthorization.Limited
        StatusStateView(
            systemImage = Icons.Outlined.VideocamOff,
            title = if (isLimited) "No videos selected" else "No videos",
            message = if (isLimited) {
                "Turnip can only see the videos you choose. Select some, or record one, to get started."
            } else {
                "Record a tricking session with the camera, and it'll show up here."
            },
            modifier = modifier.fillMaxWidth(),
        )
    }
}

/**
 * Scrolls, with no animation, so the item at [index] sits at the center of the grid's content area: iOS's
 * `scrollTo(id, anchor: .center)`.
 */
private suspend fun LazyGridState.scrollToCentered(index: Int) {
    scrollToItem(index)
    val info = layoutInfo
    val visible = info.viewportSize.height - info.beforeContentPadding - info.afterContentPadding
    val itemHeight = info.visibleItemsInfo.firstOrNull { it.index == index }?.size?.height ?: return
    scrollBy(-(visible - itemHeight) / 2f)
}

/** The bar's band of material under the status bar, behind the trailing controls, as iOS's `.bar` background. */
private val BarBackground: Color get() = SurfaceMaterial.thin.fill

@Composable
private fun LimitedAccessBanner(selectMore: () -> Unit, modifier: Modifier = Modifier) {
    Row(
        modifier
            .fillMaxWidth()
            .background(BarBackground)
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .testTag("limited-access-banner"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = "Turnip can only see the videos you've selected.",
            style = TurnipTheme.typography.footnote,
            color = TurnipTheme.colors.secondary,
            modifier = Modifier.weight(1f),
        )
        Spacer(Modifier.size(8.dp))
        BannerTextButton(
            title = "Select More…",
            style = TurnipTheme.typography.footnote.weight(FontWeight.SemiBold),
            tag = "select-more-videos",
            action = selectMore,
        )
    }
}

@Composable
private fun ResolutionBanner(
    resolution: VideoLibraryViewModel.Resolution,
    cancel: () -> Unit,
    bottomInset: Dp,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier
            .fillMaxWidth()
            .background(BarBackground)
            .padding(bottom = bottomInset)
            .padding(16.dp)
            .testTag("resolution-banner"),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        HomeSpinner()
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(resolution.statusTitle, style = TurnipTheme.typography.subheadline)
            resolution.downloadProgress?.let { progress ->
                LinearProgressIndicator(progress = { progress.toFloat() }, modifier = Modifier.fillMaxWidth())
            }
        }
        BannerTextButton(
            title = "Cancel",
            style = TurnipTheme.typography.body,
            tag = "cancel-video-resolution",
            action = cancel,
        )
    }
}

/**
 * A borderless text button in a banner: the accent-colored title alone, as iOS draws a plain `Button` in a bar. Kept
 * to the text's own height so the banner stays a bar, not a toolbar; its touch target still reaches 48 dp.
 */
@Composable
private fun BannerTextButton(title: String, style: TextStyle, tag: String, action: () -> Unit) {
    Text(
        text = title,
        style = style,
        color = TurnipTheme.colors.accent,
        modifier = Modifier
            .clickable(role = Role.Button, onClick = action)
            .padding(vertical = 4.dp)
            .testTag(tag),
    )
}

/** SwiftUI's default `ProgressView()`: a small, grey, indeterminate spinner. */
@Composable
private fun HomeSpinner() {
    CircularProgressIndicator(
        modifier = Modifier.size(20.dp),
        color = TurnipTheme.colors.secondary,
        strokeWidth = 2.dp,
    )
}

/**
 * Denied / restricted empty state. There's no picker fallback once Home is the gallery, so the only way forward is
 * system settings — unless a restriction means system settings can't help either.
 */
@Composable
fun PhotosAccessDeniedView(restricted: Boolean, modifier: Modifier = Modifier) {
    Box(
        modifier
            .fillMaxSize()
            .testTag("photos-access-denied"),
        contentAlignment = Alignment.Center,
    ) {
        AccessDeniedStateView(
            systemImage = Icons.Outlined.PhotoLibrary,
            title = "Turnip needs access to your videos",
            message = if (restricted) {
                "Gallery access is restricted on this device, so Turnip can't show your videos."
            } else {
                "Turnip finds and trims tricks in recordings from your gallery. Allow access in system settings " +
                    "to get started."
            },
            restricted = restricted,
            openSettingsIdentifier = "open-settings",
        )
    }
}

// MARK: - The root pages' bar

/**
 * A root page's bar — Home's and the Profile's: present, transparent, visually empty, and taking no space, with
 * [content] laid out over the whole page. At rest the wordmark header ([HomeHeader]) sits directly under the status
 * bar; a band of material fades in behind the status bar and the bar's row only once content scrolls under it
 * ([isScrolled], from the scroll state of the page that owns it), so the status bar stays legible over tiles passing
 * beneath, and the wordmark doesn't sit under the material before any scroll.
 *
 * Edge to edge, as the page's scroll view is: [content] lays itself out from under the status bar
 * (`WindowInsets.statusBars`) — a scroll view as its top content padding, so it scrolls under the band, anything else
 * as padding — in the grid and in the non-scrolling states alike, so the header doesn't jump when the grid replaces
 * the loading state.
 *
 * The Profile's root adds the settings gear, Home's the filter and the gear ([HomeNavigationBar]), through the
 * overload with `trailingControls`.
 */
@Composable
fun WordmarkNavigationBar(
    isScrolled: Boolean,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    WordmarkNavigationBar(isScrolled = isScrolled, modifier = modifier, trailingControls = null, content = content)
}

/**
 * [WordmarkNavigationBar] with the bar's own trailing items: [trailingControls], at the trailing end of the
 * wordmark's row — level with it at rest, riding over the band once scrolled, and reachable because they're drawn
 * over it rather than under it. `null` leaves them out (the root draws them outside the pages instead).
 */
@Composable
fun WordmarkNavigationBar(
    isScrolled: Boolean,
    modifier: Modifier = Modifier,
    leadingControls: (@Composable RowScope.() -> Unit)? = null,
    trailingControls: (@Composable RowScope.() -> Unit)?,
    content: @Composable () -> Unit,
) {
    val statusBarTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val bandOpacity by animateFloatAsState(
        targetValue = if (isScrolled) 1f else 0f,
        animationSpec = tween(durationMillis = WORDMARK_BAND_FADE_MILLIS),
        label = "WordmarkNavigationBar band",
    )
    Box(modifier.fillMaxSize()) {
        // Filling the page keeps a lone spinner (the not-yet-determined state) centered.
        Box(Modifier.fillMaxSize()) { content() }
        Box(
            Modifier
                .fillMaxWidth()
                .height(statusBarTop + ScreenHeaderMetrics.barHeight)
                .graphicsLayer { alpha = bandOpacity }
                .background(
                    Brush.verticalGradient(
                        0f to BarBackground,
                        0.6f to BarBackground,
                        1f to BarBackground.copy(alpha = 0f),
                    ),
                ),
        )
        if (leadingControls != null) {
            Row(
                Modifier
                    .align(Alignment.TopStart)
                    .padding(top = statusBarTop)
                    .height(ScreenHeaderMetrics.itemRowHeight)
                    .padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(WORDMARK_BAR_ITEM_SPACING),
                verticalAlignment = Alignment.CenterVertically,
                content = leadingControls,
            )
        }
        if (trailingControls != null) {
            Row(
                Modifier
                    .align(Alignment.TopEnd)
                    .padding(top = statusBarTop)
                    // Level with the wordmark header's row, laid out from the status bar's foot as content.
                    .screenHeaderItemPlacement(hangsFromStatusBar = false),
                horizontalArrangement = Arrangement.spacedBy(WORDMARK_BAR_ITEM_SPACING),
                verticalAlignment = Alignment.CenterVertically,
                content = trailingControls,
            )
        }
    }
}

private const val WORDMARK_BAND_FADE_MILLIS = 200

/**
 * The gap between two of the bar's trailing items: 12 dp between their 44 dp circles (the same spacing the camera's
 * corner-control row uses), less the 2 dp each 48 dp touch box adds around its circle.
 */
private val WORDMARK_BAR_ITEM_SPACING = 8.dp

/**
 * Home's bar: the root pages' wordmark bar ([WordmarkNavigationBar]), plus the leading Turnip/Spinach toggle (when
 * [showsModeToggle] is true) and the trailing filter and settings controls — filter then gear, as two separate glass
 * circles. Where the root draws the trailing controls outside the pages ([LocalRootTopControlsOutsidePages]: the
 * vertical bar, or beside the status corner), the bar leaves those out while keeping the leading mode toggle.
 */
@Composable
fun HomeNavigationBar(
    viewModel: VideoLibraryViewModel,
    showSettings: () -> Unit,
    isScrolled: Boolean,
    modifier: Modifier = Modifier,
    showsModeToggle: Boolean = false,
    content: @Composable () -> Unit,
) {
    val controlsOutsidePages = LocalRootTopControlsOutsidePages.current
    WordmarkNavigationBar(
        isScrolled = isScrolled,
        modifier = modifier,
        leadingControls = if (showsModeToggle) {
            {
                GalleryModeToggleButton(
                    mode = viewModel.galleryMode,
                    onToggle = viewModel::toggleGalleryMode,
                )
            }
        } else {
            null
        },
        trailingControls = if (controlsOutsidePages) {
            null
        } else {
            {
                GalleryFilterButton(viewModel = viewModel, placement = GalleryFilterButton.Placement.toolbar)
                SettingsToolbarButton(action = showSettings)
            }
        },
        content = content,
    )
}
