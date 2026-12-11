package com.hoiekim.turnip.app

import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.media.Image
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.unit.dp
import androidx.core.graphics.createBitmap
import com.hoiekim.turnip.clipeditor.*
import com.hoiekim.turnip.cliplist.*
import com.hoiekim.turnip.contribution.*
import com.hoiekim.turnip.designsystem.*
import com.hoiekim.turnip.foundation.*
import com.hoiekim.turnip.home.*
import com.hoiekim.turnip.media.*
import com.hoiekim.turnip.photos.*
import com.hoiekim.turnip.pose.*
import com.hoiekim.turnip.processing.*
import com.hoiekim.turnip.settings.*
import com.hoiekim.turnip.trickdetection.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.Locale
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.time.Duration.Companion.seconds

// The debug-only screenshot harnesses the UI tests launch into (iOS's `ScreenshotHarness.swift`, compiled under
// `#if DEBUG`): each draws one screen in a scripted, deterministic state, named by a launch argument
// (`HarnessRoute.kt`). They live in the debug source set, so a release build carries none of them.

// MARK: - Home

/**
 * Home's gallery-denied empty state (`-screenshotHome`).
 *
 * A populated grid is what's actually unscriptable without the gallery: it needs real MediaStore videos, which a UI
 * test can't seed deterministically. This state and [ScreenshotGalleryFilterHarness] both sidestep that by never
 * rendering a grid; launching the real [HomeView] and letting it fetch would raise the system permission prompt. The
 * denied state here is pure Compose and deterministic.
 */
@Composable
internal fun ScreenshotHomeHarness() {
    var showSettings by remember { mutableStateOf(false) }
    // A real `VideoLibraryViewModel`, not a hand-built stand-in, so `GalleryFilterButton`'s disabled wiring is the same
    // code path production uses. Forced to denied rather than reading the device's actual (un-prompted) permission
    // state: this screen never calls `start()`, so nothing here ever raises the real prompt, but the *value* of an
    // un-prompted state is a property of the device image, not of this harness, and this harness needs to be
    // deterministic.
    val viewModel = rememberHarnessVideoLibrary(PhotoLibraryAuthorization.Denied(restricted = false))
    // Same composition as `HomeView`'s denied branch: the wordmark header as content under Home's empty, transparent
    // bar, with `HomeNavigationBar` placing the same filter and settings controls `HomeView` gets. Wired to a real
    // sheet, not a no-op action, so a UI test can tap the gear and assert the sheet actually opened — the behavior the
    // button exists for, not just its presence.
    HomeNavigationBar(
        viewModel = viewModel,
        showSettings = { showSettings = true },
        isScrolled = false,
        modifier = Modifier
            .fillMaxSize()
            .background(TurnipTheme.colors.background),
    ) {
        Column(
            Modifier
                .fillMaxSize()
                .padding(top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()),
        ) {
            HomeHeader()
            PhotosAccessDeniedView(restricted = false, modifier = Modifier.weight(1f))
        }
    }
    if (showSettings) {
        HarnessSettingsSheet(settings = homeHarnessSettings, onDismiss = { showSettings = false })
    }
}

/**
 * The gallery filter, ready to open (`-screenshotGalleryFilter`): the actual feature the button in
 * [ScreenshotHomeHarness] only proves is disabled without access. Forced to authorized so the button is enabled — and,
 * as in that harness, `reload()`/`start()` are never called, so this never depends on the device's gallery. The menu's
 * rows only read `viewModel.filter` and `viewModel.albums` (empty here, which just hides the Album row), not
 * `videos`/`hasLoaded`, so the backdrop behind the open menu is the same not-yet-loaded spinner `HomeView` shows before
 * its first fetch completes — deterministic, and not claiming a populated grid this harness never fetched.
 */
@Composable
internal fun ScreenshotGalleryFilterHarness() {
    val viewModel = rememberHarnessVideoLibrary(PhotoLibraryAuthorization.Authorized)
    HomeNavigationBar(
        viewModel = viewModel,
        showSettings = {},
        isScrolled = false,
        modifier = Modifier
            .fillMaxSize()
            .background(TurnipTheme.colors.background),
    ) {
        Column(
            Modifier
                .fillMaxSize()
                .padding(top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()),
        ) {
            HomeHeader()
            Box(
                Modifier
                    .fillMaxWidth()
                    .weight(1f),
                contentAlignment = Alignment.Center,
            ) {
                HarnessSpinner()
            }
        }
    }
}

/**
 * The Home harnesses' Settings store: isolated, as iOS's harnesses keep theirs in a defaults suite of their own, so a
 * tap here never reads or writes the app's real stored preferences.
 */
private val homeHarnessSettings by lazy { TurnipSettingsStore(InMemoryKeyValueStore()) }

/** The Settings sheet as `RootTabView` presents it: one detent, no grabber, closed by "Done" or a drag down. */
@Composable
private fun HarnessSettingsSheet(settings: TurnipSettingsStore, onDismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    val sheetState = rememberBottomSheetState(
        initialValue = SheetValue.Hidden,
        enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
    )
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = TurnipTheme.colors.secondarySystemBackground,
        dragHandle = null,
    ) {
        SettingsView(
            settings = settings,
            onDismiss = { scope.launch { sheetState.hide() }.invokeOnCompletion { onDismiss() } },
            // The sheet is a window of its own, out of reach of the root's `testTagsAsResourceId`: set again here, so a
            // UI test finds the sheet's tags as it finds the screen's.
            modifier = Modifier.semantics { testTagsAsResourceId = true },
        )
    }
}

