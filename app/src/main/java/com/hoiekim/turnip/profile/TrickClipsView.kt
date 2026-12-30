package com.hoiekim.turnip.profile

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.CallMerge
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Eco
import androidx.compose.material.icons.filled.People
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Circle
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.hoiekim.turnip.app.ProfileScreenShape
import com.hoiekim.turnip.app.StatusCornerRow
import com.hoiekim.turnip.app.VerticalBarSlotControls
import com.hoiekim.turnip.contribution.TrickVocabulary
import com.hoiekim.turnip.contribution.VocabularyStore
import com.hoiekim.turnip.designsystem.ErrorAlert
import com.hoiekim.turnip.designsystem.FullScreenCover
import com.hoiekim.turnip.designsystem.GalleryGrid
import com.hoiekim.turnip.designsystem.GlassNoticeView
import com.hoiekim.turnip.designsystem.ScrimIconButton
import com.hoiekim.turnip.designsystem.ScrimTextButton
import com.hoiekim.turnip.designsystem.SurfaceMaterial
import com.hoiekim.turnip.designsystem.TurnipTheme
import com.hoiekim.turnip.designsystem.surfaceMaterial
import com.hoiekim.turnip.designsystem.weight
import com.hoiekim.turnip.home.PhotoVideoResolver
import com.hoiekim.turnip.home.VideoLibraryViewModel
import com.hoiekim.turnip.spinach.SpinachGreen
import com.hoiekim.turnip.spinach.SpinachResolutionProgress
import com.hoiekim.turnip.spinach.SpinachSelectionBar
import com.hoiekim.turnip.spinach.SpinachSession
import com.hoiekim.turnip.spinach.SpinachView
import com.hoiekim.turnip.trickdetection.ClipDurationFormatter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.ZoneId
import java.util.UUID

private enum class TrickClipsSelectionMode {
    none,
    delete,
    spinach,
}

/**
 * A gallery row's clips (`docs/PROFILE_DESIGN.md` §7): a grid of the gallery's tiles, newest first, under the filter
 * the gallery had when it opened and the row's day and trick, with as many columns as Home's grid fits across the
 * same width ([GalleryGrid]). A tile opens the Clip view, which swipes through the grid's clips.
 *
 * "Select" turns the grid into a selection, as the gallery app does: a tile tap marks or unmarks it, the back button
 * stands down until "Cancel", and a bar along the bottom removes the marked clips from the Profile together, asking
 * first whether their videos leave the gallery too. System Back while selecting is "Cancel".
 *
 * The Spinach leaf button enters Spinach multi-clip selection mode so clips from this category can be patched directly
 * into a montage video.
 *
 * "Same Trick As…" ([TrickSynonymSheet]), on a row of one trick, marks it as one with another; the screen then shows
 * the two together, under the name the user kept.
 *
 * [open] pushes the Clip view for a tile, with the grid's clips in its order for the view to swipe through. [close]
 * pops back, also once removing has left the grid no clip. [shape] is the phone's shape ([ProfileScreenShape]): with
 * a vertical bar the top controls go down it instead, and with the status UI's corner block the bar's items go in a
 * row under the bar beside it.
 */
