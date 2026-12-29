package com.hoiekim.turnip.app

import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Battery6Bar
import androidx.compose.material.icons.filled.SignalCellular4Bar
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import app.cash.paparazzi.Snapshot
import app.cash.paparazzi.SnapshotHandler
import com.android.resources.Density
import com.android.resources.ScreenOrientation
import com.hoiekim.turnip.R
import com.hoiekim.turnip.clipeditor.*
import com.hoiekim.turnip.cliplist.*
import com.hoiekim.turnip.contribution.*
import com.hoiekim.turnip.designsystem.*
import com.hoiekim.turnip.drafts.*
import com.hoiekim.turnip.foundation.*
import com.hoiekim.turnip.home.*
import com.hoiekim.turnip.media.*
import com.hoiekim.turnip.photos.*
import com.hoiekim.turnip.processing.*
import com.hoiekim.turnip.settings.*
import com.hoiekim.turnip.trickdetection.*
import kotlinx.coroutines.awaitCancellation
import org.junit.Rule
import org.junit.Test
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.File
import java.net.URI
import java.time.Instant
import java.util.concurrent.Executor
import java.util.function.IntConsumer
import javax.imageio.ImageIO

/**
 * The Play listing's graphics (marketing/play-store/README.md), rendered on the JVM: the five phone screenshots, each
 * one of the app's real screens with seeded demo state framed under its caption the way turnip-ios's App Store set is,
 * the store icon from the launcher icon's artwork, and the feature graphic.
 *
 * Not a test: it asserts nothing, and runs only with -Pturnip.playStoreGraphics (marketing/play-store/generate.sh).
 * Each screen renders first at a phone's full resolution, then that image is framed on the listing's canvas, and the
 * framed result is written straight to marketing/play-store/ at full size.
 */
class PlayStoreGraphics {
    private val output = File(checkNotNull(System.getProperty("turnip.playStoreGraphicsDir")) {
        "Run through marketing/play-store/generate.sh, which sets turnip.playStoreGraphicsDir"
    })
    private val repositoryRoot = output.parentFile.parentFile
    private val capture = Capture()

    @get:Rule
    val paparazzi = Paparazzi(
        deviceConfig = PHONE,
        snapshotHandler = capture,
        maxPercentDifference = 0.0,
        // Full size: Paparazzi otherwise scales every image down to 1000 px on its long side.
        useDeviceResolution = true,
    )

    @Test
    fun home() = screenshot("1-home", "Every trick,\nclipped for you", "Pick any session from your gallery.") {
        HomeScene()
    }

    @Test
    fun detect() = screenshot(
        "2-detect",
        "Finds every trick\nin your footage",
        "On-device pose detection finds the action.",
    ) {
        DetectScene()
    }

    @Test
    fun clips() = screenshot("3-clips", "One clip\nper trick", "Dead time trimmed out automatically.") {
        ClipsScene()
    }

    @Test
    fun crop() = screenshot("4-crop", "Cropped to\nthe athlete", "Dead space cropped out automatically.") {
        CropScene()
    }

    @Test
    fun private() = screenshot(
        "5-private",
        "Your video never\nleaves your phone",
        "Analysis runs entirely on-device.",
    ) {
        Box(Modifier.fillMaxSize().background(Color.Black), Alignment.Center) {
            Image(painterResource(R.drawable.launch_logo), contentDescription = null)
        }
    }