/**
 * A real [VideoLibraryViewModel] at [authorization], over [HarnessPhotoLibrary]: nothing a tap in a harness does
 * (a filter row reloads the grid) reaches the device's gallery.
 */
@Composable
private fun rememberHarnessVideoLibrary(authorization: PhotoLibraryAuthorization): VideoLibraryViewModel {
    val viewModel = remember {
        VideoLibraryViewModel(library = HarnessPhotoLibrary(authorization), authorization = authorization)
    }
    DisposableEffect(viewModel) { onDispose { viewModel.close() } }
    return viewModel
}

/** An empty gallery at a fixed authorization, never prompting and never changing. */
private class HarnessPhotoLibrary(authorization: PhotoLibraryAuthorization) : PhotoLibrary {
    private val status = when (authorization) {
        PhotoLibraryAuthorization.NotDetermined -> PhotoLibraryAuthorizationStatus.notDetermined
        PhotoLibraryAuthorization.Authorized -> PhotoLibraryAuthorizationStatus.authorized
        PhotoLibraryAuthorization.Limited -> PhotoLibraryAuthorizationStatus.limited
        is PhotoLibraryAuthorization.Denied -> if (authorization.restricted) {
            PhotoLibraryAuthorizationStatus.restricted
        } else {
            PhotoLibraryAuthorizationStatus.denied
        }
    }

    override fun authorizationStatus(accessLevel: PhotoLibraryAccessLevel) = status

    override suspend fun requestAuthorization(accessLevel: PhotoLibraryAccessLevel) = status

    override suspend fun presentLimitedLibraryPicker() = status

    override fun fetchAssets(options: MediaFetchOptions): MediaFetchResult = EmptyFetchResult

    override fun fetchAssets(collection: MediaAssetCollection, options: MediaFetchOptions): MediaFetchResult =
        EmptyFetchResult

    override fun fetchAssets(localIdentifiers: List<String>): MediaFetchResult = EmptyFetchResult

    override fun fetchAssetCollections(): List<MediaAssetCollection> = emptyList()

    override suspend fun deleteAssets(assets: List<MediaAsset>) = Unit

    override fun register(observer: PhotoLibraryChangeObserver) = Unit

    override fun unregisterChangeObserver(observer: PhotoLibraryChangeObserver) = Unit

    private object EmptyFetchResult : MediaFetchResult {
        override val count: Int = 0

        override fun objects(indices: IntRange): List<MediaAsset> = emptyList()

        override fun objectAt(index: Int): MediaAsset = throw IndexOutOfBoundsException("The harness gallery is empty")
    }
}

// MARK: - Clip List and Name Clips

/** The asset that decodes nothing: the harnesses that need no real media read it, and fall back gracefully. */
private val devNullAsset = AVURLAsset(File("/dev/null"))

/**
 * Clip List (`-screenshotClipList`): three detected windows, the first with two names, which its caption shows as
 * chips. Tiles render as their placeholder — `/dev/null` decodes nothing, and the loader fails gracefully to the
 * placeholder (the honest fallback).
 */
@Composable
internal fun ScreenshotClipListHarness() {
    val items = remember {
        listOf(
            ClipListItem(
                window = TrickWindow(startTime = 2.0, endTime = 5.0),
                cropRect = NormalizedRect(minX = 0f, maxX = 1f, minY = 0f, maxY = 1f),
                names = listOf(ClipName("cork", LabelOrigin.typed), ClipName("gainer", LabelOrigin.model)),
            ),
            ClipListItem(
                window = TrickWindow(startTime = 9.0, endTime = 11.5),
                cropRect = NormalizedRect(minX = 0f, maxX = 1f, minY = 0f, maxY = 1f),
            ),
            ClipListItem(
                window = TrickWindow(startTime = 20.0, endTime = 22.4),
                cropRect = NormalizedRect(minX = 0.1f, maxX = 0.9f, minY = 0.2f, maxY = 0.8f),
            ),
        )
    }
    ClipListView(items = items, asset = devNullAsset, assetIdentifier = "screenshot", duration = 24.0)
}

/**
 * Clip List over real media (`-screenshotClipListMedia`): two clips within the generated sample movie's six seconds,
 * so — unlike `-screenshotClipList`'s `/dev/null` asset — the asset duration actually loads and each tile's range
 * timeline renders. The UI tests reach Name Clips and the editor from here the way the app does, by tapping a tile,
 * then the card. Shares [ScreenshotClipEditorHarness]'s sample movie and warm-up.
 *
 * The first clip is seeded as already saved, the state a save that partially failed leaves: it is the only way the
 * saved badge reaches a rendered screen, since nothing a UI test can drive from a cold launch performs a real gallery
 * write. Real media because the editor needs it to open, and opening it from the badge's own corner proves the badge
 * does not shadow the card's tap.
 */
@Composable
internal fun ScreenshotClipListMediaHarness() {
    HarnessMovieGate(movie = { ScreenshotClipEditorHarness.sampleMovie }) { movie ->
        val items = remember {
            listOf(
                ClipListItem(
                    window = TrickWindow(startTime = 0.5, endTime = 2.0),
                    cropRect = NormalizedRect(minX = 0f, maxX = 1f, minY = 0f, maxY = 1f),
                    isSaved = true,
                ),
                ClipListItem(
                    window = TrickWindow(startTime = 3.0, endTime = 4.5),
                    cropRect = NormalizedRect(minX = 0f, maxX = 1f, minY = 0f, maxY = 1f),
                ),
            )
        }
        ClipListView(items = items, asset = movie.asset, assetIdentifier = "screenshot", duration = 6.0)
    }
}

// MARK: - Clip editor