@Composable
fun TrickClipsView(
    scope: TrickGallery.Scope,
    library: ClipLibrary,
    vocabulary: VocabularyStore,
    videoLibrary: VideoLibraryViewModel,
    open: (clip: UUID, among: List<UUID>) -> Unit,
    close: () -> Unit,
    shape: ProfileScreenShape,
    modifier: Modifier = Modifier,
) {
    var selectionMode by rememberSaveable { mutableStateOf(TrickClipsSelectionMode.none) }
    var selection by remember { mutableStateOf(emptySet<UUID>()) }
    var spinachSelection by remember { mutableStateOf(emptyList<UUID>()) }
    var spinachResolution by remember { mutableStateOf<SpinachResolutionProgress?>(null) }
    var spinachResolveJob by remember { mutableStateOf<Job?>(null) }
    var spinachSession by remember { mutableStateOf<SpinachSession?>(null) }
    var spinachFailure by remember { mutableStateOf<String?>(null) }
    var showsSpinachSavedNotice by remember { mutableStateOf(false) }
    var removalPrompt by remember { mutableStateOf<LibraryClipRemovalPrompt?>(null) }
    var removalFailure by remember { mutableStateOf<String?>(null) }
    // The trick "Same Trick As…" is open for: setting it presents the sheet, which is handed it. Held while the sheet
    // is up, as a merge or a separate made in it changes `row` under it.
    var synonymSheetTrick by remember { mutableStateOf<Trick?>(null) }
    // The trick this one was merged into on this screen, which it shows from then on.
    var mergedKey by rememberSaveable { mutableStateOf<String?>(null) }
    val verticalBar = shape.verticalBar
    val statusCorner = shape.statusCorner
    val coroutineScope = rememberCoroutineScope()
    val isSelecting = selectionMode != TrickClipsSelectionMode.none

    val currentScope = scope.copy(trickKey = mergedKey ?: scope.trickKey)

    // Read from the library each time, so a clip renamed or deleted on the Clip view leaves this grid when it comes
    // back.
    fun row(): TrickGallery.Row? =
        TrickGallery.row(currentScope, library.clips, vocabulary.current, ZoneId.systemDefault())

    val row = row()
    val rowTitle = TrickClipsView.rowTitle(row, currentScope)
    val selectedClips = TrickClipsView.selectedClips(row, selection)
    val selectedSpinachClips = TrickClipsView.selectedSpinachClips(row, spinachSelection)
    val title = when (selectionMode) {
        TrickClipsSelectionMode.none -> rowTitle
        TrickClipsSelectionMode.delete -> TrickClipsView.title(true, selectedClips.size, rowTitle)
        TrickClipsSelectionMode.spinach -> TrickClipsView.spinachTitle(selectedSpinachClips.size)
    }

    fun showSynonyms() {
        synonymSheetTrick = row()?.trick
    }

    // A separate that leaves the merged trick with none of the user's clips undoes the merge made here: the grid goes
    // back to the trick it opened on, and the sheet, about the other, closes.
    fun afterSeparating() {
        if (mergedKey == null || row() != null) return
        mergedKey = null
        synonymSheetTrick = null
    }

    fun cancelSpinachResolution() {
        spinachResolveJob?.cancel()
        spinachResolveJob = null
        spinachResolution = null
    }

    fun startSpinachSelecting() {
        selectionMode = TrickClipsSelectionMode.spinach
        selection = emptySet()
        spinachSelection = emptyList()
    }

    fun toggleSelecting() {
        if (isSelecting) {
            cancelSpinachResolution()
            selectionMode = TrickClipsSelectionMode.none
            selection = emptySet()
            spinachSelection = emptyList()
        } else {
            selectionMode = TrickClipsSelectionMode.delete
            selection = emptySet()
        }
    }

    fun startSpinachPatch() {
        val identifiers = selectedSpinachClips.map { it.exportAssetID }
        if (identifiers.size < 2 || spinachResolution != null) return
        spinachFailure = null
        spinachResolution = SpinachResolutionProgress(currentIndex = 0, totalCount = identifiers.size)
        spinachResolveJob = coroutineScope.launch {
            try {
                val resolved = videoLibrary.resolveSpinachClips(identifiers) { progress ->
                    spinachResolution = progress
                }
                if (!isActive) {
                    for (source in resolved) PhotoVideoResolver.deleteTemporaryExport(source.asset.url)
                    return@launch
                }
                if (resolved.size < 2) {
                    for (source in resolved) PhotoVideoResolver.deleteTemporaryExport(source.asset.url)
                    spinachFailure = "Select at least two available videos to patch together."
                    return@launch
                }
                spinachSession = SpinachSession(sources = resolved)
            } catch (_: CancellationException) {
                // Cancelled by user.
            } catch (error: Exception) {
                spinachFailure = error.localizedMessage ?: error.toString()
            } finally {
                spinachResolution = null
                spinachResolveJob = null
            }
        }
    }

    fun dismissSpinachSession(clearSelection: Boolean = false) {
        spinachSession?.sources?.forEach { source ->
            PhotoVideoResolver.deleteTemporaryExport(source.asset.url)
        }
        spinachSession = null
        if (clearSelection) {
            spinachSelection = emptyList()
            selectionMode = TrickClipsSelectionMode.none
            showsSpinachSavedNotice = true
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            cancelSpinachResolution()
            spinachSession?.sources?.forEach { source ->
                PhotoVideoResolver.deleteTemporaryExport(source.asset.url)
            }
        }
    }

    // Removes the clips that were marked when Delete was tapped, after their videos when those go too. Videos the
    // gallery didn't delete — the user declined its confirmation — keep every clip as well, and the selection. With no
    // clip left in the grid the screen goes back; otherwise the grid leaves selecting.
    fun remove(removed: List<LibraryClip>, alsoFromPhotos: Boolean) {
        coroutineScope.launch {
            try {
                if (!LibraryClipRemoval(library).remove(removed, alsoFromPhotos)) return@launch
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                removalFailure = error.localizedMessage ?: error.toString()
                return@launch
            }
            selectionMode = TrickClipsSelectionMode.none
            selection = emptySet()
            if (row() == null) close()
        }
    }

    BackHandler {
        // "Cancel" is the way out of a selection, as the back chevron stands down while selecting.
        if (isSelecting) toggleSelecting() else close()
    }

    val spinachButton: @Composable () -> Unit = {
        ScrimIconButton(
            systemImage = Icons.Filled.Eco,
            accessibilityLabel = "Spinach",
            tint = SpinachGreen,
            modifier = Modifier.testTag("trick-clips-spinach"),
            action = ::startSpinachSelecting,
        )
    }
    val sameAsButton: @Composable () -> Unit = {
        ScrimIconButton(
            systemImage = Icons.AutoMirrored.Filled.CallMerge,
            accessibilityLabel = "Same Trick As…",
            modifier = Modifier.testTag("trick-clips-same-as"),
            action = ::showSynonyms,
        )
    }
    val backButton: @Composable () -> Unit = {
        ProfileBackButton(accessibilityLabel = "Back to Profile", testTag = "trick-clips-back", action = close)
    }
    VerticalBarSlotControls(
        slot = shape.controls,
        key = TrickClipsView.VerticalBarState(
            isSelecting = isSelecting,
            hasClips = row != null,
            hasTrick = row?.trick != null,
        ),
    ) { state ->
        // The back button stands down while selecting here too.
        if (!state.isSelecting) backButton()
        if (state.hasClips && !state.isSelecting) spinachButton()
        if (state.hasTrick && !state.isSelecting) sameAsButton()
        if (state.hasClips) {
            // Glyphs here, as the column is too narrow for the bar's words at larger text.
            ScrimIconButton(
                systemImage = if (state.isSelecting) Icons.Filled.Close else Icons.Outlined.CheckCircle,
                accessibilityLabel = if (state.isSelecting) "Cancel" else "Select",
                modifier = Modifier.testTag("trick-clips-select"),
                action = ::toggleSelecting,
            )
        }
    }

    val navigationBarBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color.Black)
            .testTag("trick-clips"),
    ) {
        Column(Modifier.fillMaxSize()) {
            ProfileScreenBar(
                title = title,
                // Hidden while selecting, as the gallery app hides it: "Cancel" is the way out of a selection.
                navigationIcon = { if (verticalBar == null && !isSelecting) backButton() },
                actions = {
                    if (verticalBar == null && statusCorner == null && row != null) {
                        if (!isSelecting) spinachButton()
                        if (!isSelecting && row.trick != null) sameAsButton()
                        ScrimTextButton(
                            title = if (isSelecting) "Cancel" else "Select",
                            modifier = Modifier
                                .padding(start = 12.dp)
                                .testTag("trick-clips-select"),
                            action = ::toggleSelecting,
                        )
                    }
                },
            )
            Box(
                Modifier
                    .weight(1f)
                    .fillMaxWidth(),
            ) {
                StatusCornerRow(
                    corner = if (row == null) null else statusCorner,
                    controls = {
                        if (!isSelecting) spinachButton()
                        if (!isSelecting && row?.trick != null) sameAsButton()
                        ScrimTextButton(
                            title = if (isSelecting) "Cancel" else "Select",
                            modifier = Modifier.testTag("trick-clips-select"),
                            action = ::toggleSelecting,
                        )
                    },
                ) {
                    if (row != null) {
                        ClipGrid(
                            row = row,
                            rowTitle = rowTitle,
                            selectionMode = selectionMode,
                            deleteSelection = selection,
                            spinachSelection = selectedSpinachClips.map { it.id },
                            isBusy = spinachResolution != null,
                            // One tile whichever the mode, so a tile keeps its identity, and its loaded still, as the
                            // grid goes in and out of selecting.
                            tap = { clip ->
                                when (selectionMode) {
                                    TrickClipsSelectionMode.none -> open(clip.id, row.clips.map { it.id })
                                    TrickClipsSelectionMode.delete -> {
                                        selection = if (clip.id in selection) {
                                            selection - clip.id
                                        } else {
                                            selection + clip.id
                                        }
                                    }
                                    TrickClipsSelectionMode.spinach -> {
                                        if (spinachResolution == null) {
                                            spinachSelection = if (clip.id in spinachSelection) {
                                                spinachSelection - clip.id
                                            } else {
                                                spinachSelection + clip.id
                                            }
                                        }
                                    }
                                }
                            },
                            clearsNavigationBar = !isSelecting,
                        )
                    } else {
                        Text(
                            if (currentScope.trickKey == null) "No clips." else "No clips of this trick.",
                            style = TurnipTheme.typography.subheadline,
                            color = TurnipTheme.colors.secondary,
                            modifier = Modifier.align(Alignment.Center),
                        )
                    }
                }
                GlassNoticeView(
                    message = "Saved to Gallery",
                    isPresented = showsSpinachSavedNotice,
                    onIsPresentedChange = { showsSpinachSavedNotice = it },
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(top = 12.dp)
                        .testTag("spinach-saved-notice"),
                )
            }
            when (selectionMode) {
                TrickClipsSelectionMode.none -> Unit
                TrickClipsSelectionMode.delete -> RemovalBar(count = selectedClips.size) {
                    removalPrompt = LibraryClipRemovalPrompt(clips = selectedClips)
                }
                TrickClipsSelectionMode.spinach -> SpinachSelectionBar(
                    selectedCount = selectedSpinachClips.size,
                    canPatch = selectedSpinachClips.size >= 2 && spinachResolution == null,
                    resolution = spinachResolution,
                    bottomInset = navigationBarBottom,
                    onClear = {
                        cancelSpinachResolution()
                        spinachSelection = emptyList()
                    },
                    onPatch = ::startSpinachPatch,
                    onCancelResolution = ::cancelSpinachResolution,
                )
            }
        }
    }

    LibraryClipRemovalDialog(prompt = removalPrompt, onPromptChange = { removalPrompt = it }, remove = ::remove)
    synonymSheetTrick?.let { trick ->
        ModalBottomSheet(
            onDismissRequest = { synonymSheetTrick = null },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = TurnipTheme.colors.secondarySystemBackground,
        ) {
            TrickSynonymSheet(
                trick = trick,
                ownTricks = TrickClipsView.ownTricks(library.clips, vocabulary.current),
                vocabulary = vocabulary,
                merged = { mergedKey = it.key },
                onDismiss = { synonymSheetTrick = null },
                separated = ::afterSeparating,
            )
        }
    }
    spinachSession?.let { session ->
        key(session.id) {
            FullScreenCover {
                SpinachView(
                    session = session,
                    libraryViewModel = videoLibrary,
                    initialThumbnails = emptyMap(),
                    onDismiss = { saved ->
                        dismissSpinachSession(clearSelection = saved)
                    },
                )
            }
        }
    }
    ErrorAlert(
        title = "Couldn't delete the videos",
        message = removalFailure,
        onMessageChange = { removalFailure = it },
    )
    ErrorAlert(
        title = "Couldn't open Spinach",
        message = spinachFailure,
        onMessageChange = { spinachFailure = it },
    )
}

