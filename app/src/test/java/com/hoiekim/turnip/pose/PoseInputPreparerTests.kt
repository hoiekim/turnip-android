package com.hoiekim.turnip.pose

import com.hoiekim.turnip.foundation.CGRect
import com.hoiekim.turnip.foundation.CGSize
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer

/**
 * The one preprocess implementation both frame sources feed through. The live path's whole premise is that the
 * camera's native 420v frames can go straight in without a conversion to BGRA, so that is exercised here alongside
 * the file path's BGRA.
 */
class PoseInputPreparerTests {
    private val preparer = PoseInputPreparer(longSide = 256)

    /**
     * A 640x360 frame at a long side of 256 is a 256x160 input: 144 rows of picture, rounded up to 160 with 8 rows of
     * pad above and below.
     */
    @Test
    fun testBGRASourcePacksATensorSizedToTheFrame() {
        val source = makeBuffer(width = 640, height = 360, format = PixelFormat.bgra32)

        val input = preparer.prepare(source)

        assertEquals(CGSize(256.0, 160.0), input.mapping.inputSize)
        assertEquals(256 * 160 * 3, input.tensor.size)
        assertEquals(256.0 / 640, input.mapping.scale, 1e-6)
        assertEquals(0.0, input.mapping.offsetX, 1e-6)
        assertEquals(8.0, input.mapping.offsetY, 1e-6)
        assertEquals(CGRect(0.0, 0.0, 640.0, 360.0), input.mapping.sourceExtent)
    }

    /**
     * The camera's native format, bi-planar (luma, then interleaved CbCr). The renderer handles the planar-to-RGB
     * conversion, and the 32BGRA contract is on the rendered target, not the source.
     */
    @Test
    fun testBiPlanar420vSourceIsAccepted() {
        val source = makeBiPlanar420vBuffer(width = 640, height = 360, luma = 200)

        val input = preparer.prepare(source)

        assertEquals(256 * 160 * 3, input.tensor.size)
        assertEquals(CGRect(0.0, 0.0, 640.0, 360.0), input.mapping.sourceExtent)
        // The letterboxed content is bright and the pad stays black: sample the middle row and a pad row.
        // Video-range luma 200 with neutral chroma converts to a light gray.
        val middle = pixel(input, x = 128, y = 80)
        assertTrue("content row was not rendered from the 420v source", middle.red > 150)
        assertTrue(middle.green > 150)
        assertTrue(middle.blue > 150)
        val pad = pixel(input, x = 128, y = 2)
        assertEquals("letterbox pad must stay zeroed", 0, pad.red)
        assertEquals(0, pad.green)
        assertEquals(0, pad.blue)
    }

    /**
     * The crux of `prepare`'s live-path change: a rotated sensor buffer is uprighted before the letterbox runs, so
     * the mapping (and therefore the frame-normalized keypoints it later inverts) is computed against the rotated
     * dimensions, not the raw sensor ones — matching what the file path already gets from `VideoFrameSampler`'s
     * rotation.
     */
    @Test
    fun testRotationUprightsBeforeLetterboxingSoTheMappingReflectsTheRotatedExtent() {
        val source = makeBuffer(width = 640, height = 360, format = PixelFormat.bgra32)

        val input = preparer.prepare(source, rotationDegrees = 90)

        // 640x360 rotated 90° clockwise is 360x640 — portrait, the same shape a portrait recording's movie connection
        // reports — so the input is portrait too, 160x256, and the letterbox pads left/right, not top/bottom.
        assertEquals(CGRect(0.0, 0.0, 360.0, 640.0), input.mapping.sourceExtent)
        assertEquals(CGSize(160.0, 256.0), input.mapping.inputSize)
        assertEquals(256.0 / 640, input.mapping.scale, 1e-6)
        assertEquals(0.0, input.mapping.offsetY, 1e-6)
        assertEquals(8.0, input.mapping.offsetX, 1e-6)
    }