    /**
     * The store icon, 512 × 512: the launcher icon's artwork as a launcher shows it — the adaptive icon's 72 dp safe
     * zone of its 108 dp layers, at the densest bucket's resolution — which Play masks to its own shape.
     */
    @Test
    fun icon() {
        val background = paparazzi.context.getColor(R.color.ic_launcher_background)
        val foreground =
            ImageIO.read(File(repositoryRoot, "app/src/main/res/mipmap-xxxhdpi/ic_launcher_foreground.png"))
        val inset = foreground.width / 6 // 18 of 108 dp
        val icon = BufferedImage(ICON_SIZE, ICON_SIZE, BufferedImage.TYPE_INT_ARGB)
        icon.createGraphics().apply {
            setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC)
            setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY)
            color = java.awt.Color(background, true)
            fillRect(0, 0, ICON_SIZE, ICON_SIZE)
            drawImage(
                foreground,
                0, 0, ICON_SIZE, ICON_SIZE,
                inset, inset, foreground.width - inset, foreground.height - inset,
                null,
            )
            dispose()
        }
        ImageIO.write(icon, "png", File(output, "icon-512.png"))
    }

    /** The feature graphic, 1024 × 500: the wordmark and the tagline beside two of the app's screens. */
    @Test
    fun featureGraphic() {
        val detect = renderScreen { DetectScene() }
        val crop = renderScreen { CropScene() }
        val wordmark = ImageIO.read(File(repositoryRoot, "site/assets/wordmark.png")).toBitmap().asImageBitmap()
        capture.target = File(output, "feature-graphic.png")
        paparazzi.unsafeUpdateConfig(deviceConfig = FEATURE)
        paparazzi.snapshot("feature-graphic") { FeatureGraphic(wordmark, detect, crop) }
    }

    // MARK: - Framing

    /** Renders [screen] at the phone's resolution, then frames it under [title] and [subtitle] as [name].png. */
    private fun screenshot(name: String, title: String, subtitle: String, screen: @Composable () -> Unit) {
        val phone = renderScreen(screen)
        capture.target = File(output, "phone/$name.png")
        paparazzi.unsafeUpdateConfig(deviceConfig = CANVAS)
        paparazzi.snapshot(name) { ListingFrame(title, subtitle, phone) }
    }

    /** [screen] as the phone shows it, under a status bar's height of black. */
    private fun renderScreen(screen: @Composable () -> Unit): ImageBitmap {
        paparazzi.unsafeUpdateConfig(deviceConfig = PHONE)
        // A few frames rather than one, so the screens' launched work (a run's first progress report, a thumbnail's
        // decode) lands before the last frame, which is the one kept.
        paparazzi.gif(SCREEN, end = 1_000, fps = 4) {
            TurnipTheme {
                Column(Modifier.fillMaxSize().background(Color.Black)) {
                    Spacer(Modifier.height(STATUS_BAR_HEIGHT))
                    Box(Modifier.fillMaxWidth().weight(1f)) { screen() }
                }
            }
        }
        return checkNotNull(capture.screen).toBitmap().asImageBitmap()
    }

    private fun BufferedImage.toBitmap(): Bitmap {
        val pixels = getRGB(0, 0, width, height, null, 0, width)
        return Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
    }

    /**
     * Where a snapshot goes: a screen render is kept in memory for the framing pass, and a framed one is written,
     * opaque, to [target]. Paparazzi's own snapshot store scales images down, so nothing goes through it.
     */
    private class Capture : SnapshotHandler {
        var screen: BufferedImage? = null
        var target: File? = null

        override fun newFrameHandler(snapshot: Snapshot, frameCount: Int, fps: Int) =
            object : SnapshotHandler.FrameHandler {
                override fun handle(image: BufferedImage) {
                    if (snapshot.name == SCREEN) {
                        screen = image
                        return
                    }
                    val file = checkNotNull(target)
                    file.parentFile.mkdirs()
                    val opaque = BufferedImage(image.width, image.height, BufferedImage.TYPE_INT_RGB)
                    opaque.createGraphics().apply { drawImage(image, 0, 0, null); dispose() }
                    ImageIO.write(opaque, "png", file)
                }

                override fun close() {}
            }

        override fun close() {}
    }

    private companion object {
        const val SCREEN = "screen"

        /** The phone the screens render on: 1080 × 2340 at 440 dpi. */
        val PHONE = DeviceConfig.PIXEL_5

        /** The listing's screenshot canvas: 1080 × 1920, 9:16, inside Play's 2:1 limit. */
        val CANVAS = DeviceConfig.PIXEL_5.copy(screenHeight = 1920)

        /** The feature graphic, 1024 × 500, one dp to the pixel. */
        val FEATURE = DeviceConfig.PIXEL_5.copy(
            screenWidth = 1024,
            screenHeight = 500,
            xdpi = 160,
            ydpi = 160,
            density = Density.MEDIUM,
            orientation = ScreenOrientation.LANDSCAPE,
        )

        const val ICON_SIZE = 512

        /** The status bar the framed screens draw, which Paparazzi's window has none of. */
        val STATUS_BAR_HEIGHT = 30.dp
    }

    // MARK: - Scenes

    @Composable
    private fun HomeScene() {
        val viewModel = remember { homeLibrary() }
        HomeNavigationBar(viewModel = viewModel, showSettings = {}, isScrolled = false, showsModeToggle = true) {
            VideoGalleryView(
                viewModel = viewModel,
                hiddenAssetIdentifier = null,
                onCameraTapped = {},
                onTileTapped = { _, _ -> },
                onDraftTapped = { _, _ -> },
                onThumbnailLoaded = { _, _ -> },
            )
        }
    }

    private fun homeLibrary(): VideoLibraryViewModel {
        val assets = HOME_DURATIONS.mapIndexed { index, duration ->
            MediaAsset(
                localIdentifier = "demo-${index + 1}",
                contentUri = MediaAsset.contentUriFor("demo-${index + 1}"),
                creationDate = Instant.parse("2026-11-01T12:00:00Z").minusSeconds(index * 86_400L),
                duration = duration.toDouble(),
                pixelWidth = 1080,
                pixelHeight = 1920,
            )
        }
        val library = object : PhotoLibrary by FakePhotoLibrary() {
            override fun fetchAssets(options: MediaFetchOptions): MediaFetchResult = ListFetchResult(assets)
        }
        val images = object : StubImageManager() {
            override fun requestImage(
                asset: MediaAsset,
                targetSize: CGSize,
                contentMode: ImageContentMode,
                options: ImageRequestOptions?,
                resultHandler: (Bitmap?, ImageRequestInfo?) -> Unit,
            ): Int {
                val index = asset.localIdentifier.removePrefix("demo-").toInt()
                resultHandler(demo("home-%02d.jpg".format(index)), null)
                return index
            }
        }
        return VideoLibraryViewModel(
            library = library,
            authorization = PhotoLibraryAuthorization.Authorized,
            drafts = DraftStore(directory = null, readDuration = { null }),
            thumbnails = ThumbnailLoader(images),
        ).also { it.reload() }
    }

    @Composable
    private fun DetectScene() {
        // The player Processing builds finds nothing to play here, and would not be built at all without this.
        CompositionLocalProvider(LocalContext provides PlayerHostContext(LocalContext.current)) {
            DetectProcessing()
        }
    }

    @Composable
    private fun DetectProcessing() {
        ProcessingView(
            video = SelectedVideo(
                assetIdentifier = "demo",
                asset = AVURLAsset(URI("file:///demo.mp4")),
                duration = 12.1,
            ),
            runner = HeldRun(ProcessingProgress(frame = 215, totalFrames = 362)),
            initialPoster = demo("detect.jpg"),
            destination = { _, _ -> },
        )
    }

    /**
     * The renderer's context, with the two services ExoPlayer reaches for at construction answered as a device without
     * them would: layoutlib implements neither, and throws.
     */
    private class PlayerHostContext(base: Context) : ContextWrapper(base) {
        override fun getApplicationContext(): Context = this

        override fun getSystemService(name: String): Any? =
            if (name == Context.MEDIA_METRICS_SERVICE) null else super.getSystemService(name)

        override fun registerDeviceIdChangeListener(executor: Executor, listener: IntConsumer) {}

        override fun unregisterDeviceIdChangeListener(listener: IntConsumer) {}
    }

    /** A run that reports [progress] and then holds, as the screenshot harness's runners do. */
    private class HeldRun(private val progress: ProcessingProgress) : ProcessingRunning {
        override suspend fun run(
            video: SelectedVideo,
            people: PersonMode,
            onProgress: suspend (ProcessingProgress) -> Unit,
        ): ProcessingResult {
            onProgress(progress)
            awaitCancellation()
        }
    }

    /** Signed out of the farm, with no device keychain to read a session from. */
    private val signedOut = FarmAccount(client = null, credentials = FarmCredentials(MemorySecrets()))

    @Composable
    private fun ClipsScene() {
        val windows = listOf(2.0 to 6.7, 9.0 to 14.5, 17.0 to 21.9, 25.0 to 30.4)
        ClipListView(
            items = windows.map { (start, end) ->
                ClipListItem(
                    window = TrickWindow(startTime = start, endTime = end),
                    cropRect = NormalizedRect(minX = 0f, maxX = 1f, minY = 0f, maxY = 1f),
                )
            },
            asset = AVURLAsset(URI("file:///demo.mp4")),
            assetIdentifier = "demo",
            duration = 32.0,
            loader = ClipThumbnailLoader(DemoClipReader(windows.map { it.first })),
            account = signedOut,
            outbox = ContributionOutbox(
                account = signedOut,
                settings = TurnipSettingsStore(defaults = InMemoryKeyValueStore()),
                store = ContributionOutboxStore(directory = null),
                savedClip = { null },
                vocabulary = { TrickVocabulary.seed },
            ),
        )
    }

    /** The clip list's source video: each clip's frame is one of the demo clip stills, by the clip's time. */
    private inner class DemoClipReader(private val starts: List<TimeInterval>) : ClipAssetReader {
        override suspend fun duration(asset: URI): TimeInterval = 32.0

        override suspend fun videoTrack(asset: URI) = ClipVideoTrack(
            naturalSize = CGSize(333.0, 368.0),
            preferredTransform = CGAffineTransform.identity,
            nominalFrameRate = 30f,
            minFrameDuration = CMTime(1, 30),
        )

        override suspend fun frame(asset: URI, time: TimeInterval, tolerance: TimeInterval, maxPixelSize: CGSize) =
            demo("clip-${starts.indexOfLast { it <= time } + 1}.jpg")
    }

    @Composable
    private fun CropScene() {
        val viewModel = remember {
            ClipEditorViewModel(
                source = ClipEditorSource(
                    window = TrickWindow(startTime = 11.3, endTime = 16.8),
                    // 9:16 about the athlete, as detection crops: 626 × 1113 of the still's 894 × 1195.
                    cropRect = NormalizedRect(minX = 0.17f, maxX = 0.87f, minY = 0.035f, maxY = 0.965f),
                    // Held on the crop rect, which fills the marker: the framing the editor opens a detected clip on.
                    followCrop = FollowCrop(
                        keyframes = emptyList(),
                        resting = FollowFraming(center = CGPoint(465.0, 597.5), scale = 1.0, rotationRadians = 0.0),
                        isAutoFollow = false,
                    ),
                    asset = "file:///demo.mp4",
                    poseFrames = emptyList(),
                ),
                levelingRotation = { _, _ -> null },
                mayAutoplayLoops = { false },
                announce = {},
                player = FakeEditorPlayer(),
                media = DemoEditorMedia,
            ).also { it.previewFrames.showStill(demo("editor.jpg"), time = 13.0) }
        }
        ClipEditorView(viewModel = viewModel, onCommit = {})
    }

    /** The editor's source video: the demo editor still's size, twenty seconds long. */
    private object DemoEditorMedia : EditorMedia {
        override suspend fun mediaInfo(asset: String) = EditorMediaInfo(
            duration = 20.0,
            naturalSize = CGSize(894.0, 1195.0),
            preferredTransform = CGAffineTransform.identity,
            frameRate = 30.0,
        )

        override suspend fun frameTimes(asset: String, range: ClosedFloatingPointRange<Double>): VideoFrameTimes? = null
    }

    private fun demo(name: String): Bitmap =
        checkNotNull(javaClass.getResourceAsStream("/demo/$name")) { "no demo/$name" }.use(BitmapFactory::decodeStream)
}