/**
 * Clip editor (`-screenshotClipEditor`): the trimmed clip looping with its live crop rect, the follow lane and the
 * trim slider, over a standing athlete.
 *
 * The editor needs real media — `/dev/null` isn't one, so its prepare takes the load-failure path and the screenshot
 * would show "Couldn't load this clip", which reads as a broken screen. The harness writes a tiny generated sample
 * movie (six seconds of solid-grey frames) so it renders the real editor instead. If generation fails the movie falls
 * back to `/dev/null` and the harness degrades to the (deterministic) load-failure state instead of crashing, with
 * the reason drawn over it ([SampleMovieFailureNote]).
 */
@Composable
internal fun ScreenshotClipEditorHarness() {
    HarnessMovieGate(movie = { ScreenshotClipEditorHarness.sampleMovie }) { movie ->
        val source = remember(movie) {
            ClipEditorSource(
                window = TrickWindow(startTime = 2.0, endTime = 5.0),
                cropRect = NormalizedRect(minX = 0.25f, maxX = 0.75f, minY = 0.25f, maxY = 0.75f),
                asset = movie.asset.url.toString(),
                poseFrames = ScreenshotClipEditorHarness.samplePoseFrames,
            )
        }
        ClipEditorView(source = source, onCommit = {})
    }
}

/** [ScreenshotClipEditorHarness]'s statics: the sample movie the media harnesses share. */
internal object ScreenshotClipEditorHarness {
    /**
     * Generated once per process: the editor needs the file to exist before it prepares, and encoding on every
     * composition would be wasteful. `lazy` is synchronized, but it initializes on the accessing thread — so
     * [warmUpSampleMovie] starts it on a background thread from `MainActivity.onCreate` (when a harness that uses the
     * sample movie is launched) before any screen appears, keeping the encode off the main thread; [HarnessMovieGate]
     * reads it off the main thread too.
     */
    val sampleMovie: ScreenshotSampleMovie by lazy { makeScreenshotSampleMovie() }

    /**
     * The roll written into the sample movie's track: a small, clearly non-zero tilt, so Auto rotate has something to
     * level and the result is visibly a turn.
     */
    const val sampleRollTilt: Double = 3.0 * PI / 180

    /**
     * A standing pose at every half second of the sample movie, so Auto follow has keypoints to frame in whatever
     * window the trim handles hold — the same stick figure the Processing pose harness draws, which the crop fit only
     * needs to be located, not accurate.
     */
    val samplePoseFrames: List<PoseFrameResult> = (0..12).map { index ->
        PoseFrameResult(
            frameIndex = index * 15,
            timestamp = index.toDouble() / 2,
            keypoints = ScreenshotProcessingPoseRunner.sampleKeypoints,
        )
    }

    /**
     * Starts the sample-movie encode on a background thread ahead of first use. Called from `MainActivity.onCreate`
     * when a harness that uses the sample movie is launched, so the encode is under way, or done, by the time
     * [HarnessMovieGate] first asks for the movie, and the harness shows sooner.
     */
    fun warmUpSampleMovie() {
        AppEnvironment.appScope.launch(Dispatchers.IO) { sampleMovie }
    }
}

/** The harnesses' sample movie, or why there isn't one. */
internal data class ScreenshotSampleMovie(
    /** The movie's file, or `/dev/null` when the encode failed. */
    val file: File,
    /**
     * What failed, step by step, with how long each attempt ran. Drawn over the harness so a UI test that lands on the
     * load-failure state can put it in its failure message: the log it also goes to isn't captured on CI.
     */
    val failure: String?,
) {
    val asset: AVURLAsset get() = AVURLAsset(file)
}

/**
 * [content] with [movie]'s encode failure, if there was one, over its bottom edge (above the navigation bar) as text
 * the UI tests find by [HarnessIdentifier.sampleMovieFailure].
 */
@Composable
internal fun SampleMovieFailureNote(movie: ScreenshotSampleMovie, content: @Composable () -> Unit) {
    Box(Modifier.fillMaxSize()) {
        content()
        val failure = movie.failure
        if (failure != null) {
            Text(
                text = failure,
                style = TurnipTheme.typography.caption2,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .background(TurnipTheme.colors.background)
                    .padding(4.dp)
                    .testTag(HarnessIdentifier.sampleMovieFailure),
            )
        }
    }
}

/**
 * Shows a harness once its movie is ready, reading it off the main thread. The movies are lazy statics, and a
 * composition that read one while the encode was still running would block the main thread until it finished: the
 * app froze, and the UI tests' queries with it, for as long as the encoder took.
 */
@Composable
internal fun HarnessMovieGate(
    movie: () -> ScreenshotSampleMovie,
    content: @Composable (ScreenshotSampleMovie) -> Unit,
) {
    val latestMovie by rememberUpdatedState(movie)
    var loaded by remember { mutableStateOf<ScreenshotSampleMovie?>(null) }
    LaunchedEffect(Unit) {
        loaded = withContext(Dispatchers.IO) { latestMovie() }
    }
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        val current = loaded
        if (current != null) {
            SampleMovieFailureNote(current) { content(current) }
        } else {
            HarnessSpinner()
        }
    }
}

/** SwiftUI's default `ProgressView()`, as Home draws it: a small, grey, indeterminate spinner. */
@Composable
private fun HarnessSpinner() {
    CircularProgressIndicator(
        modifier = Modifier.size(20.dp),
        color = TurnipTheme.colors.secondary,
        strokeWidth = 2.dp,
    )
}

