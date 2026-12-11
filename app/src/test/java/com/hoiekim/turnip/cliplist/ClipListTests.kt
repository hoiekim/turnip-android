package com.hoiekim.turnip.cliplist

import android.graphics.Bitmap
import com.hoiekim.turnip.clipeditor.ClipEditorResult
import com.hoiekim.turnip.clipeditor.ClipEditorViewModel
import com.hoiekim.turnip.clipeditor.CropAdjustment
import com.hoiekim.turnip.clipeditor.FollowCrop
import com.hoiekim.turnip.clipeditor.FollowFraming
import com.hoiekim.turnip.clipeditor.FollowKeyframe
import com.hoiekim.turnip.clipeditor.uniform
import com.hoiekim.turnip.designsystem.AccessibilityAnnouncing
import com.hoiekim.turnip.foundation.CGAffineTransform
import com.hoiekim.turnip.foundation.CGFloat
import com.hoiekim.turnip.foundation.CGPoint
import com.hoiekim.turnip.foundation.CGSize
import com.hoiekim.turnip.foundation.CMTime
import com.hoiekim.turnip.foundation.TimeInterval
import com.hoiekim.turnip.foundation.uuidString
import com.hoiekim.turnip.pose.PoseFixture
import com.hoiekim.turnip.pose.PoseFrameResult
import com.hoiekim.turnip.pose.PoseTrack
import com.hoiekim.turnip.profile.LibrarySave
import com.hoiekim.turnip.settings.TurnipSettings
import com.hoiekim.turnip.trickdetection.ClipExportTransform
import com.hoiekim.turnip.trickdetection.NormalizedRect
import com.hoiekim.turnip.trickdetection.TrickWindow
import com.hoiekim.turnip.trickmodel.ModelProposal
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.net.URI
import java.util.UUID
import kotlin.math.PI

/** Collects what the view model handed to TalkBack, in order — the order is the assertion. */
private class SpokenAnnouncements {
    val messages = mutableListOf<String>()
}

/**
 * What `TestVideoWriter`'s video reads as through [ClipAssetReader] — its duration and an upright track at 30 fps
 * whose exact frame spacing can't be read, as `MediaClipAssetReader` reports every track — for the cases whose
 * Swift originals write a real video only so the asset has a duration and a track. No frame decodes: the poster
 * cases render real bitmaps and are in androidTest.
 */
private class TestVideo(
    private val seconds: TimeInterval,
    private val width: CGFloat,
    private val height: CGFloat,
) : ClipAssetReader {
    override suspend fun duration(asset: URI): TimeInterval = seconds

    override suspend fun videoTrack(asset: URI): ClipVideoTrack = ClipVideoTrack(
        naturalSize = CGSize(width, height),
        preferredTransform = CGAffineTransform.identity,
        nominalFrameRate = 30f,
        minFrameDuration = CMTime.invalid,
    )

    override suspend fun frame(asset: URI, time: TimeInterval, tolerance: TimeInterval, maxPixelSize: CGSize): Bitmap? =
        null
}