/** [TrickClipsView]'s statics: what its bar says and what its selection holds. */
object TrickClipsView {
    /** What the vertical bar's controls show. */
    data class VerticalBarState(
        val isSelecting: Boolean,
        val hasClips: Boolean,
        /** Whether the grid is one trick's, which "Same Trick As…" needs. */
        val hasTrick: Boolean,
    )

    /**
     * The grid's trick and day, "Gainer · 1 Dec 2026". The trick's own spelling once the grid has a clip of it; its
     * key otherwise.
     */
    fun rowTitle(row: TrickGallery.Row?, scope: TrickGallery.Scope): String {
        val trick = row?.trick ?: scope.trickKey?.let { Trick(key = it, name = it) }
        return ProfileAccessibility.galleryTitle(trick = trick, day = scope.day)
    }

    /** The marked clips still in the grid: one renamed away or deleted meanwhile drops out. */
    fun selectedClips(row: TrickGallery.Row?, selection: Set<UUID>): List<LibraryClip> =
        row?.clips?.filter { it.id in selection }.orEmpty()

    /** The Spinach-selected clips still in the grid, preserving tap order. */
    fun selectedSpinachClips(row: TrickGallery.Row?, orderedIDs: List<UUID>): List<LibraryClip> {
        val byID = row?.clips?.associateBy { it.id } ?: return emptyList()
        return orderedIDs.mapNotNull { byID[it] }
    }