    /**
     * The mapping alone doesn't pin the render: it is a pure function of the rotated extent and says nothing about
     * whether `prepare` actually rotates before letterboxing rather than after, or rotates at all. This renders real
     * content through the full composition and checks where it lands, so dropping the rotation or reversing the
     * composition order (both silently pass every other test in this file, since none of them fill the source
     * buffer) fail here.
     *
     * Source: 640x360, left half (`x < 320`) bright, right half dark. A 90° clockwise rotation swings the left edge up
     * to become the top edge (`FramePreprocessorTests`' rendered-fixture test pins that direction for a marked corner
     * the same way), so the bright half should land in the top half of the rotated 360x640 frame, then scale 0.4 into
     * the top half of the 160x256 tensor's content rows (`y` 0..<128, at `x` 8..<152 where the letterbox is unpadded
     * — `offsetX` is 8, per the mapping test above). The bottom half (`y` 128..<256) must be dark, and
     * rotating-then-letterboxing (rather than the reverse) is what keeps the content inside the target at all:
     * letterbox-then-rotate would translate it outside the 160x256 buffer entirely, rendering nothing.
     */
    @Test
    fun testRotationRendersContentUprightBeforeLetterboxingNotAfter() {
        val source = makeVerticalSplitBuffer(width = 640, height = 360, brightUntilColumn = 320)

        val input = preparer.prepare(source, rotationDegrees = 90)

        val top = pixel(input, x = 80, y = 40)
        assertEquals("the source's left half must land in the tensor's top half", 255, top.red)
        val bottom = pixel(input, x = 80, y = 210)
        assertEquals("the source's right half must land in the tensor's bottom half", 0, bottom.red)
    }

    @Test
    fun testDegenerateSourceThrowsInsteadOfProducingGeometry() {
        // A 1x1 source is valid; the degenerate case is exercised through the preprocessor's own guard, which
        // `prepare` reaches with the source extent.
        val tiny = makeBuffer(width = 1, height = 1, format = PixelFormat.bgra32)
        preparer.prepare(tiny)
        assertThrows(PoseError::class.java) {
            FramePreprocessor(frameSize = CGSize.zero, longSide = 256).letterboxGeometry(extent = CGRect.zero)
        }
    }

    // Fixtures

    private data class RGB(
        val red: Int,
        val green: Int,
        val blue: Int,
    )

    private fun pixel(input: PoseModelInput, x: Int, y: Int): RGB {
        val offset = (y * input.mapping.inputSize.width.toInt() + x) * 3
        return RGB(
            red = input.tensor[offset].toInt() and 0xFF,
            green = input.tensor[offset + 1].toInt() and 0xFF,
            blue = input.tensor[offset + 2].toInt() and 0xFF,
        )
    }

    private fun makeBuffer(width: Int, height: Int, format: PixelFormat): PixelBuffer =
        PixelBuffer.create(width = width, height = height, pixelFormat = format)

    /**
     * A BGRA buffer bright for `x < brightUntilColumn`, dark everywhere else — full height, so the split is
     * unambiguous under any rotation that swaps width and height.
     */
    private fun makeVerticalSplitBuffer(width: Int, height: Int, brightUntilColumn: Int): PixelBuffer {
        val buffer = makeBuffer(width = width, height = height, format = PixelFormat.bgra32)
        val plane = buffer.planes[0]
        val bytesPerRow = buffer.bytesPerRow
        for (row in 0 until height) {
            for (col in 0 until width) {
                val value = (if (col < brightUntilColumn) 255 else 0).toByte()
                val offset = plane.offset + row * bytesPerRow + col * 4
                plane.buffer.put(offset, value)
                plane.buffer.put(offset + 1, value)
                plane.buffer.put(offset + 2, value)
                plane.buffer.put(offset + 3, 255.toByte())
            }
        }
        return buffer
    }

    /**
     * A video-range bi-planar 4:2:0 buffer (420v, NV12): solid [luma] in the luma plane and neutral chroma (128) in
     * the interleaved CbCr plane, which the Cb and Cr planes read at a pixel stride of 2.
     */
    private fun makeBiPlanar420vBuffer(width: Int, height: Int, luma: Int): PixelBuffer {
        val lumaPlane = ByteBuffer.wrap(ByteArray(width * height) { luma.toByte() })
        val chromaRows = (height + 1) / 2
        val chromaRowBytes = (width + 1) / 2 * 2
        val chromaPlane = ByteBuffer.wrap(ByteArray(chromaRowBytes * chromaRows) { 128.toByte() })
        return PixelBuffer(
            width = width,
            height = height,
            pixelFormat = PixelFormat.yCbCr420VideoRange,
            planes = listOf(
                PixelBuffer.Plane(lumaPlane, offset = 0, rowStride = width, pixelStride = 1),
                PixelBuffer.Plane(chromaPlane, offset = 0, rowStride = chromaRowBytes, pixelStride = 2),
                PixelBuffer.Plane(chromaPlane, offset = 1, rowStride = chromaRowBytes, pixelStride = 2),
            ),
        )
    }
}