/**
 * The list and save logic of Clip List. Cases that decode a real video's frames, render a bitmap or read a real file's
 * tracks are in androidTest (`ClipListTests` there); cases that write a real video only for its duration and track
 * read a [TestVideo] here instead.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ClipListTests {
    private val window = TrickWindow(startTime = 2.0, endTime = 5.0)
    private val fullFrame = NormalizedRect(minX = 0f, maxX = 1f, minY = 0f, maxY = 1f)

    @Before
    fun setUp() {
        Dispatchers.setMain(StandardTestDispatcher())
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun makeItem(): ClipListItem = ClipListItem(window = window, cropRect = fullFrame)

    /**
     * The asset resolves to nothing — these tests never decode, they only exercise the list and save logic — and so
     * does the reader over it.
     */
    private fun dummyAsset(): URI = File("/dev/null").toURI()

    /**
     * Builds a view model whose `items[0]` is always the injected original item — the invariant the
     * [ClipListViewModel] constructor enforces — followed by `items`. `settingsProvider` defaults to a plain,
     * deterministic `TurnipSettings()` rather than the production default (`TurnipSettingsStore.shared.current`), so
     * these tests never touch the real `KeyValueStore.standard`-backed singleton or its state from other tests.
     */
    private fun makeViewModel(
        items: List<ClipListItem>,
        poseFrames: List<PoseFrameResult> = emptyList(),
        people: List<PoseTrack> = emptyList(),
        asset: URI? = null,
        assetIdentifier: String = "asset-1",
        duration: TimeInterval = 30.0,
        assetReader: ClipAssetReader = UnreadableClipAsset,
        exportClip: ExportOneClip = { _, _, _, _ -> File("/tmp/fake.mp4") },
        saveToPhotos: SaveOneClipToPhotos = { url, _ -> url.name },
        recordSaved: RecordSavedClips = { emptyList() },
        settingsProvider: () -> TurnipSettings = { TurnipSettings() },
        announce: AccessibilityAnnouncing = { },
        announceAfterScreenChange: AccessibilityAnnouncing? = null,
    ): ClipListViewModel = ClipListViewModel(
        items = items,
        poseFrames = poseFrames,
        people = people,
        asset = asset ?: dummyAsset(),
        assetIdentifier = assetIdentifier,
        duration = duration,
        assetReader = assetReader,
        exportClip = exportClip,
        saveToPhotos = saveToPhotos,
        recordSaved = recordSaved,
        makeDirectory = {
            File(System.getProperty("java.io.tmpdir"), "turnip-test-${UUID.randomUUID().uuidString}")
        },
        settingsProvider = settingsProvider,
        announce = announce,
        announceAfterScreenChange = announceAfterScreenChange ?: announce,
    )

    // ClipListItem

    /**
     * Two tiles across any phone held upright and more across a wider screen, each a whole number of points, and the
     * row always fits inside the grid's insets.
     */
    @Test
    fun gridLaysTwoTilesAcrossAnIPhoneAndMoreAcrossAWiderScreen() {
        assertEquals(2, ClipListLayout.columnCount(320.0))
        assertEquals(2, ClipListLayout.columnCount(393.0))
        assertEquals(2, ClipListLayout.columnCount(440.0))
        assertEquals(4, ClipListLayout.columnCount(744.0))
        assertEquals(174.0, ClipListLayout.tileSide(393.0, columns = 2), 0.0)
        assertEquals(169.0, ClipListLayout.tileSide(744.0, columns = 4), 0.0)
        for (width in listOf<CGFloat>(320.0, 375.0, 393.0, 440.0, 744.0, 1024.0)) {
            val columns = ClipListLayout.columnCount(width)
            val row = columns * ClipListLayout.tileSide(width, columns) + (columns - 1) * ClipListLayout.spacing
            assertTrue("$width pt", row <= width - 2 * ClipListLayout.inset)
        }
    }

    @Test
    fun newItemsStartUnsaved() {
        assertFalse(makeItem().isSaved)
    }

    @Test
    fun durationLabelShowsOneDecimalSecond() {
        assertEquals("3.0s", makeItem().durationLabel)
    }

    @Test
    fun durationLabelRoundsToOneDecimal() {
        val item = ClipListItem(window = TrickWindow(startTime = 1.0, endTime = 3.35), cropRect = fullFrame)
        assertEquals("2.4s", item.durationLabel)
    }

    // ClipListViewModel: the original item

    @Test
    fun originalItemIsAlwaysFirst() {
        val viewModel = makeViewModel(items = listOf(makeItem(), makeItem()), duration = 12.0)

        assertEquals(3, viewModel.items.size)
        assertTrue(viewModel.items[0].isOriginal)
        assertFalse(viewModel.items[1].isOriginal)
        assertFalse(viewModel.items[2].isOriginal)
    }

    @Test
    fun originalItemSpansTheFullDuration() {
        val viewModel = makeViewModel(items = emptyList(), duration = 12.0)

        assertEquals(TrickWindow(startTime = 0.0, endTime = 12.0), viewModel.items[0].window)
        assertEquals(fullFrame, viewModel.items[0].cropRect)
    }

    @Test
    fun deleteNeverRemovesTheOriginalItem() {
        val viewModel = makeViewModel(items = emptyList())
        val originalId = viewModel.items[0].id

        viewModel.delete(originalId)

        assertEquals(1, viewModel.items.size)
        assertTrue(viewModel.items[0].isOriginal)
    }

    // Editor destination

    @Test
    fun applyEditorResultReplacesTheMatchingItem() {
        val target = makeItem()
        val other = makeItem()
        val viewModel = makeViewModel(items = listOf(other, target))

        val result = ClipEditorResult(
            window = TrickWindow(startTime = 1.0, endTime = 4.0),
            cropRect = NormalizedRect(minX = 0.1f, maxX = 0.9f, minY = 0.1f, maxY = 0.9f),
            followCrop = FollowCrop.uniform(
                scale = 1.5,
                rotationRadians = 0.0,
                keyframes = listOf(FollowKeyframe(time = 2.0, center = CGPoint(10.0, 10.0), autoCenter = null)),
                restingCenter = CGPoint(10.0, 10.0),
                isAutoFollow = false,
            ),
        )
        viewModel.applyEditorResult(result, target.id)

        // The editor's commit lands on the tapped item — window, crop rect, and follow crop — and leaves the rest of
        // the list alone.
        val updated = viewModel.items[2]
        assertEquals(target.id, updated.id)
        assertEquals(result.window, updated.window)
        assertEquals(result.cropRect, updated.cropRect)
        assertEquals(result.followCrop, updated.followCrop)
        assertEquals(other, viewModel.items[1])
    }

    @Test
    fun applyEditorResultIgnoresUnknownIds() {
        val item = makeItem()
        val viewModel = makeViewModel(items = listOf(item))

        viewModel.applyEditorResult(
            ClipEditorResult(window = TrickWindow(startTime = 1.0, endTime = 4.0), cropRect = fullFrame),
            makeItem().id,
        )

        assertEquals(item, viewModel.items[1])
    }

    /**
     * A retrimmed clip is no longer detection's window, but it is still the clip the model proposed: its provenance
     * stays, and goes with it into the library.
     */
    @Test
    fun aRetrimmedClipKeepsItsProposal() = runTest {
        val proposal = ModelProposal(
            modelVersion = "trick-v1.3",
            suggestedNames = listOf("cork"),
            suggestionsWithheld = false,
        )
        val saves = mutableListOf<LibrarySave>()
        val viewModel = makeViewModel(
            items = listOf(
                ClipListItem(
                    window = window,
                    cropRect = fullFrame,
                    names = proposal.prefilledNames,
                    isAutoDetected = true,
                    proposal = proposal,
                ),
            ),
            recordSaved = {
                saves.add(it)
                emptyList()
            },
        )

        viewModel.applyEditorResult(
            ClipEditorResult(window = TrickWindow(startTime = 1.0, endTime = 4.0), cropRect = fullFrame),
            viewModel.items[1].id,
        )
        assertFalse(viewModel.items[1].isAutoDetected)
        assertEquals(proposal, viewModel.items[1].proposal)

        viewModel.save()
        assertEquals(listOf(proposal), saves.firstOrNull()?.clips?.map { it.proposal })
    }

    /**
     * A clip the user retrimmed or recropped is not the clip that landed in the gallery, so the editor's commit has to
     * put it back in Save Clips' queue. Without this, an edit made after a partial failure would be silently dropped on
     * the retry: the tile would show the new geometry while the library kept only the pre-edit video.
     */
    @Test
    fun applyEditorResultClearsTheSavedFlag() = runTest {
        val viewModel = makeViewModel(items = listOf(makeItem()))
        val result = viewModel.save()
        assertTrue(result)
        assertTrue(viewModel.items[1].isSaved)

        viewModel.applyEditorResult(
            ClipEditorResult(window = TrickWindow(startTime = 1.0, endTime = 4.0), cropRect = fullFrame),
            viewModel.items[1].id,
        )

        assertFalse(viewModel.items[1].isSaved)
    }

    /**
     * The editor commits on every close, including one where nothing changed. Opening a saved clip just to watch it
     * must leave it saved, or the retry writes it to the gallery a second time.
     */
    @Test
    fun applyEditorResultKeepsTheSavedFlagWhenNothingChanged() = runTest {
        val viewModel = makeViewModel(items = listOf(makeItem()))
        val result = viewModel.save()
        assertTrue(result)

        viewModel.applyEditorResult(ClipEditorResult(window = window, cropRect = fullFrame), viewModel.items[1].id)

        assertTrue(viewModel.items[1].isSaved)
    }

    /**
     * The editor clamps a window that runs past the video's end as it loads, against the asset's own duration, so an
     * untouched clip like that comes back with a shorter window. The list is handed the gallery's duration, which can
     * differ — here half a second longer — so the comparison has to clamp against the asset's duration too.
     */
    @Test
    fun applyEditorResultKeepsTheSavedFlagWhenOnlyTheLoadClampMovedTheWindow() = runTest {
        // The 60-frame, 30 fps video the Swift test writes.
        val video = TestVideo(seconds = 2.0, width = 64.0, height = 64.0)
        val overrunning = ClipListItem(window = TrickWindow(startTime = 1.0, endTime = 4.0), cropRect = fullFrame)
        val viewModel = makeViewModel(items = listOf(overrunning), duration = 2.5, assetReader = video)
        val loaded = viewModel.assetDuration()
        val assetDuration = checkNotNull(loaded)
        val result = viewModel.save()
        assertTrue(result)

        viewModel.applyEditorResult(
            ClipEditorResult(
                window = ClipEditorViewModel.clamped(window = overrunning.window, duration = assetDuration),
                cropRect = fullFrame,
            ),
            viewModel.items[1].id,
        )

        assertTrue(viewModel.items[1].isSaved)
    }

    /** A crop rect change alone is an edit too. */
    @Test
    fun applyEditorResultClearsTheSavedFlagOnACropRectChange() = runTest {
        val viewModel = makeViewModel(items = listOf(makeItem()))
        val result = viewModel.save()
        assertTrue(result)

        viewModel.applyEditorResult(
            ClipEditorResult(
                window = window,
                cropRect = NormalizedRect(minX = 0.1f, maxX = 0.9f, minY = 0.1f, maxY = 0.9f),
            ),
            viewModel.items[1].id,
        )

        assertFalse(viewModel.items[1].isSaved)
    }

    /** A follow crop change alone — what a drag or a pinch in the editor sets — is an edit too. */
    @Test
    fun applyEditorResultClearsTheSavedFlagOnAFollowCropChange() = runTest {
        val viewModel = makeViewModel(items = listOf(makeItem()))
        val result = viewModel.save()
        assertTrue(result)

        viewModel.applyEditorResult(
            ClipEditorResult(
                window = window,
                cropRect = fullFrame,
                followCrop = FollowCrop.uniform(
                    scale = 2.0,
                    rotationRadians = 0.0,
                    keyframes = listOf(FollowKeyframe(time = 3.0, center = CGPoint(10.0, 10.0), autoCenter = null)),
                    restingCenter = CGPoint(10.0, 10.0),
                    isAutoFollow = false,
                ),
            ),
            viewModel.items[1].id,
        )

        assertFalse(viewModel.items[1].isSaved)
    }

    // applyEditorResultInvalidatesTheCachedThumbnail and cachedThumbnailIsTheDecodedPosterUntilAnEdit decode a real
    // video's poster: in androidTest.

    /**
     * Regression for the clip list's live preview player showing the raw, un-cropped, un-framed source regardless of
     * the item's crop rect or follow crop: [ClipListViewModel.videoComposition] — what a tile's loop attaches to its
     * player before looping — must render at the marker's own size around the crop rect, not the source's, with the
     * follow crop's center, zoom AND turn actually wired into the layer transform, not just the render size. A
     * half-width crop discriminates `renderSize`: an un-composed player would report the full 64px width. A crop held
     * off-center, zoomed and turned, read back as the transform at time zero, is exactly the transform the card's
     * poster draws its frame with (`ClipThumbnailLoader.followRect` through `ClipExportTransform.make`), and
     * discriminates the layer transform itself: a future edit that dropped it would leave `renderSize` alone (this
     * test's first assertion would still pass) while quietly un-cropping or un-rotating both the tile and the exported
     * clip.
     */
    @Test
    fun videoCompositionRendersTheFollowCropAtTheMarkersSize() = runTest {
        // The one-frame 64x64 video the Swift test writes.
        val video = TestVideo(seconds = 1.0 / 30, width = 64.0, height = 64.0)
        val halfWidth = NormalizedRect(minX = 0f, maxX = 0.5f, minY = 0f, maxY = 1f)
        val followCrop = FollowCrop(
            keyframes = emptyList(),
            resting = FollowFraming(center = CGPoint(20.0, 30.0), scale = 1.4, rotationRadians = PI / 6),
            isAutoFollow = false,
        )
        val item = ClipListItem(
            window = TrickWindow(startTime = 0.0, endTime = 1.0 / 30),
            cropRect = halfWidth,
            followCrop = followCrop,
        )
        val viewModel = makeViewModel(items = listOf(item), duration = 1.0 / 30, assetReader = video)
        val target = viewModel.items[1]

        val loadedComposition = viewModel.videoComposition(
            ClipCardPlaybackGeometry(
                window = target.window,
                cropRect = target.cropRect,
                followCrop = target.followCrop,
            ),
        )
        val composition = checkNotNull(loadedComposition)

        // The 9:16 marker around a 32x64 crop is 36 wide.
        assertEquals(CGSize(36.0, 64.0), composition.renderSize)

        val track = checkNotNull(video.videoTrack(dummyAsset()))
        val naturalSize = track.naturalSize
        val preferredTransform = track.preferredTransform
        val posterRect = checkNotNull(
            ClipThumbnailLoader.followRect(
                followCrop,
                time = 0.0,
                cropRect = halfWidth,
                naturalSize = naturalSize,
                preferredTransform = preferredTransform,
            ),
        )
        val expected = checkNotNull(
            ClipExportTransform.make(
                cropRect = posterRect,
                naturalSize = naturalSize,
                preferredTransform = preferredTransform,
                cropAdjustment = CropAdjustment(scale = 1.4, rotationRadians = PI / 6, offset = CGSize.zero),
            ),
        )
        val (start, end) = composition.transformRamp(0.0)
        for (transform in listOf(start, end)) {
            assertEquals(expected.layerTransform.a, transform.a, 1e-9)
            assertEquals(expected.layerTransform.b, transform.b, 1e-9)
            assertEquals(expected.layerTransform.c, transform.c, 1e-9)
            assertEquals(expected.layerTransform.d, transform.d, 1e-9)
            assertEquals(expected.layerTransform.tx, transform.tx, 1e-6)
            assertEquals(expected.layerTransform.ty, transform.ty, 1e-6)
        }
    }

    /**
     * The dummy asset resolves to nothing, so the track load `videoComposition` depends on fails — this must return
     * `null` rather than throw or hang, so a tile's loop can fall back to an uncomposed player.
     */
    @Test
    fun videoCompositionIsNilWhenTheTrackCannotBeLoaded() = runTest {
        val item = makeItem()
        val viewModel = makeViewModel(items = listOf(item))
        val target = viewModel.items[1]

        val composition = viewModel.videoComposition(
            ClipCardPlaybackGeometry(
                window = target.window,
                cropRect = target.cropRect,
                followCrop = target.followCrop,
            ),
        )

        assertNull(composition)
    }

    // clipCardPlaybackNeedsRebuild
    //
    // Covers the rebuild-decision logic in isolation, not the surrounding card lifecycle it's called from
    // (`ClipCardPlaybackTests` covers that).

    private fun makePlaybackGeometry(
        window: TrickWindow? = null,
        cropRect: NormalizedRect? = null,
        followCrop: FollowCrop? = null,
    ): ClipCardPlaybackGeometry = ClipCardPlaybackGeometry(
        window = window ?: this.window,
        cropRect = cropRect ?: fullFrame,
        followCrop = followCrop,
    )

    @Test
    fun playbackNeedsRebuildWhenTheBuiltWindowDiffersFromTarget() {
        val builtFor = makePlaybackGeometry(window = TrickWindow(startTime = 0.0, endTime = 2.0))
        val target = makePlaybackGeometry(window = TrickWindow(startTime = 1.0, endTime = 3.0))

        assertTrue(clipCardPlaybackNeedsRebuild(builtFor = builtFor, target = target))
    }

    /**
     * A follow-crop edit alone (same window) needs a new composition, not just a resumed player: a gate that compared
     * only the window would leave the live tile playing the pre-edit framing indefinitely.
     */
    @Test
    fun playbackNeedsRebuildWhenOnlyTheFollowCropDiffersFromTarget() {
        val builtFor = makePlaybackGeometry()
        val target = makePlaybackGeometry(
            followCrop = FollowCrop(
                keyframes = emptyList(),
                resting = FollowFraming(center = CGPoint(10.0, 10.0), scale = 1.5, rotationRadians = 0.0),
                isAutoFollow = false,
            ),
        )

        assertTrue(clipCardPlaybackNeedsRebuild(builtFor = builtFor, target = target))
    }

    @Test
    fun playbackNeedsRebuildWhenOnlyTheCropRectDiffersFromTarget() {
        val builtFor = makePlaybackGeometry()
        val target = makePlaybackGeometry(
            cropRect = NormalizedRect(minX = 0.1f, maxX = 0.9f, minY = 0.1f, maxY = 0.9f),
        )

        assertTrue(clipCardPlaybackNeedsRebuild(builtFor = builtFor, target = target))
    }

    @Test
    fun playbackDoesNotNeedRebuildWhenTheBuiltGeometryMatchesTarget() {
        val geometry = makePlaybackGeometry()

        assertFalse(clipCardPlaybackNeedsRebuild(builtFor = geometry, target = geometry))
    }

    @Test
    fun playbackDoesNotNeedRebuildWhenNothingHasBeenBuiltYet() {
        val target = makePlaybackGeometry()

        assertFalse(clipCardPlaybackNeedsRebuild(builtFor = null, target = target))
    }

    @Test
    fun deleteRemovesTheMatchingItem() {
        val target = makeItem()
        val other = makeItem()
        val viewModel = makeViewModel(items = listOf(other, target))

        viewModel.delete(target.id)

        assertEquals(other, viewModel.items[1])
        assertEquals(2, viewModel.items.size)
    }

    @Test
    fun deleteIgnoresUnknownIds() {
        val item = makeItem()
        val viewModel = makeViewModel(items = listOf(item))

        viewModel.delete(makeItem().id)

        assertEquals(item, viewModel.items[1])
    }

    @Test
    fun editorSourceCarriesTheItemAndAsset() {
        val asset = dummyAsset()
        val item = makeItem()
        val viewModel = makeViewModel(items = listOf(item), asset = asset)

        val source = viewModel.editorSource(item)

        assertEquals(item.window, source.window)
        assertEquals(item.cropRect, source.cropRect)
        assertEquals(item.followCrop, source.followCrop)
        assertEquals(asset.toString(), source.asset)
    }

    /**
     * The video's scored frames reach the editor whole — not just the item's window's — since a trim can pull frames
     * outside the window into the crop, and Auto follow has nothing to fit without them.
     */
    @Test
    fun editorSourceCarriesTheVideosPoseFrames() {
        val frames = PoseFixture.frames(hipXPositions = listOf(0.3f, 0.4f, 0.5f, 0.6f))
        val item = makeItem()
        val viewModel = makeViewModel(items = listOf(item), poseFrames = frames)

        val source = viewModel.editorSource(item)

        assertEquals(frames, source.poseFrames)
    }

    /**
     * A clip found following everyone opens on its own person's frames, so Auto follow fits that person; a clip
     * without a person still gets every scored frame.
     */
    @Test
    fun editorSourceCarriesTheClipsOwnPersonsFrames() {
        val everyFrame = PoseFixture.frames(hipXPositions = listOf(0.3f, 0.4f, 0.5f, 0.6f))
        val person = PoseTrack(id = 4, frames = PoseFixture.frames(hipXPositions = listOf(0.8f, 0.8f)))
        val theirs = ClipListItem(window = window, cropRect = fullFrame, personID = 4)
        val nobodys = makeItem()
        val viewModel = makeViewModel(items = listOf(theirs, nobodys), poseFrames = everyFrame, people = listOf(person))

        assertEquals(person.frames, viewModel.editorSource(theirs).poseFrames)
        assertEquals(everyFrame, viewModel.editorSource(nobodys).poseFrames)
    }

    /** The editor's commit keeps the clip's person, so a reopened clip still fits its own person. */
    @Test
    fun applyingAnEditorResultKeepsTheClipsPerson() {
        val item = ClipListItem(window = window, cropRect = fullFrame, personID = 2)
        val viewModel = makeViewModel(items = listOf(item))

        viewModel.applyEditorResult(ClipEditorResult(window = window, cropRect = fullFrame), item.id)

        assertEquals(2, viewModel.items.last().personID)
    }

    // save()

    @Test
    fun saveExportsAndSavesEveryDerivedClip() = runTest {
        val exportedWindows = mutableListOf<TrickWindow>()
        val savedURLs = mutableListOf<File>()
        val first = makeItem()
        val second = ClipListItem(window = TrickWindow(startTime = 8.0, endTime = 10.0), cropRect = fullFrame)
        val viewModel = makeViewModel(
            items = listOf(first, second),
            exportClip = { spec, _, directory, _ ->
                exportedWindows.add(spec.window)
                directory.resolve("${UUID.randomUUID().uuidString}.mp4")
            },
            saveToPhotos = { url, _ ->
                savedURLs.add(url)
                url.name
            },
        )

        val result = viewModel.save()

        assertTrue(result)
        assertEquals(listOf(first.window, second.window), exportedWindows)
        assertEquals(2, savedURLs.size)
        assertNull(viewModel.saveFailureMessage)
    }

    /**
     * The Settings screen's album destination reaches `saveToPhotos` — this is the one place the setting takes effect,
     * so the wiring needs a test that would fail if `settingsProvider().albumDestination` were dropped on the way to
     * the save call, the way a stub discarding the argument would let happen silently.
     */
    @Test
    fun saveThreadsTheConfiguredAlbumDestinationToEveryPhotosSave() = runTest {
        val albumTitles = mutableListOf<String?>()
        val viewModel = makeViewModel(
            items = listOf(makeItem()),
            saveToPhotos = { url, albumTitle ->
                albumTitles.add(albumTitle)
                url.name
            },
            settingsProvider = { TurnipSettings(autoAddToAlbum = true, albumName = "Tricking Sessions") },
        )

        viewModel.save()

        assertEquals(listOf("Tricking Sessions"), albumTitles)
    }

    /**
     * The off default (`TurnipSettings()`, what every other `save()` test in this file uses) must reach `saveToPhotos`
     * as `null`, not merely be "not on" — a mutation that hardcoded a non-null title would still pass every test above
     * that ignores the argument.
     */
    @Test
    fun saveThreadsNilAlbumDestinationWhenTheSettingIsOff() = runTest {
        val albumTitles = mutableListOf<String?>()
        val viewModel = makeViewModel(
            items = listOf(makeItem()),
            saveToPhotos = { url, albumTitle ->
                albumTitles.add(albumTitle)
                url.name
            },
        )

        viewModel.save()

        assertEquals(listOf<String?>(null), albumTitles)
    }

    @Test
    fun saveNeverExportsTheOriginalItem() = runTest {
        var exportCount = 0
        val viewModel = makeViewModel(
            items = emptyList(),
            exportClip = { _, _, directory, _ ->
                exportCount += 1
                directory.resolve("clip.mp4")
            },
        )

        viewModel.save()

        assertEquals(0, exportCount)
    }

    @Test
    fun saveReportsExportFailureReason() = runTest {
        val viewModel = makeViewModel(
            items = listOf(makeItem()),
            exportClip = { _, _, _, _ -> throw ClipSaveError.ExportFailed(reason = "boom") },
        )

        val result = viewModel.save()

        assertFalse(result)
        assertEquals("Export failed — boom", viewModel.saveFailureMessage)
    }

    @Test
    fun saveReportsPhotosSaveFailureReason() = runTest {
        val viewModel = makeViewModel(
            items = listOf(makeItem()),
            saveToPhotos = { _, _ -> throw ClipSaveError.PhotosSaveFailed(reason = "denied") },
        )

        val result = viewModel.save()

        assertFalse(result)
        assertEquals("Couldn't save to your gallery — denied", viewModel.saveFailureMessage)
    }

    // Accessibility

    /**
     * The card label counts off detected clips, and the original is not one of them — an off-by-one here reads as
     * "Clip 2 of 3" on the third clip and nothing crashes.
     */
    @Test
    fun clipPositionCountsOnlyTheDetectedClips() {
        val clips = listOf(makeItem(), makeItem(), makeItem())
        val viewModel = makeViewModel(items = clips)

        assertNull("the original has no position", viewModel.clipPosition(viewModel.items[0]))
        assertEquals(1, viewModel.clipPosition(viewModel.items[1])?.number)
        assertEquals(3, viewModel.clipPosition(viewModel.items[3])?.number)
        assertEquals(3, viewModel.clipPosition(viewModel.items[2])?.count)
    }

    /**
     * What Save Clips announces and what it does read off the same count, so counting the original would promise a
     * clip that never saves.
     */
    @Test
    fun unsavedClipCountLeavesOutTheOriginal() {
        val viewModel = makeViewModel(items = listOf(makeItem(), makeItem()))

        assertEquals("the original is not one of the clips", 2, viewModel.unsavedClipCount)
    }

    /**
     * A retry writes only the clips still missing from the gallery, so the button's count and the spoken start
     * describe that run, while a failure keeps the number of the card it names.
     */
    @Test
    fun aRetryCountsOnlyTheClipsStillMissingFromPhotos() = runTest {
        val spoken = SpokenAnnouncements()
        val doomed = TrickWindow(startTime = 5.0, endTime = 7.0)
        val viewModel = makeViewModel(
            items = listOf(
                ClipListItem(window = TrickWindow(startTime = 0.0, endTime = 2.0), cropRect = fullFrame),
                ClipListItem(window = doomed, cropRect = fullFrame),
                ClipListItem(window = TrickWindow(startTime = 10.0, endTime = 12.0), cropRect = fullFrame),
            ),
            exportClip = { spec, _, directory, _ ->
                if (spec.window == doomed) throw ClipSaveError.ExportFailed(reason = "always")
                directory.resolve("clip-${spec.window.startTime.toInt()}.mp4")
            },
            announce = { spoken.messages.add(it) },
        )

        val first = viewModel.save()
        assertFalse(first)
        assertEquals("Clip 2 of 3: Export failed — always", viewModel.saveFailureMessage)
        assertEquals(1, viewModel.unsavedClipCount)

        viewModel.saveFailureMessage = null
        val second = viewModel.save()

        assertFalse(second)
        assertEquals(
            "the number is the failed card's, which the retry's own count of one would lose",
            "Clip 2 of 3: Export failed — always",
            viewModel.saveFailureMessage,
        )
        assertEquals(listOf("Saving 3 clips to your gallery", "Saving 1 clip to your gallery"), spoken.messages)
    }

    /**
     * The saving overlay is a spinner over a disabled grid and the screen then pops to Home, so without these two
     * announcements a listener gets no signal that Save Clips did anything.
     */
    @Test
    fun saveSpeaksItsStartAndItsCompletionWithTheCount() = runTest {
        val spoken = SpokenAnnouncements()
        val viewModel = makeViewModel(items = listOf(makeItem(), makeItem()), announce = { spoken.messages.add(it) })

        val result = viewModel.save()

        assertTrue(result)
        assertEquals(listOf("Saving 2 clips to your gallery", "Saved 2 clips to your gallery"), spoken.messages)
    }

    /**
     * The start is spoken in place, but the completion lands as the screen pops to Home, which is when TalkBack drops
     * an announcement — so it goes out once the screen has settled.
     */
    @Test
    fun saveCompletionWaitsOutTheScreenChange() = runTest {
        val spokenNow = SpokenAnnouncements()
        val spokenAfter = SpokenAnnouncements()
        val viewModel = makeViewModel(
            items = listOf(makeItem()),
            announce = { spokenNow.messages.add(it) },
            announceAfterScreenChange = { spokenAfter.messages.add(it) },
        )

        val result = viewModel.save()

        assertTrue(result)
        assertEquals(listOf("Saving 1 clip to your gallery"), spokenNow.messages)
        assertEquals(listOf("Saved 1 clip to your gallery"), spokenAfter.messages)
    }

    /** The zero-tricks notice appears as the Clip List is pushed, so it is spoken after the push. */
    @Test
    fun noTricksNoticeIsSpokenAfterTheScreenChange() {
        val spokenNow = SpokenAnnouncements()
        val spokenAfter = SpokenAnnouncements()
        val viewModel = makeViewModel(
            items = emptyList(),
            announce = { spokenNow.messages.add(it) },
            announceAfterScreenChange = { spokenAfter.messages.add(it) },
        )

        viewModel.announceNoTricksFound()

        assertEquals(emptyList<String>(), spokenNow.messages)
        assertEquals(listOf("No tricks found"), spokenAfter.messages)
    }

    /**
     * A run with nothing to write — no tricks found, or every clip discarded — still pops to Home, and "Saving 0 clips
     * to your gallery" would announce work that is not happening.
     */
    @Test
    fun aSaveWithNoClipsSpeaksNothing() = runTest {
        val spoken = SpokenAnnouncements()
        val viewModel = makeViewModel(items = emptyList(), announce = { spoken.messages.add(it) })

        val result = viewModel.save()

        assertTrue(result)
        assertEquals(emptyList<String>(), spoken.messages)
    }

    /**
     * A failed run must not claim it saved anything — the alert carries the reason, and the completion announcement is
     * what would otherwise contradict it.
     */
    @Test
    fun aFailedSaveNeverSpeaksCompletion() = runTest {
        val spoken = SpokenAnnouncements()
        val viewModel = makeViewModel(
            items = listOf(makeItem()),
            exportClip = { _, _, _, _ -> throw ClipSaveError.ExportFailed(reason = "boom") },
            announce = { spoken.messages.add(it) },
        )

        val result = viewModel.save()

        assertFalse(result)
        assertEquals(listOf("Saving 1 clip to your gallery"), spoken.messages)
    }

    /** Failures from one run arrive together, so each names the clip it belongs to once the run holds more than one. */
    @Test
    fun failuresFromAMultiClipRunNameTheirClip() = runTest {
        val viewModel = makeViewModel(
            items = listOf(makeItem(), makeItem()),
            exportClip = { _, _, _, _ -> throw ClipSaveError.ExportFailed(reason = "boom") },
        )

        val result = viewModel.save()

        assertFalse(result)
        assertEquals(
            "Clip 1 of 2: Export failed — boom\nClip 2 of 2: Export failed — boom",
            viewModel.saveFailureMessage,
        )
    }

    /**
     * A retried Save Clips must not duplicate any healthy clip: `save()` selects by a predicate over `items`, so
     * without
     * a record of what already landed, the second tap would re-export and re-write the clips that had succeeded — one
     * extra copy of each per attempt, and a gallery asset the app wrote is not one it can take back. The middle clip
     * fails on every attempt, which is the case the doc comment's retry advice invites.
     */
    @Test
    fun retriedSaveNeverWritesAnAlreadyLandedClipToPhotosTwice() = runTest {
        val exportedWindows = mutableListOf<TrickWindow>()
        val savedNames = mutableListOf<String>()
        val doomed = TrickWindow(startTime = 5.0, endTime = 7.0)
        val viewModel = makeViewModel(
            items = listOf(
                ClipListItem(window = TrickWindow(startTime = 0.0, endTime = 2.0), cropRect = fullFrame),
                ClipListItem(window = doomed, cropRect = fullFrame),
                ClipListItem(window = TrickWindow(startTime = 10.0, endTime = 12.0), cropRect = fullFrame),
            ),
            exportClip = { spec, _, directory, _ ->
                exportedWindows.add(spec.window)
                if (spec.window == doomed) throw ClipSaveError.ExportFailed(reason = "always")
                directory.resolve("clip-${spec.window.startTime.toInt()}.mp4")
            },
            saveToPhotos = { url, _ ->
                savedNames.add(url.name)
                url.name
            },
        )

        val first = viewModel.save()
        assertFalse(first)
        // What the screen's alert does on OK; `save()` itself never reads it.
        viewModel.saveFailureMessage = null
        val second = viewModel.save()

        assertFalse(second)
        assertEquals(listOf("clip-0.mp4", "clip-10.mp4"), savedNames)
        // The retry re-attempts only the clip still missing from the library — the healthy two are not even
        // re-exported, so the retry costs one export instead of three.
        assertEquals(2, exportedWindows.count { it == doomed })
        assertEquals(4, exportedWindows.size)
    }

    @Test
    fun saveMarksTheClipsThatLandedAndLeavesTheFailedOneUnmarked() = runTest {
        val doomed = TrickWindow(startTime = 5.0, endTime = 7.0)
        val viewModel = makeViewModel(
            items = listOf(
                ClipListItem(window = TrickWindow(startTime = 0.0, endTime = 2.0), cropRect = fullFrame),
                ClipListItem(window = doomed, cropRect = fullFrame),
            ),
            exportClip = { spec, _, directory, _ ->
                if (spec.window == doomed) throw ClipSaveError.ExportFailed(reason = "always")
                directory.resolve("clip.mp4")
            },
        )

        val result = viewModel.save()

        assertFalse(result)
        assertTrue(viewModel.items[1].isSaved)
        assertFalse(viewModel.items[2].isSaved)
        // The original is never exported as a clip, so it never carries the flag either.
        assertFalse(viewModel.items[0].isSaved)
    }

    /**
     * Skipping the already-landed clips must not cost the retry its own success: once the last missing clip lands,
     * `failures` is empty and the run has to behave exactly like a clean first Save Clips — pop to Home.
     */
    @Test
    fun retriedSaveSucceedsOnceTheLastClipLands() = runTest {
        var failuresLeft = 1
        val savedNames = mutableListOf<String>()
        val flaky = TrickWindow(startTime = 5.0, endTime = 7.0)
        val viewModel = makeViewModel(
            items = listOf(
                ClipListItem(window = TrickWindow(startTime = 0.0, endTime = 2.0), cropRect = fullFrame),
                ClipListItem(window = flaky, cropRect = fullFrame),
            ),
            exportClip = { spec, _, directory, _ ->
                if (spec.window == flaky && failuresLeft > 0) {
                    failuresLeft -= 1
                    throw ClipSaveError.ExportFailed(reason = "once")
                }
                directory.resolve("clip-${spec.window.startTime.toInt()}.mp4")
            },
            saveToPhotos = { url, _ ->
                savedNames.add(url.name)
                url.name
            },
        )

        val first = viewModel.save()
        assertFalse(first)

        viewModel.saveFailureMessage = null
        val second = viewModel.save()

        assertTrue(second)
        assertEquals(listOf("clip-0.mp4", "clip-5.mp4"), savedNames)
    }

    @Test
    fun saveIgnoresReentrantCallsWhileAlreadySaving() = runTest {
        val gate = CompletableDeferred<Unit>()
        val viewModel = makeViewModel(
            items = listOf(makeItem()),
            exportClip = { _, _, directory, _ ->
                gate.await()
                directory.resolve("clip.mp4")
            },
        )

        val first = async { viewModel.save() }
        // Give the first call a moment to set `isSaving` before the second races it.
        delay(20)
        val second = viewModel.save()
        gate.complete(Unit)

        assertFalse(second)
        first.await()
    }

    // Follow

    private val followedWindow = TrickWindow(startTime = 0.0, endTime = 3.0)

    private fun detectedItem(window: TrickWindow? = null): ClipListItem =
        ClipListItem(window = window ?: followedWindow, cropRect = fullFrame)

    /** An athlete crossing the frame left to right, sampled every 0.1 s from [firstIndex]. */
    private fun crossingAthlete(firstIndex: Int = 0): List<PoseFrameResult> =
        (firstIndex until firstIndex + 30).map { index ->
            val x = 0.2f + 0.02f * (index - firstIndex).toFloat()
            PoseFixture.frame(index = index, hip = x to 0.6f, upperBody = x to 0.3f)
        }

    private fun standingAthlete(): List<PoseFrameResult> =
        (0 until 30).map { PoseFixture.frame(index = it, hip = 0.5f to 0.6f, upperBody = 0.5f to 0.3f) }

    /** The 64x36, 30 fps video the Swift tests write to follow over. */
    private fun followVideo(seconds: Int = 3): TestVideo =
        TestVideo(seconds = seconds.toDouble(), width = 64.0, height = 36.0)

    private fun followViewModel(
        items: List<ClipListItem>,
        poseFrames: List<PoseFrameResult>,
        video: TestVideo,
        exportClip: ExportOneClip = { _, _, _, _ -> File("/tmp/fake.mp4") },
    ): ClipListViewModel = makeViewModel(
        items = items,
        poseFrames = poseFrames,
        duration = 3.0,
        assetReader = video,
        exportClip = exportClip,
    )

    /** A detected clip draws Auto follow's crop until the editor gives it one of its own. */
    @Test
    fun aDetectedClipStartsWithoutAFollowCropOfItsOwn() {
        val viewModel = followViewModel(
            items = listOf(detectedItem()),
            poseFrames = crossingAthlete(),
            video = followVideo(),
        )

        assertNull(viewModel.items[1].followCrop)
    }

    /**
     * Without pose analysis there is nothing for Auto follow to fit: the clip holds the whole frame with no
     * keyframes.
     */
    @Test
    fun aClipWithoutPoseFollowsTheWholeFrameHeldStill() = runTest {
        val viewModel = followViewModel(
            items = listOf(detectedItem()),
            poseFrames = emptyList(),
            video = followVideo(),
        )

        val drawn = viewModel.followCrop(viewModel.items[1])

        assertEquals(0, drawn?.keyframes?.size)
    }

    /** A "+" clip draws Auto follow's crop like every other. */
    @Test
    fun aHandAddedClipDrawsAutoFollows() = runTest {
        val viewModel = followViewModel(
            items = listOf(detectedItem()),
            poseFrames = crossingAthlete(),
            video = followVideo(),
        )

        viewModel.addClip()

        assertNull(viewModel.items[2].followCrop)
        val drawn = viewModel.followCrop(viewModel.items[2])
        assertEquals(true, drawn?.isAutoFollow)
    }

    /**
     * A clip with no follow crop of its own draws Auto follow's for its window: a few keyframes, not one per pose
     * sample, marked as Auto follow's.
     */
    @Test
    fun aClipWithoutACropDrawsAutoFollows() = runTest {
        val viewModel = followViewModel(
            items = listOf(detectedItem()),
            poseFrames = crossingAthlete(),
            video = followVideo(),
        )

        val drawn = viewModel.followCrop(viewModel.items[1])

        val crop = checkNotNull(drawn)
        assertTrue(crop.isAutoFollow)
        assertTrue(crop.isUntouchedAutoFollow)
        assertTrue(crop.keyframes.size >= 2)
        assertTrue(crop.keyframes.size < 30)
        val first = crop.keyframes.first()
        val last = crop.keyframes.last()
        assertTrue("the crop should move the way the athlete does", first.center.x < last.center.x)
    }

    /**
     * An athlete who stays put has nothing to follow: the crop holds one framing, at a keyframe mid-window and at one
     * on each of the window's ends, a second and a half from it.
     */
    @Test
    fun anAthleteWhoStaysPutGetsOneFraming() = runTest {
        val viewModel = followViewModel(
            items = listOf(detectedItem()),
            poseFrames = standingAthlete(),
            video = followVideo(),
        )

        val drawn = viewModel.followCrop(viewModel.items[1])

        val keyframes = checkNotNull(drawn?.keyframes)
        assertEquals(3, keyframes.size)
        assertEquals(followedWindow.startTime, keyframes.first().time, 0.0)
        assertEquals(followedWindow.endTime, keyframes.last().time, 0.0)
        assertTrue(keyframes.all { it.framing == keyframes[1].framing })
    }

    /**
     * The editor hands back the clip's follow crop, and moving it changes the saved clip's video; handing back the
     * same crop doesn't.
     */
    @Test
    fun anEditorCommitKeepsTheFollowCrop() {
        val followCrop = FollowCrop.uniform(
            scale = 2.0,
            rotationRadians = 0.0,
            keyframes = listOf(FollowKeyframe(time = 1.0, center = CGPoint(20.0, 18.0), autoCenter = null)),
            restingCenter = CGPoint(32.0, 18.0),
            isAutoFollow = false,
        )
        val item = ClipListItem(window = followedWindow, cropRect = fullFrame, followCrop = followCrop, isSaved = true)
        val viewModel = followViewModel(
            items = listOf(item),
            poseFrames = crossingAthlete(),
            video = followVideo(),
        )

        viewModel.applyEditorResult(
            ClipEditorResult(window = item.window, cropRect = item.cropRect, followCrop = followCrop),
            item.id,
        )

        assertEquals(followCrop, viewModel.items[1].followCrop)
        assertTrue("the same follow crop is the same saved clip", viewModel.items[1].isSaved)

        val moved = FollowCrop.uniform(
            scale = 2.0,
            rotationRadians = 0.0,
            keyframes = listOf(FollowKeyframe(time = 1.0, center = CGPoint(40.0, 18.0), autoCenter = null)),
            restingCenter = CGPoint(32.0, 18.0),
            isAutoFollow = false,
        )
        viewModel.applyEditorResult(
            ClipEditorResult(window = item.window, cropRect = item.cropRect, followCrop = moved),
            item.id,
        )

        assertEquals(moved, viewModel.items[1].followCrop)
        assertFalse("moving the saved clip's follow crop changes its video", viewModel.items[1].isSaved)
    }

    /**
     * A reshape alone, every framing as it was, is still an edit: the clip keeps the new shape and is no longer the
     * one in the gallery.
     */
    @Test
    fun anEditorCommitOfANewShapeAloneIsAnEdit() {
        val followCrop = FollowCrop.uniform(
            scale = 2.0,
            rotationRadians = 0.0,
            keyframes = listOf(FollowKeyframe(time = 1.0, center = CGPoint(20.0, 18.0), autoCenter = null)),
            restingCenter = CGPoint(32.0, 18.0),
            isAutoFollow = false,
        )
        val item = ClipListItem(window = followedWindow, cropRect = fullFrame, followCrop = followCrop, isSaved = true)
        val viewModel = followViewModel(
            items = listOf(item),
            poseFrames = crossingAthlete(),
            video = followVideo(),
        )
        val square = followCrop.copy(aspectRatio = 1.0)

        viewModel.applyEditorResult(
            ClipEditorResult(window = item.window, cropRect = item.cropRect, followCrop = square),
            item.id,
        )

        assertEquals(1.0, viewModel.items[1].followCrop?.aspectRatio)
        assertFalse("a new shape is a new video", viewModel.items[1].isSaved)
    }

    @Test
    fun saveExportsAFollowedClipWithTheCropItsTileDraws() = runTest {
        val crops = mutableListOf<FollowCrop?>()
        val viewModel = followViewModel(
            items = listOf(detectedItem()),
            poseFrames = crossingAthlete(),
            video = followVideo(),
            exportClip = { spec, _, _, _ ->
                crops.add(spec.followCrop)
                File("/tmp/fake.mp4")
            },
        )
        val expected = viewModel.followCrop(viewModel.items[1])

        val result = viewModel.save()

        assertTrue(result)
        assertNotNull(expected)
        assertEquals(listOf(expected), crops)
    }

    /**
     * The tile's player runs over the untrimmed source, so the moving crop is timed in source time: before a clip that
     * starts at 1 s the crop holds still, and inside it it moves. Timing it from the clip's own start would move it a
     * second early.
     */
    @Test
    fun aFollowedClipsPreviewMovesTheCropInSourceTime() = runTest {
        val window = TrickWindow(startTime = 1.0, endTime = 3.95)
        val viewModel = followViewModel(
            items = listOf(detectedItem(window = window)),
            poseFrames = crossingAthlete(firstIndex = 10),
            video = followVideo(seconds = 4),
        )

        val loaded = viewModel.videoComposition(ClipCardPlaybackGeometry(window = window, cropRect = fullFrame))

        val composition = checkNotNull(loaded)
        val beforeTheClip = composition.transformRamp(0.5)
        val insideTheClip = composition.transformRamp(1.95)
        assertEquals(beforeTheClip.first, beforeTheClip.second)
        assertNotEquals(insideTheClip.first, insideTheClip.second)
    }

    // aFollowedClipsPosterIsCroppedToThePath decodes a real video's poster: in androidTest.

    // Add clip

    @Test
    fun addClipAppendsAFullFrameClip() = runTest {
        // The dummy asset resolves to nothing, so duration never loads and the new clip falls back to the default
        // 3-second window — clamped to the minimum clip duration, though 3s never actually hits that floor.
        val viewModel = makeViewModel(items = emptyList())

        viewModel.addClip()

        assertEquals(2, viewModel.items.size)
        val added = viewModel.items[1]
        assertEquals(0.0, added.window.startTime, 0.0)
        assertEquals(3.0, added.window.endTime, 0.0)
        assertEquals(fullFrame, added.cropRect)
    }

    @Test
    fun addClipAppendsAfterExistingItems() = runTest {
        val existing = makeItem()
        val viewModel = makeViewModel(items = listOf(existing))

        viewModel.addClip()

        assertEquals(3, viewModel.items.size)
        assertEquals(existing, viewModel.items[1])
    }

    // ClipThumbnailLoader.adjustedThumbnail and ClipThumbnailLoader.thumbnail render or decode real bitmaps: in
    // androidTest.

    // Helpers

    /**
     * The transform ramp in effect at [seconds], as `AVMutableVideoCompositionLayerInstruction.getTransformRamp` reads
     * it back off the composition `ClipExportTransform.makeVideoComposition` builds: start and end both the layer
     * transform for a static crop, else the ramp whose range holds the time (the last one past the end).
     */
    private fun ClipExportTransform.transformRamp(seconds: TimeInterval): Pair<CGAffineTransform, CGAffineTransform> {
        if (ramps.isEmpty()) return layerTransform to layerTransform
        val time = CMTime.of(seconds, 600)
        val ramp = ramps.firstOrNull { it.timeRange.containsTime(time) } ?: ramps.last()
        return ramp.start to ramp.end
    }
}