/** Home's tiles' durations, in seconds: the ones the App Store screenshot's tiles show. */
private val HOME_DURATIONS = listOf(48, 20, 17, 17, 20, 50, 36, 15, 12, 14, 22, 20, 53, 16, 22)

/**
 * The brand's dark ground, as turnip-ios's App Store set has it: near-black, a pink glow from the top right and a
 * faint green one from the left, the turnip's two colors.
 */
private fun Modifier.brandGround(pinkCenter: Offset, pinkRadius: Float, greenCenter: Offset, greenRadius: Float) =
    background(Color(0xFF0B0B0D))
        .background(Brush.radialGradient(listOf(Color(0x99A0306E), Color.Transparent), pinkCenter, pinkRadius))
        .background(Brush.radialGradient(listOf(Color(0x40216B3C), Color.Transparent), greenCenter, greenRadius))

/** The listing frame: a caption over the phone, on the brand's dark ground. */
@Composable
private fun ListingFrame(title: String, subtitle: String, phone: ImageBitmap) {
    Box(
        Modifier
            .fillMaxSize()
            .brandGround(Offset(820f, -120f), 900f, Offset(-120f, 1250f), 700f),
    ) {
        Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
            Spacer(Modifier.height(40.dp))
            Text(
                title,
                color = Color.White,
                fontSize = 32.sp,
                lineHeight = 36.sp,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(8.dp))
            Text(subtitle, color = Color(0xFFA9A9B0), fontSize = 14.sp, textAlign = TextAlign.Center)
            Spacer(Modifier.height(24.dp))
            PhoneMockup(phone, width = 268.dp)
        }
    }
}

