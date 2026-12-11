package com.hoiekim.turnip.clipeditor

import android.graphics.Bitmap
import android.graphics.ImageFormat
import android.hardware.DataSpace
import android.media.ImageWriter
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.media3.common.C
import androidx.media3.common.ColorInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hoiekim.turnip.foundation.CGSize
import com.hoiekim.turnip.media.VideoTrackGeometry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.nio.ByteOrder
import kotlin.math.abs

/**
 * `FollowPreviewTests`' compositor cases that need the GPU and the device's decoders: the frames the editor draws come
 * out upright for every orientation a camera writes, and only an HDR frame is tone mapped. The composition's size is
 * the JVM suite's (`FollowPreviewTests.testTheCompositionDrawsWithinTheCap`).
 *
 * The compositor lives on the main thread, as in the app, so each test runs there.
 */
@RunWith(AndroidJUnit4::class)
class FollowPreviewDeviceTests {
    /**
     * The compositor turns every orientation a camera writes upright: the fixture's sky, drawn over the top of the
     * displayed frame, is at the top of the composed frame, and its ground at the bottom. Android's containers carry a
     * rotation but no mirroring, so iOS's mirrored case has no counterpart.
     */
    @Test
    fun testTheCompositorDrawsEveryOrientationUpright() = runBlocking(Dispatchers.Main) {
        val width = 320
        val height = 180
        for (rotation in listOf(0, 90, 180, 270)) {
            val transform = DeviceEditorMedia.preferredTransform(rotation, width.toDouble(), height.toDouble())
            val file = HorizonVideoFixture.write(tilt = 0.0, width = width, height = height, transform = transform)
            val track = VideoTrackGeometry(CGSize(width.toDouble(), height.toDouble()), transform)
            val player = ExoEditorPlayer(InstrumentationRegistry.getInstrumentation().targetContext)
            val frames = PreviewFrames()
            try {
                frames.attach(player)
                frames.compose(track)
                // A view that comes and goes makes the compositor; with none left, each frame shows as it arrives.
                frames.register()
                frames.unregister()
                player.replaceCurrentItem(file.path)
                player.seekAndWait(0.5)
                val frame = awaitFrame(frames)

                val size = PreviewFrames.renderSize(track)
                assertEquals("$rotation°", size.width.toInt(), frame.width)
                assertEquals("$rotation°", size.height.toInt(), frame.height)
                for ((x, y) in listOf(0.1 to 0.1, 0.9 to 0.1)) {
                    assertTrue("$rotation°: no sky at ($x, $y)", blue(frame, x, y) > 150)
                }
                assertTrue("$rotation°: no ground at the bottom", blue(frame, 0.5, 0.9) < 100)
            } finally {
                frames.release()
                player.release()
                file.delete()
            }
        }
    }

    /** A frame in standard range comes through as it was, untouched by the tone mapping. */
    @Test
    fun testTheCompositorKeepsAStandardRangeFrame() = runBlocking(Dispatchers.Main) {
        val composed = Channel<PreviewCompositorFrame>(Channel.UNLIMITED)
        val compositor = PreviewCompositor(
            colorInfo = { ColorInfo.SDR_BT709_LIMITED },
            presentationTime = { 0.0 },
            onFrame = { composed.trySend(it) },
        )
        try {
            compositor.setRenderSize(CGSize(2.0, 2.0))
            val canvas = compositor.surface.lockHardwareCanvas()
            canvas.drawColor(android.graphics.Color.rgb(85, 85, 85))
            compositor.surface.unlockCanvasAndPost(canvas)
            val frame = withTimeout(5000) { composed.receive() }

            assertFalse(frame.isToneMapped)
            val pixel = frame.bitmap.copy(Bitmap.Config.ARGB_8888, false).getPixel(0, 0)
            assertEquals(85.0, android.graphics.Color.green(pixel).toDouble(), 1.0)
            frame.close()
        } finally {
            compositor.release()
        }
    }

