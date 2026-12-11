package com.hoiekim.turnip.cliplist

import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.platform.app.InstrumentationRegistry
import com.hoiekim.turnip.clipeditor.ClipEditorResult
import com.hoiekim.turnip.clipeditor.CropAdjustment
import com.hoiekim.turnip.foundation.CGAffineTransform
import com.hoiekim.turnip.foundation.CGFloat
import com.hoiekim.turnip.foundation.CGSize
import com.hoiekim.turnip.foundation.TimeInterval
import com.hoiekim.turnip.foundation.uuidString
import com.hoiekim.turnip.pose.PoseFrameResult
import com.hoiekim.turnip.pose.PoseKeypoint
import com.hoiekim.turnip.pose.TestVideoWriter
import com.hoiekim.turnip.settings.TurnipSettings
import com.hoiekim.turnip.trickdetection.NormalizedRect
import com.hoiekim.turnip.trickdetection.TrickWindow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import kotlin.math.PI
import kotlin.math.roundToInt

/**
 * The device half of `ClipListTests.swift`: the cases that decode a real video's frames or render a real bitmap. The
 * list and save logic runs on the JVM (`ClipListTests` there).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ClipListTests {
    private val window = TrickWindow(startTime = 2.0, endTime = 5.0)
    private val fullFrame = NormalizedRect(minX = 0f, maxX = 1f, minY = 0f, maxY = 1f)
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val reader get() = MediaClipAssetReader { context }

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
     * A view model over the real video at [url], read with the platform reader, whose `items[0]` is the injected
     * original item followed by [items]. `settingsProvider` is a plain `TurnipSettings()`, as on the JVM.
     */
    private fun makeViewModel(
        items: List<ClipListItem>,
        url: File,
        duration: TimeInterval,
        poseFrames: List<PoseFrameResult> = emptyList(),
    ): ClipListViewModel = ClipListViewModel(
        items = items,
        poseFrames = poseFrames,
        asset = url.toURI(),
        assetIdentifier = "asset-1",
        duration = duration,
        assetReader = reader,
        exportClip = { _, _, _, _ -> File("/tmp/fake.mp4") },
        saveToPhotos = { file, _ -> file.name },
        recordSaved = { emptyList() },
        makeDirectory = { File(context.cacheDir, "turnip-test-${UUID.randomUUID().uuidString}") },
        settingsProvider = { TurnipSettings() },
        announce = { },
        announceAfterScreenChange = { },
    )

    /**
     * No stale thumbnail after an edit: [ClipListViewModel.thumbnail] decodes through the real [ClipThumbnailLoader]
     * against a real one-frame video. The edit changes only `cropRect` (same window, same midpoint, so the seek target
     * is identical both times) to a half-width crop — the decoded image's width is the discriminator: a stale cache
     * hit would keep returning the full-width image, so this passes only when the second call genuinely re-decodes.
     * With no pose analysis the clip holds the whole frame, whose poster is the marker's 9:16 box around the crop
     * rect: 64 wide around the full 64x64 frame, 36 wide around the half-width crop.
     */
    @Test
    fun applyEditorResultInvalidatesTheCachedThumbnail() = runTest {
        val url = TestVideoWriter.writeTestVideo(frameCount = 1, width = 64, height = 64, fps = 30)
        try {
            val item = ClipListItem(window = TrickWindow(startTime = 0.0, endTime = 1.0 / 30), cropRect = fullFrame)
            val viewModel = makeViewModel(items = listOf(item), url = url, duration = 1.0 / 30)
            val target = viewModel.items[1]

            val beforeImage = viewModel.thumbnail(target)
            val before = checkNotNull(beforeImage)
            assertEquals(64, before.width)

            val halfWidth = NormalizedRect(minX = 0f, maxX = 0.5f, minY = 0f, maxY = 1f)
            val result = ClipEditorResult(window = item.window, cropRect = halfWidth)
            viewModel.applyEditorResult(result, target.id)
            val updated = viewModel.items[1]
            assertEquals(halfWidth, updated.cropRect)

            val afterImage = viewModel.thumbnail(updated)
            val after = checkNotNull(afterImage)
            assertEquals(36, after.width)
        } finally {
            url.delete()
        }
    }

    /**
     * A card reads the poster another card decoded without waiting, so a page pushed from its tile opens on it:
     * nothing before the decode, the decoded image after, and nothing once an edit has made it stale.
     */
    @Test
    fun cachedThumbnailIsTheDecodedPosterUntilAnEdit() = runTest {
        val url = TestVideoWriter.writeTestVideo(frameCount = 1, width = 64, height = 64, fps = 30)
        try {
            val item = ClipListItem(window = TrickWindow(startTime = 0.0, endTime = 1.0 / 30), cropRect = fullFrame)
            val viewModel = makeViewModel(items = listOf(item), url = url, duration = 1.0 / 30)
            val target = viewModel.items[1]
            assertNull(viewModel.cachedThumbnail(target))

            val decodedImage = viewModel.thumbnail(target)
            val decoded = checkNotNull(decodedImage)
            assertSame(decoded, viewModel.cachedThumbnail(target))

            viewModel.applyEditorResult(
                ClipEditorResult(
                    window = item.window,
                    cropRect = NormalizedRect(minX = 0f, maxX = 0.5f, minY = 0f, maxY = 1f),
                ),
                target.id,
            )
            assertNull("a stale poster was handed out", viewModel.cachedThumbnail(viewModel.items[1]))
        } finally {
            url.delete()
        }
    }

    // Follow

    /** An athlete crossing the frame left to right, sampled every 0.1 s. */
    private fun crossingAthlete(): List<PoseFrameResult> = (0 until 30).map { index ->
        val x = 0.2f + 0.02f * index.toFloat()
        poseFrame(index = index, hip = x to 0.6f, upperBody = x to 0.3f)
    }

    /**
     * `PoseFixture.frame` (the pose domain's JVM test helper, which an instrumented test can't reach): the hips and
     * upper body confident where given, every other keypoint below the confidence threshold, at the pipeline's stride
     * of 3 over a 30 fps video.
     */
    private fun poseFrame(index: Int, hip: Pair<Float, Float>, upperBody: Pair<Float, Float>): PoseFrameResult {
        val keypoints = PoseKeypoint.names.map { name ->
            when (name) {
                "left_hip", "right_hip" -> PoseKeypoint(name, y = hip.second, x = hip.first, confidence = 0.9f)
                "left_shoulder", "right_shoulder", "nose" ->
                    PoseKeypoint(name, y = upperBody.second, x = upperBody.first, confidence = 0.9f)
                else -> PoseKeypoint(name, y = 0f, x = 0f, confidence = 0.05f)
            }
        }
        return PoseFrameResult(frameIndex = index * 3, timestamp = index * 0.1, keypoints = keypoints)
    }

    /**
     * The poster is cropped where the moving crop is at the poster's moment — a 9:16 rect on this landscape video —
     * rather than to the clip's static full-frame rect.
     */
    @Test
    fun aFollowedClipsPosterIsCroppedToThePath() = runTest {
        val url = TestVideoWriter.writeTestVideo(frameCount = 3 * 30, width = 64, height = 36, fps = 30)
        try {
            val item = ClipListItem(window = TrickWindow(startTime = 0.0, endTime = 3.0), cropRect = fullFrame)
            val viewModel = makeViewModel(
                items = listOf(item),
                url = url,
                duration = 3.0,
                poseFrames = crossingAthlete(),
            )

            val followedPoster = viewModel.thumbnail(viewModel.items[1])
            val cropRectPoster = ClipThumbnailLoader(reader).thumbnail(viewModel.items[1], asset = url.toURI())

            val portrait = checkNotNull(followedPoster)
            val landscape = checkNotNull(cropRectPoster)
            assertTrue(portrait.width < portrait.height)
            assertTrue(landscape.width > landscape.height)
        } finally {
            url.delete()
        }
    }

    // ClipThumbnailLoader.adjustedThumbnail

    /**
     * Pins the canvas mapping [ClipThumbnailLoader.adjustedThumbnail] needs to draw `layerTransform`'s top-left/y-down
     * space correctly. Identity inputs (full-frame crop, no rotation, no adjustment) collapse `layerTransform` to the
     * identity map, so this isolates the drawing from the rotation/crop math `ClipExporterTests` already covers: if
     * the image were drawn flipped, the quadrants would come back swapped top-to-bottom.
     */
    @Test
    fun adjustedThumbnailWithIdentityInputsPreservesQuadrantLayout() {
        val source = quadrantImage()

        val result = checkNotNull(
            ClipThumbnailLoader.adjustedThumbnail(
                image = source,
                naturalSize = CGSize(4.0, 4.0),
                preferredTransform = CGAffineTransform.identity,
                cropRect = fullFrame,
                cropAdjustment = CropAdjustment.identity,
                maxPixelSize = CGSize(100.0, 100.0),
            ),
        )

        assertEquals(4, result.width)
        assertEquals(4, result.height)
        assertQuadrants(
            result,
            topLeft = PixelRGB.red,
            topRight = PixelRGB.green,
            bottomLeft = PixelRGB.blue,
            bottomRight = PixelRGB.white,
        )
    }

    /**
     * A 90°-rotated track plus a partial (displayed right-half) crop — the same discriminating shape as
     * `ClipExporterTests.rotatedTrackCropUsesTheDisplayedSize`, carried through the actual canvas render instead of
     * only the abstract transform. Denormalizing the crop against the encoded (unrotated) size instead of the
     * displayed size would select the wrong source region and this would read blue/white instead of red/green.
     */
    @Test
    fun adjustedThumbnailAppliesRotationAndPartialCropTogether() {
        val source = quadrantImage()
        // A 90°-rotated track's preferredTransform, calibrated for this test's 4x4 naturalSize.
        val rotate90For4x4 = CGAffineTransform(a = 0.0, b = 1.0, c = -1.0, d = 0.0, tx = 4.0, ty = 0.0)
        val displayedRightHalf = NormalizedRect(minX = 0.5f, maxX = 1f, minY = 0f, maxY = 1f)

        val result = checkNotNull(
            ClipThumbnailLoader.adjustedThumbnail(
                image = source,
                naturalSize = CGSize(4.0, 4.0),
                preferredTransform = rotate90For4x4,
                cropRect = displayedRightHalf,
                cropAdjustment = CropAdjustment.identity,
                maxPixelSize = CGSize(100.0, 100.0),
            ),
        )

        assertEquals(2, result.width)
        assertEquals(4, result.height)
        val top = pixel(1, 1, result)
        val bottom = pixel(1, 3, result)
        assertTrue(top.red > 0.5)
        assertTrue(top.green < 0.5)
        assertTrue(bottom.green > 0.5)
        assertTrue(bottom.red < 0.5)
    }

    /**
     * `cropAdjustment` reaching the thumbnail render at all. A 90° `rotationRadians` on top of an untouched full-frame
     * crop rotates the composited transform the exact same way `ClipExportTransform`'s own rotation tests already
     * validate; here it's asserted against [ClipThumbnailLoader.adjustedThumbnail]'s actual pixels, both against the
     * algebraic prediction and directly against the identity-adjustment output, so a no-op that silently drops
     * `cropAdjustment` fails this either way.
     */
    @Test
    fun adjustedThumbnailAppliesCropAdjustmentRotation() {
        val source = quadrantImage()
        val rotated = CropAdjustment(scale = 1.0, rotationRadians = PI / 2, offset = CGSize.zero)

        val identityResult = checkNotNull(
            ClipThumbnailLoader.adjustedThumbnail(
                image = source,
                naturalSize = CGSize(4.0, 4.0),
                preferredTransform = CGAffineTransform.identity,
                cropRect = fullFrame,
                cropAdjustment = CropAdjustment.identity,
                maxPixelSize = CGSize(100.0, 100.0),
            ),
        )
        val rotatedResult = checkNotNull(
            ClipThumbnailLoader.adjustedThumbnail(
                image = source,
                naturalSize = CGSize(4.0, 4.0),
                preferredTransform = CGAffineTransform.identity,
                cropRect = fullFrame,
                cropAdjustment = rotated,
                maxPixelSize = CGSize(100.0, 100.0),
            ),
        )

        assertEquals(4, rotatedResult.width)
        assertEquals(4, rotatedResult.height)
        // Algebraic prediction: rotating the crop 90° about its own center carries the top-left quadrant to top-right,
        // top-right to bottom-right, bottom-right to bottom-left, and bottom-left to top-left.
        assertQuadrants(
            rotatedResult,
            topLeft = PixelRGB.blue,
            topRight = PixelRGB.red,
            bottomLeft = PixelRGB.white,
            bottomRight = PixelRGB.green,
        )
        // Direct discriminator: the same source, window, and crop rect must decode to a visibly different thumbnail
        // once the adjustment is non-identity — a fixture that read the same either way would pass whether or not the
        // adjustment is applied.
        val identityTopLeft = pixel(1, 1, identityResult)
        val rotatedTopLeft = pixel(1, 1, rotatedResult)
        assertNotEquals(identityTopLeft.red > 0.5, rotatedTopLeft.red > 0.5)
    }

    @Test
    fun adjustedThumbnailReturnsNilForADegenerateCropRect() {
        val source = quadrantImage()

        val result = ClipThumbnailLoader.adjustedThumbnail(
            image = source,
            naturalSize = CGSize(4.0, 4.0),
            preferredTransform = CGAffineTransform.identity,
            cropRect = NormalizedRect(minX = 0.5f, maxX = 0.5f, minY = 0f, maxY = 1f),
            cropAdjustment = CropAdjustment.identity,
            maxPixelSize = CGSize(100.0, 100.0),
        )

        assertNull(result)
    }

    // ClipThumbnailLoader.thumbnail

    @Test
    fun thumbnailReturnsNilWhenTheAssetHasNoVideoTrack() = runTest {
        val loader = ClipThumbnailLoader(reader)

        // A real audio-only file: reading it succeeds but finds no video track, so the null comes from the loader's
        // no-video-track guard — not from a decode throw. The card falls back to its placeholder tile; a throw must
        // never reach the view.
        val audioURL = audioOnlyFile()
        // The helper writes the WAV into the cache on every run; clean it up so the test leaves no scratch behind.
        try {
            val result = loader.thumbnail(makeItem(), asset = audioURL.toURI())

            assertNull(result)
        } finally {
            audioURL.delete()
        }
    }

    // Helpers

    /**
     * A minimal but structurally valid WAV (44-byte header, zero samples): the platform parses it as an audio file, so
     * reading its tracks succeeds with no video track.
     */
    private fun audioOnlyFile(): File {
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        header.put("RIFF".toByteArray()).putInt(36).put("WAVE".toByteArray())
        header.put("fmt ".toByteArray()).putInt(16)
        header.putShort(1) // PCM
        header.putShort(1) // mono
        header.putInt(44_100)
        header.putInt(88_200) // byte rate
        header.putShort(2) // block align
        header.putShort(16) // bits per sample
        header.put("data".toByteArray()).putInt(0) // zero samples
        val file = File(context.cacheDir, "${UUID.randomUUID().uuidString}.wav")
        file.writeBytes(header.array())
        return file
    }

    /** A pixel's normalized RGB components. */
    private data class PixelRGB(val red: CGFloat, val green: CGFloat, val blue: CGFloat) {
        companion object {
            val red = PixelRGB(1.0, 0.0, 0.0)
            val green = PixelRGB(0.0, 1.0, 0.0)
            val blue = PixelRGB(0.0, 0.0, 1.0)
            val white = PixelRGB(1.0, 1.0, 1.0)
        }
    }

    /** One pixel of [image], at column [x] and row [y] from the top. */
    private fun pixel(x: Int, y: Int, image: Bitmap): PixelRGB {
        val color = image.getPixel(x, y)
        return PixelRGB(Color.red(color) / 255.0, Color.green(color) / 255.0, Color.blue(color) / 255.0)
    }

    /**
     * Builds a bitmap from explicit rows — `rows[y][x]`, the top row first — so which color sits at which row is
     * pinned by construction rather than by a canvas fill's row order, which this suite never asserts.
     */
    private fun image(rows: List<List<PixelRGB>>): Bitmap {
        val height = rows.size
        val width = rows.first().size
        require(height > 0 && width > 0 && rows.all { it.size == width })
        val colors = IntArray(width * height)
        for ((y, row) in rows.withIndex()) {
            for ((x, pixel) in row.withIndex()) {
                colors[y * width + x] = Color.argb(
                    255,
                    (pixel.red * 255).roundToInt(),
                    (pixel.green * 255).roundToInt(),
                    (pixel.blue * 255).roundToInt(),
                )
            }
        }
        return Bitmap.createBitmap(colors, width, height, Bitmap.Config.ARGB_8888)
    }

    /**
     * A 4x4 test image in four distinguishable quadrants — red (top-left), green (top-right), blue (bottom-left),
     * white (bottom-right) — in `NormalizedRect`'s own space contract (origin top-left, y down), the same space
     * `layerTransform` is computed against.
     */
    private fun quadrantImage(): Bitmap = image(
        listOf(
            listOf(PixelRGB.red, PixelRGB.red, PixelRGB.green, PixelRGB.green),
            listOf(PixelRGB.red, PixelRGB.red, PixelRGB.green, PixelRGB.green),
            listOf(PixelRGB.blue, PixelRGB.blue, PixelRGB.white, PixelRGB.white),
            listOf(PixelRGB.blue, PixelRGB.blue, PixelRGB.white, PixelRGB.white),
        ),
    )

    /**
     * Samples one pixel inside each quadrant of a 4x4-grid image (at 1/4 and 3/4 of each axis, comfortably clear of
     * any resampling at the quadrant boundaries) and asserts it against the expected color, loosely enough to tolerate
     * interpolation but tightly enough that the wrong quadrant's color — the discriminating failure — still fails.
     */
    private fun assertQuadrants(
        image: Bitmap,
        topLeft: PixelRGB,
        topRight: PixelRGB,
        bottomLeft: PixelRGB,
        bottomRight: PixelRGB,
    ) {
        val nearX = image.width / 4
        val farX = 3 * image.width / 4
        val nearY = image.height / 4
        val farY = 3 * image.height / 4
        for ((name, x, y, expected) in listOf(
            Quadrant("topLeft", nearX, nearY, topLeft),
            Quadrant("topRight", farX, nearY, topRight),
            Quadrant("bottomLeft", nearX, farY, bottomLeft),
            Quadrant("bottomRight", farX, farY, bottomRight),
        )) {
            val actual = pixel(x, y, image)
            assertEquals("$name red", expected.red, actual.red, 0.3)
            assertEquals("$name green", expected.green, actual.green, 0.3)
            assertEquals("$name blue", expected.blue, actual.blue, 0.3)
        }
    }

    private data class Quadrant(val name: String, val x: Int, val y: Int, val expected: PixelRGB)
}