/** The feature graphic: the wordmark and tagline on the left, two phones rising from the bottom edge on the right. */
@Composable
private fun FeatureGraphic(wordmark: ImageBitmap, back: ImageBitmap, front: ImageBitmap) {
    Box(
        Modifier
            .fillMaxSize()
            .brandGround(Offset(900f, -80f), 620f, Offset(-60f, 520f), 480f),
    ) {
        Column(
            Modifier.align(Alignment.CenterStart).padding(start = 64.dp).width(470.dp),
            verticalArrangement = Arrangement.Center,
        ) {
            Image(
                wordmark,
                contentDescription = "Turnip",
                modifier = Modifier.width(330.dp),
                filterQuality = FilterQuality.High,
            )
            Spacer(Modifier.height(26.dp))
            Text(
                "Every trick, clipped for you.",
                color = Color.White,
                fontSize = 34.sp,
                lineHeight = 40.sp,
                fontWeight = FontWeight.Bold,
            )
            Spacer(Modifier.height(10.dp))
            Text(
                "Finds every trick in your videos, right on your phone.",
                color = Color(0xFFA9A9B0),
                fontSize = 18.sp,
                lineHeight = 24.sp,
            )
        }
        Box(Modifier.align(Alignment.TopStart).offset(x = 640.dp, y = 70.dp)) { PhoneMockup(back, width = 200.dp) }
        Box(Modifier.align(Alignment.TopStart).offset(x = 790.dp, y = 120.dp)) { PhoneMockup(front, width = 200.dp) }
    }
}