/**
 * Where a harness movie is kept between launches of one build of the app. The UI tests launch the app dozens of times
 * a run, and encoding on every launch gave a slow or failing encoder on a loaded CI runner that many chances to cost a
 * test. The file name carries the build's install time (`PackageInfo.lastUpdateTime`, the counterpart of iOS's
 * executable date), so a reinstalled app, whose harness may draw differently, encodes afresh. The movie is written
 * under a temporary name and moved into place once complete, so a launch killed mid-encode leaves nothing a later
 * launch would take for a movie. In the app's temporary directory, under a name no launch sweep deletes.
 */
internal object HarnessMovieFile {
    /** A harness movie's file, and whether an earlier launch of the same build encoded it. */
    data class Movie(val file: File, val reused: Boolean)

    /**
     * This build's movie called [name], encoded with [encode] unless an earlier launch of the same build already did,
     * which [Movie.reused] says.
     */
    fun movie(name: String, encode: (File) -> Unit): Movie {
        val directory = AppDirectories.temporary
        val file = directory.resolve("$name-$buildStamp.mp4")
        if (file.exists()) return Movie(file, reused = true)
        directory.listFiles()?.filter { it.name.startsWith("$name-") }?.forEach { it.delete() }
        val partial = directory.resolve("$name-partial.mp4")
        encode(partial)
        if (!partial.renameTo(file)) throw IOException("couldn't move ${partial.name} into place")
        return Movie(file, reused = false)
    }

    private val buildStamp: Long by lazy {
        val context = AppEnvironment.appContext
        val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.packageManager.getPackageInfo(context.packageName, PackageManager.PackageInfoFlags.of(0))
        } else {
            @Suppress("DEPRECATION")
            context.packageManager.getPackageInfo(context.packageName, 0)
        }
        info.lastUpdateTime / 1000
    }
}

/**
 * Writes the sample movie for [ScreenshotClipEditorHarness]: six seconds of solid-grey H.264 frames at 320x568, once
 * per build ([HarnessMovieFile]). Blocking; [ScreenshotClipEditorHarness.warmUpSampleMovie] starts it on a background
 * thread before any screen appears, and [HarnessMovieGate] waits for it off the main thread. Falls back to
 * `/dev/null` (the deterministic load-failure state) if anything fails, instead of crashing.
 *
 * A failure of the encoder itself gets one more attempt. A frame that ran out its deadline doesn't: that is an
 * encoder crawling under load, and a second crawl would carry the harness past the UI test's own wait, trading the
 * reason for a bare timeout.
 */
private fun makeScreenshotSampleMovie(): ScreenshotSampleMovie {
    val attempts = mutableListOf<String>()
    val logger = TurnipLog("ScreenshotHarness")
    for (attempt in 1..2) {
        val started = System.nanoTime()
        try {
            val movie = HarnessMovieFile.movie("ScreenshotSample") { encodeScreenshotSampleMovie(it) }
            val how = if (movie.reused) "reused" else "encoded"
            logger.notice("sample movie $how in ${secondsSince(started)} s")
            return ScreenshotSampleMovie(movie.file, failure = null)
        } catch (e: Exception) {
            attempts += "$e after ${secondsSince(started)} s"
            if ((e as? ScreenshotMovieError)?.isWriterFailure != true) break
        }
    }
    val failure = "sample movie encode failed: " + attempts.joinToString("; then ")
    logger.error(failure)
    return ScreenshotSampleMovie(File("/dev/null"), failure)
}

/**
 * One attempt at the sample movie, start to finish: the fill varies per frame so the encoder emits real (non-skipped)
 * frames, and every frame carries a roll sample at [ScreenshotClipEditorHarness.sampleRollTilt], the way an in-app
 * take carries its own — the editor's Auto rotate then levels the harness clip through the real reader, so the UI test
 * that taps it sees it turn on without a horizon in the picture.
 */
private fun encodeScreenshotSampleMovie(file: File) {
    val fps = 30
    encodeHarnessMovie(
        file = file,
        width = 320,
        height = 568,
        fps = fps,
        frameCount = 6 * fps,
        rollTilt = ScreenshotClipEditorHarness.sampleRollTilt,
    ) { frame, gray ->
        gray.fill((frame % 255).toByte())
    }
}

/** Wall-clock seconds since [startNanos] (`System.nanoTime()`), to a tenth, for the harness movies' logs. */
internal fun secondsSince(startNanos: Long): String =
    String.format(Locale.ROOT, "%.1f", (System.nanoTime() - startNanos) / NANOS_PER_SECOND)

private const val NANOS_PER_SECOND = 1e9

/**
 * Encodes a harness movie into [file]: [frameCount] frames of [width]x[height] at [fps], H.264 through the device's
 * encoder (`MediaCodec`) into an MP4 (`MediaMuxer`) — `AVAssetWriter`'s roles on iOS. Every harness picture is grey:
 * [draw] fills one frame's grey levels into a buffer of one byte per pixel, as the iOS harnesses fill each 32BGRA
 * pixel's four bytes with one value, and they're written as the video-range luma that grey shows, over neutral chroma.
 * With [rollTilt], the movie also carries a [RollTrack] metadata track of that tilt, one sample per frame.
 *
 * Bounded by wall clock throughout ([HarnessMovieOutput]), so an encoder that stalls fails the encode with a reason
 * instead of leaving the harness waiting past every UI test's wait. Throws [ScreenshotMovieError] for what went wrong,
 * or the platform's own exception when the encoder or the file can't even be created.
 */