    /**
     * An HLG frame is tone mapped into standard range: a bright HLG grey lands as a grey inside standard range,
     * neither clipped to white nor left as the signal's own value. Needs a GPU that reads the decoded YUV
     * (`GL_EXT_YUV_target`) and a 10-bit writer (API 33's data spaces); skipped elsewhere.
     */
    @Test
    fun testTheCompositorTonemapsAnHDRFrame() = runBlocking(Dispatchers.Main) {
        assumeTrue(Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU)
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return@runBlocking
        val hlg = ColorInfo.Builder()
            .setColorSpace(C.COLOR_SPACE_BT2020)
            .setColorTransfer(C.COLOR_TRANSFER_HLG)
            .setColorRange(C.COLOR_RANGE_LIMITED)
            .build()
        val composed = Channel<PreviewCompositorFrame>(Channel.UNLIMITED)
        val compositor = PreviewCompositor(
            colorInfo = { hlg },
            presentationTime = { 0.0 },
            onFrame = { composed.trySend(it) },
        )
        var writer: ImageWriter? = null
        try {
            compositor.setRenderSize(CGSize(2.0, 2.0))
            writer = runCatching { writeHlgGrey(compositor) }.getOrNull()
            assumeTrue("the device can't write a 10-bit HLG frame", writer != null)
            val frame = withTimeout(5000) { composed.receive() }
            assumeTrue("the GPU can't read the decoded YUV", frame.isToneMapped)

            val pixel = frame.bitmap.copy(Bitmap.Config.ARGB_8888, false).getPixel(0, 0)
            val green = android.graphics.Color.green(pixel)
            assertTrue("tone mapped to $green", green in 100..250)
            assertTrue(abs(android.graphics.Color.red(pixel) - green) < 8)
            assertTrue(abs(android.graphics.Color.blue(pixel) - green) < 8)
            frame.close()
        } finally {
            writer?.close()
            compositor.release()
        }
    }

    /** Waits for the frames' first composed frame and returns it as a software bitmap. */
    private suspend fun awaitFrame(frames: PreviewFrames): Bitmap {
        val deadline = System.nanoTime() + 10_000_000_000L
        while (frames.latest == null && System.nanoTime() < deadline) delay(50)
        val frame = frames.latest
        assertNotNull("no frame composed", frame)
        return frame!!.bitmap.copy(Bitmap.Config.ARGB_8888, false)
    }

    /** The blue channel at (`x`, `y`), as fractions of the frame's size, y down. */
    private fun blue(bitmap: Bitmap, x: Double, y: Double): Int =
        android.graphics.Color.blue(bitmap.getPixel((x * bitmap.width).toInt(), (y * bitmap.height).toInt()))

    /**
     * Queues one 2×2 P010 frame of HLG grey, at about 90 % of the signal, into the compositor's surface. The writer
     * stays open until the frame has been composed: closing it disconnects the frame's producer.
     */
    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private fun writeHlgGrey(compositor: PreviewCompositor): ImageWriter {
        val writer = ImageWriter.newInstance(compositor.surface, 1, ImageFormat.YCBCR_P010)
        try {
            val image = writer.dequeueInputImage()
            image.dataSpace = DataSpace.DATASPACE_BT2020_HLG
            // 10-bit samples in the top bits of 16, little-endian: luma at 90 % of the limited range, chroma at its
            // midpoint.
            val luma = ((64 + (940 - 64) * 0.9).toInt() shl 6).toShort()
            val chroma = (512 shl 6).toShort()
            val y = image.planes[0]
            val yBuffer = y.buffer.order(ByteOrder.LITTLE_ENDIAN)
            for (row in 0 until 2) {
                for (column in 0 until 2) {
                    yBuffer.putShort(row * y.rowStride + column * y.pixelStride, luma)
                }
            }
            val uv = image.planes[1].buffer.order(ByteOrder.LITTLE_ENDIAN)
            uv.putShort(0, chroma)
            uv.putShort(2, chroma)
            writer.queueInputImage(image)
            return writer
        } catch (e: RuntimeException) {
            writer.close()
            throw e
        }
    }
}