    /** The bar's title: the row's, or while selecting how many clips are marked. */
    fun title(isSelecting: Boolean, selectedCount: Int, rowTitle: String): String = when {
        !isSelecting -> rowTitle
        selectedCount == 0 -> "Select Clips"
        else -> "$selectedCount Selected"
    }

    /** The bar's title while selecting clips for Spinach patching. */
    fun spinachTitle(selectedCount: Int): String = if (selectedCount == 0) "Spinach" else "$selectedCount Selected"

    /** The removal bar's button: "Delete 3 clips", or "Delete" with none marked. */
    fun deleteTitle(count: Int): String =
        if (count == 0) "Delete" else "Delete ${ProfileAccessibility.clipCount(count)}"

    /** Every trick the user's clips resolve to, under either filter, the gallery's order. */
    fun ownTricks(clips: List<LibraryClip>, vocabulary: TrickVocabulary): List<Trick> {
        val seen = HashSet<String>()
        return TrickGallery.Filter.entries
            .flatMap { TrickGallery.groups(clips, it, vocabulary) }
            .map { it.trick }
            .filter { seen.add(it.key) }
    }
}

/** The row's clips as square tiles, as many columns as fit its width. */
@Composable
private fun ClipGrid(
    row: TrickGallery.Row,
    rowTitle: String,
    selectionMode: TrickClipsSelectionMode,
    deleteSelection: Set<UUID>,
    spinachSelection: List<UUID>,
    isBusy: Boolean,
    tap: (LibraryClip) -> Unit,
    clearsNavigationBar: Boolean,
) {
    BoxWithConstraints(
        Modifier
            .fillMaxSize()
            .semantics {
                contentDescription = ProfileAccessibility.galleryRowLabel(title = rowTitle, count = row.clips.size)
                isTraversalGroup = true
            },
    ) {
        val spacing = GalleryGrid.spacing.dp
        LazyVerticalGrid(
            columns = GalleryGrid.columns(maxWidth.value.toDouble()),
            modifier = Modifier.fillMaxSize(),
            horizontalArrangement = Arrangement.spacedBy(spacing),
            verticalArrangement = Arrangement.spacedBy(spacing),
        ) {
            if (selectionMode == TrickClipsSelectionMode.spinach && spinachSelection.isEmpty()) {
                item(key = "spinach-hint", span = { GridItemSpan(maxLineSpan) }, contentType = "hint") {
                    Text(
                        text = "Select clips to patch together",
                        style = TurnipTheme.typography.footnote,
                        color = TurnipTheme.colors.secondary,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 4.dp)
                            .testTag("trick-clips-spinach-hint"),
                    )
                }
            }
            items(row.clips, key = { it.id }) { clip ->
                val isDeleteSelected = clip.id in deleteSelection
                val spinachOrder = spinachSelection.indexOf(clip.id).takeIf { it >= 0 }?.plus(1)
                val deleteFlag = if (selectionMode == TrickClipsSelectionMode.delete) isDeleteSelected else null
                val showsSpinach = selectionMode == TrickClipsSelectionMode.spinach
                val clickHint = if (showsSpinach) {
                    if (spinachOrder != null) {
                        "Removes the clip from Spinach selection"
                    } else {
                        "Adds the clip to Spinach selection"
                    }
                } else {
                    LibraryClipTile.hint(deleteFlag)
                }
                LibraryClipTile(
                    clip = clip,
                    selection = deleteFlag,
                    showsSpinachBadge = showsSpinach,
                    spinachOrder = if (showsSpinach) spinachOrder else null,
                    modifier = Modifier.clickable(
                        enabled = !isBusy,
                        role = Role.Button,
                        onClickLabel = clickHint,
                    ) { tap(clip) },
                )
            }
            if (clearsNavigationBar) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    Box(Modifier.windowInsetsPadding(WindowInsets.navigationBars))
                }
            }
        }
    }
}