internal fun encodeHarnessMovie(
    file: File,
    width: Int,
    height: Int,
    fps: Int,
    frameCount: Int,
    rollTilt: Double? = null,
    draw: (frame: Int, gray: ByteArray) -> Unit,
) {
    // A stale file from a killed run, or a failed attempt, is replaced rather than written over.
    file.delete()
    val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
        setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
        setInteger(MediaFormat.KEY_BIT_RATE, HARNESS_MOVIE_BIT_RATE)
        setInteger(MediaFormat.KEY_FRAME_RATE, fps)
        setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
    }
    val encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
    val muxer = try {
        MediaMuxer(file.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
    } catch (e: IOException) {
        encoder.release()
        throw e
    }
    val output = HarnessMovieOutput(encoder, muxer, withRollTrack = rollTilt != null)
    var succeeded = false
    try {
        writerStep("start") {
            encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            encoder.start()
        }
        val gray = ByteArray(width * height)
        for (frame in 0 until frameCount) {
            draw(frame, gray)
            output.appendFrame(frame, CMTime(frame.toLong(), fps).microseconds, gray, width, height)
        }
        output.finish(endFrame = frameCount, endTimeUs = CMTime(frameCount.toLong(), fps).microseconds)
        if (rollTilt != null) output.appendRollSamples(rollTilt, frameCount, fps)
        writerStep("finish") { muxer.stop() }
        succeeded = true
    } finally {
        try {
            encoder.stop()
        } catch (_: IllegalStateException) {
            // An encoder that failed, or never started: the release below is what counts.
        }
        encoder.release()
        try {
            muxer.release()
        } catch (_: IllegalStateException) {
            // A muxer started but never stopped refuses to stop now; the failure already on its way says why.
        }
        if (!succeeded) file.delete()
    }
}

private const val HARNESS_MOVIE_BIT_RATE = 2_000_000

/** How long one poll of the encoder waits, in microseconds. */
private const val ENCODER_POLL_US = 10_000L

/**
 * The per-frame budget for an encoder input to come free. Deliberately generous: on a loaded shared CI runner the
 * encoder can stay busy far longer than on a developer machine, and a healthy one is ready in milliseconds.
 */
private const val INPUT_DEADLINE_NANOS = 15_000_000_000L

/** The budget for the encoder to finish its stream once every frame is in. */
private const val FINISH_DEADLINE_NANOS = 30_000_000_000L

/**
 * A harness movie encoder's two sides: frames in, each waiting on the encoder for at most [INPUT_DEADLINE_NANOS], and
 * encoded frames out to the muxer, which starts once the encoder reports its format (with the roll track added then,
 * when asked: `MediaMuxer` takes no track once started, as `AVAssetWriter` takes no input once writing).
 */
private class HarnessMovieOutput(
    private val encoder: MediaCodec,
    private val muxer: MediaMuxer,
    private val withRollTrack: Boolean,
) {
    private val info = MediaCodec.BufferInfo()
    private var videoTrack = -1
    private var rollTrack = -1
    private var isMuxerStarted = false

    /** Encodes [gray] as frame [frame], presented at [presentationTimeUs]. */
    fun appendFrame(frame: Int, presentationTimeUs: Long, gray: ByteArray, width: Int, height: Int) {
        val index = dequeueInput(frame)
        writerStep("append video frame $frame") {
            // The capacity first: asking for the buffer after the image would invalidate the image.
            val capacity = checkNotNull(encoder.getInputBuffer(index)).capacity()
            val image = encoder.getInputImage(index) ?: throw ScreenshotMovieError.SetupFailed(
                "input image at frame $frame: the encoder takes no YUV images",
            )
            image.fillGray(gray, width, height)
            encoder.queueInputBuffer(index, 0, capacity, presentationTimeUs, 0)
        }
        drain(endOfStream = false)
    }

    /** Ends the stream and writes everything up to its end, waiting at most [FINISH_DEADLINE_NANOS]. */
    fun finish(endFrame: Int, endTimeUs: Long) {
        val index = dequeueInput(endFrame)
        writerStep("finish") {
            encoder.queueInputBuffer(index, 0, 0, endTimeUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
        }
        drain(endOfStream = true)
        if (!isMuxerStarted) {
            throw ScreenshotMovieError.WriterFailed("finish", IllegalStateException("the encoder produced no frames"))
        }
    }

    /**
     * One roll sample per frame, at [tilt]. Written once the frames are in: `MediaMuxer` interleaves its tracks
     * itself, where `AVAssetWriter` needs its inputs advanced together.
     */
    fun appendRollSamples(tilt: Double, frameCount: Int, fps: Int) {
        for (frame in 0 until frameCount) {
            val group = RollTrack.timedGroup(tilt = tilt, start = CMTime(frame.toLong(), fps))
            writerStep("append roll sample $frame") { RollTrack.write(group, muxer, rollTrack) }
        }
    }

    /**
     * An input buffer for frame [frame], draining output while the encoder has none free. Bounded by wall clock, not
     * a poll count, and on the encoder still running: one that failed throws from the poll itself.
     */
    private fun dequeueInput(frame: Int): Int {
        val deadline = System.nanoTime() + INPUT_DEADLINE_NANOS
        while (true) {
            val index = writerStep("video input at frame $frame") { encoder.dequeueInputBuffer(ENCODER_POLL_US) }
            if (index >= 0) return index
            drain(endOfStream = false)
            if (System.nanoTime() >= deadline) throw ScreenshotMovieError.TimedOut(input = "video", frame = frame)
        }
    }

    /** Writes what the encoder has ready; with [endOfStream], waits for and writes everything up to its end. */
    private fun drain(endOfStream: Boolean) {
        val deadline = System.nanoTime() + FINISH_DEADLINE_NANOS
        while (true) {
            val index = writerStep("encoded output") {
                encoder.dequeueOutputBuffer(info, if (endOfStream) ENCODER_POLL_US else 0)
            }
            when {
                index == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                    if (!endOfStream) return
                    if (System.nanoTime() >= deadline) throw ScreenshotMovieError.FinishTimedOut
                }
                index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> startMuxer()
                index >= 0 -> {
                    writeOutput(index)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
                }
            }
        }
    }

    private fun startMuxer() {
        if (isMuxerStarted) {
            throw ScreenshotMovieError.WriterFailed("start", IllegalStateException("the encoder changed its format"))
        }
        videoTrack = addTrack("video") { muxer.addTrack(encoder.outputFormat) }
        if (withRollTrack) rollTrack = addTrack("roll") { muxer.addTrack(RollTrack.makeFormatDescription()) }
        writerStep("start") { muxer.start() }
        isMuxerStarted = true
    }

    private inline fun addTrack(input: String, add: () -> Int): Int = try {
        add()
    } catch (e: IllegalStateException) {
        throw ScreenshotMovieError.SetupFailed("can't add the $input input: ${e.message}")
    } catch (e: IllegalArgumentException) {
        throw ScreenshotMovieError.SetupFailed("can't add the $input input: ${e.message}")
    }

    private fun writeOutput(index: Int) = writerStep("write encoded frame") {
        val buffer = checkNotNull(encoder.getOutputBuffer(index))
        // The codec config (SPS/PPS) travels in the track format the muxer already has.
        val isConfig = info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
        if (info.size > 0 && !isConfig) {
            check(isMuxerStarted) { "the encoder produced a frame before its format" }
            buffer.position(info.offset)
            buffer.limit(info.offset + info.size)
            muxer.writeSampleData(videoTrack, buffer, info)
        }
        encoder.releaseOutputBuffer(index, false)
    }
}