/** [screen] in a phone's bezel, with a status bar drawn over its top. */
@Composable
private fun PhoneMockup(screen: ImageBitmap, width: Dp) {
    val bezel = 7.dp
    val screenWidth = width - bezel * 2
    val screenHeight = screenWidth * (screen.height.toFloat() / screen.width)
    Box(
        Modifier
            .size(width, screenHeight + bezel * 2)
            .clip(RoundedCornerShape(42.dp))
            .background(Color(0xFF1A1A1C))
            .border(1.5.dp, Color(0xFF3A3A3E), RoundedCornerShape(42.dp))
            .padding(bezel),
    ) {
        Box(Modifier.fillMaxSize().clip(RoundedCornerShape(35.dp))) {
            Image(
                screen,
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.FillBounds,
                filterQuality = FilterQuality.High,
            )
            StatusBar(screenWidth)
        }
    }
}

@Composable
private fun BoxScope.StatusBar(screenWidth: Dp) {
    val scale = screenWidth / PHONE_WIDTH
    Row(
        Modifier
            .align(Alignment.TopCenter)
            .fillMaxWidth()
            .height(30.dp * scale)
            .padding(horizontal = 34.dp * scale),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text("9:41", color = Color.White, fontSize = (14 * scale).sp, fontWeight = FontWeight.SemiBold)
        Row(horizontalArrangement = Arrangement.spacedBy(3.dp * scale)) {
            val icon = Modifier.size(15.dp * scale)
            Icon(Icons.Filled.Wifi, null, icon, tint = Color.White)
            Icon(Icons.Filled.SignalCellular4Bar, null, icon, tint = Color.White)
            Icon(Icons.Filled.Battery6Bar, null, icon, tint = Color.White)
        }
    }
}

/** The phone's width in dp (1080 px at 440 dpi), against which the status bar is scaled into the mockup. */
private val PHONE_WIDTH = 392.7.dp