/** The bar along the bottom while selecting: removes the marked clips together. */
@Composable
private fun RemovalBar(count: Int, delete: () -> Unit) {
    Box(
        Modifier
            .fillMaxWidth()
            .surfaceMaterial(SurfaceMaterial.thin)
            .windowInsetsPadding(WindowInsets.navigationBars)
            .padding(16.dp),
    ) {
        FilledTonalButton(
            onClick = delete,
            enabled = count > 0,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("trick-clips-delete"),
            shape = RoundedCornerShape(12.dp),
            colors = ButtonDefaults.filledTonalButtonColors(
                containerColor = TurnipTheme.colors.red.copy(alpha = 0.15f),
                contentColor = TurnipTheme.colors.red,
                disabledContainerColor = TurnipTheme.colors.systemFill,
                disabledContentColor = TurnipTheme.colors.tertiary,
            ),
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    Icons.Outlined.Delete,
                    contentDescription = null,
                    modifier = Modifier.size(glyph(TurnipTheme.typography.body)),
                )
                Text(
                    TrickClipsView.deleteTitle(count),
                    style = TurnipTheme.typography.body.weight(FontWeight.SemiBold),
                    modifier = Modifier.padding(vertical = 6.dp),
                )
            }
        }
    }
}

/**
 * A gallery tile: the clip's still, its length over a scrim, and a mark on a clip of someone else. While its grid is
 * selecting, a check circle in the bottom corner says whether it's marked; in Spinach mode a green numbered badge
 * marks the tap order for patching.
 *
 * [selection] is whether the tile is marked, while its grid is selecting for deletion; null otherwise. The tile is
 * what its button shows: the caller makes it tappable, with [LibraryClipTile.hint] as what a tap does.
 */