/** One encoder or muxer call, whose platform failure becomes [ScreenshotMovieError.WriterFailed] at [step]. */
private inline fun <T> writerStep(step: String, block: () -> T): T = try {
    block()
} catch (e: IllegalStateException) {
    throw ScreenshotMovieError.WriterFailed(step, e)
} catch (e: IllegalArgumentException) {
    throw ScreenshotMovieError.WriterFailed(step, e)
}

/** The video-range luma (BT.601) of each grey level: what a 32BGRA pixel of that value in every byte shows. */
private val videoRangeLuma = ByteArray(256) { value -> (16 + 219 * value / 255.0).roundToInt().toByte() }

private const val NEUTRAL_CHROMA: Byte = -128 // 128 as an unsigned byte

/** Writes [gray]'s levels into this encoder input image as video-range luma over neutral chroma. */
private fun Image.fillGray(gray: ByteArray, width: Int, height: Int) {
    val row = ByteArray(width)
    for (y in 0 until height) {
        for (x in 0 until width) row[x] = videoRangeLuma[gray[y * width + x].toInt() and 0xFF]
        planes[0].putRow(y, row)
    }
    val chromaWidth = (width + 1) / 2
    val chromaHeight = (height + 1) / 2
    val neutral = ByteArray(chromaWidth) { NEUTRAL_CHROMA }
    for (plane in 1..2) {
        for (y in 0 until chromaHeight) planes[plane].putRow(y, neutral)
    }
}

/** Puts [row] at row [y] of this plane, whatever its strides. */
private fun Image.Plane.putRow(y: Int, row: ByteArray) {
    val buffer = buffer
    if (pixelStride == 1) {
        buffer.position(y * rowStride)
        buffer.put(row)
    } else {
        for (x in row.indices) buffer.put(y * rowStride + x * pixelStride, row[x])
    }
}

/** Why a harness movie couldn't be written, worded for the UI test's failure message. */
internal sealed class ScreenshotMovieError(message: String) : Exception(message) {
    data class SetupFailed(val value: String) : ScreenshotMovieError("setup failed: $value")

    /** An input stayed busy past its per-frame deadline while the encoder was still running. */
    data class TimedOut(val input: String, val frame: Int) :
        ScreenshotMovieError("$input input not ready within 15 s at frame $frame")

    /** Every frame went in, but the encoder didn't finish the stream in time. */
    data object FinishTimedOut : ScreenshotMovieError("writer didn't finish within 30 s")

    /** The encoder or the muxer itself failed, with the platform's exception when it gave one. */
    data class WriterFailed(val step: String, val error: Throwable?) :
        ScreenshotMovieError("writer failed at $step: ${error?.toString() ?: "no error given"}")

    val isWriterFailure: Boolean get() = this is WriterFailed

    /** The description alone, as the iOS error's `description` reads in the failure note. */
    final override fun toString(): String = message.orEmpty()
}

// MARK: - Processing

/**
 * Processing mid-run (`-screenshotProcessing`): the stub runner reports one progress report ("Analyzing frame 400 of
 * 1200") and then holds the run open so the UI test screenshots the progress state — the test runner kills the app
 * before the hold expires. No inference, no model, no video file.
 */
@Composable
internal fun ScreenshotProcessingHarness() {
    ProcessingView(
        video = SelectedVideo(assetIdentifier = "screenshot", asset = devNullAsset, duration = 60.0),
        runner = remember { ScreenshotProcessingRunner() },
        destination = { _, _ -> },
    )
}

/**
 * Processing mid-run with the pose overlay (`-screenshotProcessingPose`): real media (shares
 * [ScreenshotClipEditorHarness]'s sample movie) so the scrub-to-progress and skeleton-overlay feature has an actual
 * displayed frame to land on, unlike `-screenshotProcessing`'s `/dev/null` asset.
 */
@Composable
internal fun ScreenshotProcessingPoseHarness() {
    HarnessMovieGate(movie = { ScreenshotClipEditorHarness.sampleMovie }) { movie ->
        ProcessingView(
            video = SelectedVideo(assetIdentifier = "screenshot", asset = movie.asset, duration = 6.0),
            runner = remember { ScreenshotProcessingPoseRunner() },
            destination = { _, _ -> },
        )
    }
}

/**
 * Scripted [ProcessingRunning] for `-screenshotProcessingPose`: one mid-run report with a stick-figure's worth of
 * keypoints at a fixed timestamp, then holds — same hold-and-let-the-UI-test-kill-it shape as
 * [ScreenshotProcessingRunner].
 */
internal class ScreenshotProcessingPoseRunner : ProcessingRunning {
    override suspend fun run(
        video: SelectedVideo,
        people: PersonMode,
        onProgress: suspend (ProcessingProgress) -> Unit,
    ): ProcessingResult {
        onProgress(
            ProcessingProgress(frame = 40, totalFrames = 90, timestamp = 3.0, skeletons = listOf(sampleKeypoints)),
        )
        delay(60.seconds)
        throw CancellationException("The screenshot run holds until the UI test ends it")
    }

    companion object {
        /**
         * A rough standing pose in frame-normalized (display-orientation) coordinates — enough to show the overlay is
         * landing on the video, not to prove pose accuracy.
         */
        val sampleKeypoints: List<PoseKeypoint> = listOf(
            Triple("nose", 0.5, 0.15), Triple("left_eye", 0.47, 0.14), Triple("right_eye", 0.53, 0.14),
            Triple("left_ear", 0.44, 0.15), Triple("right_ear", 0.56, 0.15),
            Triple("left_shoulder", 0.4, 0.25), Triple("right_shoulder", 0.6, 0.25),
            Triple("left_elbow", 0.35, 0.4), Triple("right_elbow", 0.65, 0.4),
            Triple("left_wrist", 0.32, 0.53), Triple("right_wrist", 0.68, 0.53),
            Triple("left_hip", 0.43, 0.55), Triple("right_hip", 0.57, 0.55),
            Triple("left_knee", 0.42, 0.72), Triple("right_knee", 0.58, 0.72),
            Triple("left_ankle", 0.41, 0.9), Triple("right_ankle", 0.59, 0.9),
        ).map { (name, x, y) -> PoseKeypoint(name = name, y = y.toFloat(), x = x.toFloat(), confidence = 0.9f) }
    }
}

/**
 * Processing's resting state (`-screenshotProcessingIdle`): the picked video filling the screen with no playback
 * chrome, the thin scrub bar, and "Clip it" in the top-trailing corner. `autostart = false`, so nothing runs until the
 * clip list's "Analyze clips" asks; the scripted runner then reports one frame of progress and holds, like
 * `-screenshotProcessing`'s. The destination is the real Clip List, wired the way Home wires it, so the UI test that
 * taps "Clip it" reads the empty state it lands on and drives its "Analyze clips" back to this screen. `popToRoot`
 * puts up a marker instead of closing a cover, so that test can tell "Analyze clips" stayed on Processing rather than
 * leaving for Home.
 */
@Composable
internal fun ScreenshotProcessingIdleHarness() {
    var hasPoppedToRoot by remember { mutableStateOf(false) }
    Box(Modifier.fillMaxSize()) {
        ProcessingView(
            video = SelectedVideo(assetIdentifier = "screenshot", asset = devNullAsset, duration = 60.0),
            runner = remember { ScreenshotProcessingRunner() },
            autostart = false,
            popToRoot = { hasPoppedToRoot = true },
        ) { result, actions ->
            ClipListView(
                items = emptyList(),
                asset = result.asset,
                assetIdentifier = "screenshot",
                duration = 60.0,
                showsNoTricksFound = result.clips.isEmpty() && !result.analysisSkipped,
                popToRoot = actions.popToRoot,
                analyze = actions.analyze,
            )
        }
        if (hasPoppedToRoot) {
            Text(
                text = "Popped to Home",
                modifier = Modifier
                    .align(Alignment.Center)
                    .background(TurnipTheme.colors.red)
                    .padding(16.dp)
                    .testTag(HarnessIdentifier.poppedToRoot),
            )
        }
    }
}

/**
 * Clip List as a camera take that live inference fully covered lands on it with nothing found
 * (`-screenshotClipListCameraEmpty`): the root of the cover, with no Processing screen under it, so no `analyze` — the
 * empty state offers "Clip manually" alone.
 */
@Composable
internal fun ScreenshotClipListCameraEmptyHarness() {
    ClipListView(
        items = emptyList(),
        asset = devNullAsset,
        assetIdentifier = "screenshot",
        duration = 60.0,
        showsNoTricksFound = true,
    )
}

/** Scripted [ProcessingRunning] for the harnesses: one mid-run progress report, then hold. */
private class ScreenshotProcessingRunner : ProcessingRunning {
    override suspend fun run(
        video: SelectedVideo,
        people: PersonMode,
        onProgress: suspend (ProcessingProgress) -> Unit,
    ): ProcessingResult {
        onProgress(ProcessingProgress(frame = 400, totalFrames = 1200))
        delay(60.seconds)
        throw CancellationException("The screenshot run holds until the UI test ends it")
    }
}

// MARK: - Processing swipe-to-browse