@Composable
fun LibraryClipTile(
    clip: LibraryClip,
    selection: Boolean?,
    modifier: Modifier = Modifier,
    showsSpinachBadge: Boolean = false,
    spinachOrder: Int? = null,
) {
    var isInPhotos by remember { mutableStateOf(true) }
    LaunchedEffect(clip.exportAssetID) {
        isInPhotos = withContext(Dispatchers.IO) { LibraryClipMedia.asset(clip) != null }
    }
    val date = ProfileAccessibility.galleryDay(clip.recordedAt.atZone(ZoneId.systemDefault()).toLocalDate())
    Box(
        modifier = modifier
            .fillMaxWidth()
            .aspectRatio(1f)
            .clipToBounds()
            .testTag("library-clip-tile")
            .clearAndSetSemantics {
                contentDescription = ProfileAccessibility.tileLabel(
                    clip,
                    spokenDuration = ClipDurationFormatter.accessibilityString(clip.duration),
                    date = date,
                    isInPhotos = isInPhotos,
                )
                if (selection == true || spinachOrder != null) selected = true
            },
    ) {
        LibraryClipThumbnail(clip = clip, modifier = Modifier.fillMaxSize())
        if (selection == true) {
            Box(
                Modifier
                    .fillMaxSize()
                    .background(Color.White.copy(alpha = 0.25f)),
            )
        }
        if (spinachOrder != null) {
            Box(
                Modifier
                    .fillMaxSize()
                    .border(3.dp, SpinachGreen),
            )
        }
        Text(
            ClipDurationFormatter.string(clip.duration),
            style = TurnipTheme.typography.caption2.weight(FontWeight.SemiBold),
            color = Color.White,
            modifier = Modifier
                .align(Alignment.BottomStart)
                .padding(6.dp)
                .background(Color.Black.copy(alpha = 0.55f), CircleShape)
                .padding(horizontal = 6.dp, vertical = 3.dp),
        )
        if (!clip.isMe && !showsSpinachBadge) {
            Icon(
                Icons.Filled.People,
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(6.dp)
                    .background(Color.Black.copy(alpha = 0.55f), CircleShape)
                    .padding(5.dp)
                    .size(glyph(TurnipTheme.typography.caption2)),
            )
        }
        if (showsSpinachBadge) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(6.dp)
                    .size(24.dp)
                    .background(
                        if (spinachOrder != null) SpinachGreen else Color.Black.copy(alpha = 0.42f),
                        CircleShape,
                    )
                    .then(
                        if (spinachOrder == null) {
                            Modifier.border(1.5.dp, Color.White.copy(alpha = 0.85f), CircleShape)
                        } else {
                            Modifier
                        },
                    ),
                contentAlignment = Alignment.Center,
            ) {
                if (spinachOrder != null) {
                    Text(
                        text = "$spinachOrder",
                        style = TurnipTheme.typography.caption.weight(FontWeight.Bold)
                            .copy(fontFeatureSettings = "tnum"),
                        color = Color.Black,
                    )
                }
            }
        }
        if (selection != null) {
            Box(
                Modifier
                    .align(Alignment.BottomEnd)
                    .padding(6.dp),
                contentAlignment = Alignment.Center,
            ) {
                val side = glyph(TurnipTheme.typography.title3)
                if (selection) {
                    Box(
                        Modifier
                            .size(side * 0.8f)
                            .background(Color.White, CircleShape),
                    )
                    Icon(
                        Icons.Filled.CheckCircle,
                        contentDescription = null,
                        tint = TurnipTheme.colors.accent,
                        modifier = Modifier.size(side),
                    )
                } else {
                    Box(
                        Modifier
                            .size(side * 0.85f)
                            .background(Color.Black.copy(alpha = 0.3f), CircleShape),
                    )
                    Icon(
                        Icons.Outlined.Circle,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(side),
                    )
                }
            }
        }
    }
}

/** [LibraryClipTile]'s statics. */
object LibraryClipTile {
    /** What a tap on the tile does, as TalkBack offers it: open the clip, or mark it while selecting. */
    fun hint(selection: Boolean?): String = if (selection == null) "Opens the clip" else "Marks the clip for deleting"
}