/**
 * Processing inside the same page container the app runs it in (`-screenshotProcessingBrowse`): a stand-in Profile
 * page, then a Processing screen pushed over a stand-in Home, wired to three stand-in videos with solid-color posters
 * and the same page-swipe lock `RootTabView` applies (the pager's swipe is off while anything is pushed). The UI test
 * swipes and reads the screen's center color to tell which video landed — and whether the swipe reached the pager
 * instead. The `/dev/null` assets never decode a frame, so the poster under each player is what shows.
 *
 * With [landsBrowse] off (`-browseHeld`), a neighbor's browse starts but never replaces the screen, so a committed
 * swipe stays in flight with the neighbor's poster on screen: the state in which the corner controls' taps must stand
 * down. A tap that didn't would push the (black) clip list or pop to the stand-in Home, and nothing would replace
 * either.
 */
@Composable
internal fun ScreenshotProcessingBrowseHarness(landsBrowse: Boolean = true) {
    // The pushed videos over the stand-in Home, by index into `colors`; the top one shows.
    var path by remember { mutableStateOf(listOf(1)) }
    val pagerState = rememberPagerState(initialPage = MainTab.home.ordinal) { MainTab.entries.size }

    fun neighbor(index: Int): BrowseNeighbor? {
        if (index !in ScreenshotProcessingBrowseHarness.colors.indices) return null
        return BrowseNeighbor(poster = ScreenshotProcessingBrowseHarness.poster(index)) {
            if (landsBrowse) path = path.dropLast(1) + index
            true
        }
    }

    HorizontalPager(
        state = pagerState,
        modifier = Modifier.fillMaxSize(),
        userScrollEnabled = path.isEmpty(),
        beyondViewportPageCount = 1,
        key = { MainTab.entries[it] },
    ) { page ->
        when (MainTab.entries[page]) {
            MainTab.profile -> Box(
                Modifier
                    .fillMaxSize()
                    .background(TurnipTheme.colors.gray)
                    .testTag("profile-stand-in"),
            )
            MainTab.home -> Box(
                Modifier
                    .fillMaxSize()
                    .background(TurnipTheme.colors.background),
            ) {
                val top = path.lastOrNull()
                if (top == null) {
                    Text("Home stand-in", Modifier.align(Alignment.Center))
                } else {
                    // A new screen per video, as the iOS stack's `.id(index)` makes one.
                    key(top) {
                        ProcessingView(
                            video = ScreenshotProcessingBrowseHarness.video(top),
                            autostart = false,
                            poster = ScreenshotProcessingBrowseHarness.poster(top),
                            previous = neighbor(top - 1),
                            next = neighbor(top + 1),
                            // The navigation stack's pop: what the back chevron does with nothing presenting it.
                            onDismiss = { path = path.dropLast(1) },
                            destination = { _, _ -> },
                        )
                    }
                }
            }
        }
    }
}

/** [ScreenshotProcessingBrowseHarness]'s stand-in videos. */
internal object ScreenshotProcessingBrowseHarness {
    /** The stand-ins' poster colors, oldest to newest: systemRed, systemGreen and systemBlue. */
    val colors: List<Color> = listOf(TurnipTheme.colors.red, TurnipTheme.colors.green, TurnipTheme.colors.accent)

    fun video(index: Int): SelectedVideo =
        SelectedVideo(assetIdentifier = "stand-in-$index", asset = devNullAsset, duration = 60.0)

    /** A portrait solid-color poster; the size only matters for its aspect ratio. */
    fun poster(index: Int): PosterLoader = { _ -> solidBitmap(width = 90, height = 160, color = colors[index]) }
}

/** A bitmap of one color. */
private fun solidBitmap(width: Int, height: Int, color: Color): Bitmap =
    createBitmap(width, height).apply { eraseColor(color.toArgb()) }

// MARK: - Home expansion fallback destination

/**
 * [HomeExpansionContainer] in isolation (`-screenshotHomeExpansion`), verifying its fallback-destination math without
 * a real gallery video or a Processing measurement ever arriving — `content` here never reports through
 * `LocalProcessingVideoFrameReporter`, so the measured destination stays unset for the whole run and the fallback is
 * the only thing under test: given a deliberately wide `initialAspectRatio` (16:9 in a portrait window), the flying
 * card should settle into a letterboxed band, never the full screen. A UI test reads the card's own laid-out frame
 * (the `expansion-card` tag) once the opening flight has landed.
 *
 * The thumbnail is 16:9 too, matching `initialAspectRatio`: a mismatched one would overflow the card's clipped box,
 * a confound for a test reading the card's frame.
 */
@Composable
internal fun ScreenshotHomeExpansionHarness() {
    val thumbnail = remember { solidBitmap(width = 16, height = 9, color = TurnipTheme.colors.red) }
    HomeExpansionContainer(
        sourceFrame = { CGRect(x = 20.0, y = 100.0, width = 100.0, height = 100.0) },
        thumbnail = thumbnail,
        initialAspectRatio = CGSize(width = 16.0, height = 9.0),
    ) { _ ->
        Spacer(Modifier.fillMaxSize())
    }
}

// MARK: - Settings

/**
 * Settings (`-screenshotSettings`): the preferences at their defaults, backed by an isolated in-memory store so a
 * screenshot run never reads or writes the app's real stored preferences. Drawn as the whole screen, below the status
 * bar, over the list's own background.
 */
@Composable
internal fun ScreenshotSettingsHarness() {
    Box(
        Modifier
            .fillMaxSize()
            .background(SettingsList.background),
    ) {
        SettingsView(
            settings = settingsHarnessSettings,
            modifier = Modifier.windowInsetsPadding(WindowInsets.safeDrawing),
        )
    }
}

private val settingsHarnessSettings by lazy { TurnipSettingsStore(InMemoryKeyValueStore()) }
