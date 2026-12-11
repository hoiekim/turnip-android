package com.hoiekim.turnip.pose

import java.nio.ByteBuffer
import kotlin.math.roundToInt

/**
 * Core Video's `CVPixelBuffer`, reduced to what the pose path reads and writes: a frame's pixels as planes of bytes
 * with their strides. The letterbox render, the RGB packing and the torso-colour reads are plain Kotlin over it, so
 * JVM tests feed them synthetic frames exactly as the iOS tests build `CVPixelBuffer`s; the platform wraps a decoded
 * `android.media.Image` (no copy) or a `Bitmap` in one (`PixelBufferAndroid.kt`).
 *
 * Rows run top-down in memory, as a `CVPixelBuffer`'s do. An interleaved format ([PixelFormat.bgra32],
 * [PixelFormat.rgba32]) has one plane with four bytes a pixel; a Y′CbCr 4:2:0 format has three, luma at full size
 * and Cb, Cr at half size each way (rounded up), each with its own row and pixel stride — the shape of Android's
 * `YUV_420_888`, which covers planar (I420), semi-planar (NV12, NV21, the camera's native 420v) and the high bytes
 * of 10-bit P010 alike.
 *
 * A buffer handed to a consumer is only read; one wrapping a codec's or the camera's memory is valid only until
 * its producer recycles it, which is why the sampler hands over copies ([rotatedCopy]) and the live path reduces a
 * frame to a [PoseModelInput] before letting go of it, as on iOS.
 */
class PixelBuffer(
    val width: Int,
    val height: Int,
    val pixelFormat: PixelFormat,
    val planes: List<Plane>,
    /** How luma and chroma combine into RGB: `kCVImageBufferYCbCrMatrixKey`'s counterpart. Unused for RGB formats. */
    val yCbCrMatrix: YCbCrMatrix = YCbCrMatrix.itu601,
) {
    /** One plane: the byte of pixel (x, y) is at `offset + y * rowStride + x * pixelStride` in [buffer]. */
    class Plane(val buffer: ByteBuffer, val offset: Int = 0, val rowStride: Int, val pixelStride: Int) {
        internal fun byteAt(x: Int, y: Int): Int = buffer.get(offset + y * rowStride + x * pixelStride).toInt() and 0xFF
    }

    init {
        require(width > 0 && height > 0) { "A pixel buffer is at least 1x1, got ${width}x$height" }
        require(planes.size == pixelFormat.planeCount) {
            "$pixelFormat has ${pixelFormat.planeCount} planes, got ${planes.size}"
        }
        planes.forEachIndexed { index, plane ->
            val planeWidth = planeWidth(index)
            val planeHeight = planeHeight(index)
            val lastByte = plane.offset + (planeHeight - 1) * plane.rowStride + (planeWidth - 1) * plane.pixelStride +
                (if (pixelFormat.isYCbCr) 0 else BYTES_PER_INTERLEAVED_PIXEL - 1)
            require(plane.offset >= 0 && lastByte < plane.buffer.limit()) {
                "Plane $index of a ${width}x$height $pixelFormat buffer needs ${lastByte + 1} bytes, has " +
                    "${plane.buffer.limit()}"
            }
        }
    }

    /** `CVPixelBufferGetBytesPerRow`: the first plane's row stride. */
    val bytesPerRow: Int get() = planes[0].rowStride

    /** The width of plane [index] in samples: chroma planes are half the frame's, rounded up. */
    fun planeWidth(index: Int): Int = if (pixelFormat.isYCbCr && index > 0) (width + 1) / 2 else width

    fun planeHeight(index: Int): Int = if (pixelFormat.isYCbCr && index > 0) (height + 1) / 2 else height

    /**
     * The pixel at ([x], [y]) as `0xAARRGGBB`, converted from Y′CbCr with [yCbCrMatrix] where the buffer holds it
     * (nearest chroma sample). Interleaved formats report their stored alpha, Y′CbCr ones are opaque.
     */
    fun argb(x: Int, y: Int): Int = when (pixelFormat) {
        PixelFormat.bgra32 -> {
            val plane = planes[0]
            val base = plane.offset + y * plane.rowStride + x * plane.pixelStride
            val b = plane.buffer.get(base).toInt() and 0xFF
            val g = plane.buffer.get(base + 1).toInt() and 0xFF
            val r = plane.buffer.get(base + 2).toInt() and 0xFF
            val a = plane.buffer.get(base + 3).toInt() and 0xFF
            (a shl 24) or (r shl 16) or (g shl 8) or b
        }
        PixelFormat.rgba32 -> {
            val plane = planes[0]
            val base = plane.offset + y * plane.rowStride + x * plane.pixelStride
            val r = plane.buffer.get(base).toInt() and 0xFF
            val g = plane.buffer.get(base + 1).toInt() and 0xFF
            val b = plane.buffer.get(base + 2).toInt() and 0xFF
            val a = plane.buffer.get(base + 3).toInt() and 0xFF
            (a shl 24) or (r shl 16) or (g shl 8) or b
        }
        PixelFormat.yCbCr420VideoRange, PixelFormat.yCbCr420FullRange -> {
            val luma = planes[0].byteAt(x, y)
            val cb = planes[1].byteAt(x / 2, y / 2)
            val cr = planes[2].byteAt(x / 2, y / 2)
            conversion.argb(luma, cb, cr)
        }
    }

    private val conversion: YCbCrConversion by lazy {
        YCbCrConversion(yCbCrMatrix, isVideoRange = pixelFormat == PixelFormat.yCbCr420VideoRange)
    }

    /**
     * A compact copy turned [clockwiseDegrees] clockwise (a multiple of 90; anything else copies unturned), of the
     * [cropLeft], [cropTop], [cropWidth] × [cropHeight] part of this buffer. What the sampler hands its handler: the
     * decoder's frame uprighted the way the iOS composition renders it through the track's `preferredTransform`,
     * in memory of its own so the codec can have its buffer back. The copy keeps the format (Y′CbCr comes out
     * planar), so the exact quarter turns move bytes without resampling.
     */
    fun rotatedCopy(
        clockwiseDegrees: Int,
        cropLeft: Int = 0,
        cropTop: Int = 0,
        cropWidth: Int = width,
        cropHeight: Int = height,
    ): PixelBuffer {
        require(cropLeft >= 0 && cropTop >= 0 && cropWidth > 0 && cropHeight > 0) { "Empty crop" }
        require(cropLeft + cropWidth <= width && cropTop + cropHeight <= height) { "Crop outside the buffer" }
        val turn = (clockwiseDegrees % 360 + 360) % 360
        val quarterTurns = if (turn % 90 == 0) turn / 90 else 0
        val swaps = quarterTurns % 2 == 1
        val outWidth = if (swaps) cropHeight else cropWidth
        val outHeight = if (swaps) cropWidth else cropHeight
        val result = create(outWidth, outHeight, pixelFormat, yCbCrMatrix)
        val bytesPerSample = if (pixelFormat.isYCbCr) 1 else BYTES_PER_INTERLEAVED_PIXEL
        for (index in planes.indices) {
            val chroma = pixelFormat.isYCbCr && index > 0
            val sourceLeft = if (chroma) cropLeft / 2 else cropLeft
            val sourceTop = if (chroma) cropTop / 2 else cropTop
            val regionWidth = minOf(if (chroma) (cropWidth + 1) / 2 else cropWidth, planeWidth(index) - sourceLeft)
            val regionHeight = minOf(if (chroma) (cropHeight + 1) / 2 else cropHeight, planeHeight(index) - sourceTop)
            copyRotated(
                source = planes[index],
                sourceLeft = sourceLeft,
                sourceTop = sourceTop,
                regionWidth = regionWidth,
                regionHeight = regionHeight,
                quarterTurns = quarterTurns,
                bytesPerSample = bytesPerSample,
                destination = result.planes[index],
                destinationWidth = result.planeWidth(index),
                destinationHeight = result.planeHeight(index),
            )
        }
        return result
    }

    companion object {
        internal const val BYTES_PER_INTERLEAVED_PIXEL = 4

        /**
         * `CVPixelBufferCreate`: a buffer of its own, every byte zero, rows packed (no padding), Y′CbCr planar.
         * Unlike Core Video's allocation this one is always cleared, which `FramePreprocessor.zeroFill` still
         * states explicitly for the letterbox pad.
         */
        fun create(
            width: Int,
            height: Int,
            pixelFormat: PixelFormat = PixelFormat.bgra32,
            yCbCrMatrix: YCbCrMatrix = YCbCrMatrix.itu601,
        ): PixelBuffer {
            require(width > 0 && height > 0) { "A pixel buffer is at least 1x1, got ${width}x$height" }
            val planes = if (pixelFormat.isYCbCr) {
                val chromaWidth = (width + 1) / 2
                val chromaHeight = (height + 1) / 2
                listOf(
                    Plane(ByteBuffer.wrap(ByteArray(width * height)), rowStride = width, pixelStride = 1),
                    Plane(ByteBuffer.wrap(ByteArray(chromaWidth * chromaHeight)), 0, chromaWidth, pixelStride = 1),
                    Plane(ByteBuffer.wrap(ByteArray(chromaWidth * chromaHeight)), 0, chromaWidth, pixelStride = 1),
                )
            } else {
                val rowBytes = width * BYTES_PER_INTERLEAVED_PIXEL
                listOf(
                    Plane(
                        ByteBuffer.wrap(ByteArray(rowBytes * height)),
                        rowStride = rowBytes,
                        pixelStride = BYTES_PER_INTERLEAVED_PIXEL,
                    ),
                )
            }
            return PixelBuffer(width, height, pixelFormat, planes, yCbCrMatrix)
        }

        /**
         * `CVPixelBufferCreateWithBytes`: an interleaved buffer over the caller's [bytes], whose rows are
         * [bytesPerRow] apart — padding included, as the caller chose it.
         */
        fun withBytes(
            width: Int,
            height: Int,
            bytes: ByteArray,
            bytesPerRow: Int,
            pixelFormat: PixelFormat = PixelFormat.bgra32,
        ): PixelBuffer {
            require(!pixelFormat.isYCbCr) { "withBytes wraps one interleaved plane; $pixelFormat is planar" }
            val plane = Plane(ByteBuffer.wrap(bytes), 0, bytesPerRow, pixelStride = BYTES_PER_INTERLEAVED_PIXEL)
            return PixelBuffer(width, height, pixelFormat, listOf(plane))
        }

        @Suppress("LongParameterList")
        private fun copyRotated(
            source: Plane,
            sourceLeft: Int,
            sourceTop: Int,
            regionWidth: Int,
            regionHeight: Int,
            quarterTurns: Int,
            bytesPerSample: Int,
            destination: Plane,
            destinationWidth: Int,
            destinationHeight: Int,
        ) {
            val out = destination.buffer.array()
            val rowStride = source.rowStride
            val pixelStride = source.pixelStride
            val base = source.offset + sourceTop * rowStride + sourceLeft * pixelStride
            // Where destination column 0 of row `y` reads from, and how far each next column steps, per turn:
            // 90° reads the source's column `y` bottom-up, 270° its column `width - 1 - y` top-down.
            val rows = minOf(destinationHeight, if (quarterTurns % 2 == 1) regionWidth else regionHeight)
            val columns = minOf(destinationWidth, if (quarterTurns % 2 == 1) regionHeight else regionWidth)
            val step = when (quarterTurns) {
                1 -> -rowStride
                2 -> -pixelStride
                3 -> rowStride
                else -> pixelStride
            }
            val sourceBuffer = source.buffer
            for (y in 0 until rows) {
                var index = when (quarterTurns) {
                    1 -> base + (regionHeight - 1) * rowStride + y * pixelStride
                    2 -> base + (regionHeight - 1 - y) * rowStride + (regionWidth - 1) * pixelStride
                    3 -> base + (regionWidth - 1 - y) * pixelStride
                    else -> base + y * rowStride
                }
                var outIndex = destination.offset + y * destination.rowStride
                if (quarterTurns == 0 && pixelStride == bytesPerSample) {
                    // A straight run of bytes: one bulk read rather than a byte at a time.
                    sourceBuffer.duplicate().apply { position(index) }.get(out, outIndex, columns * bytesPerSample)
                    continue
                }
                for (x in 0 until columns) {
                    for (byte in 0 until bytesPerSample) {
                        out[outIndex + byte] = sourceBuffer.get(index + byte)
                    }
                    index += step
                    outIndex += bytesPerSample
                }
            }
        }
    }
}

/** The pixel layouts a [PixelBuffer] holds: `kCVPixelFormatType_*`'s counterparts. */
enum class PixelFormat(val planeCount: Int, val isYCbCr: Boolean) {
    /** `kCVPixelFormatType_32BGRA`: what the letterbox renders and `FramePreprocessor.packRGB` reads. */
    bgra32(1, false),

    /** A `Bitmap`'s `ARGB_8888` as it lies in memory. */
    rgba32(1, false),

    /** Y′CbCr 4:2:0, luma 16–235 and chroma 16–240: `420YpCbCr8BiPlanarVideoRange`, and most decoders' output. */
    yCbCr420VideoRange(3, true),

    /** Y′CbCr 4:2:0 over the full 0–255: `420YpCbCr8BiPlanarFullRange`. */
    yCbCr420FullRange(3, true),
}

/** The Y′CbCr → RGB matrices a frame may be encoded with, by their luma coefficients (Kr, Kb). */
enum class YCbCrMatrix(val redCoefficient: Float, val blueCoefficient: Float) {
    itu601(0.299f, 0.114f),
    itu709(0.2126f, 0.0722f),
    itu2020(0.2627f, 0.0593f),
}

/** One matrix and range's conversion, its coefficients worked out once. */
internal class YCbCrConversion(matrix: YCbCrMatrix, isVideoRange: Boolean) {
    private val lumaScale = if (isVideoRange) 255f / 219f else 1f
    private val lumaOffset = if (isVideoRange) 16 else 0
    private val chromaScale = if (isVideoRange) 255f / 224f else 1f
    private val redFromCr: Float
    private val greenFromCb: Float
    private val greenFromCr: Float
    private val blueFromCb: Float

    init {
        val kr = matrix.redCoefficient
        val kb = matrix.blueCoefficient
        val kg = 1 - kr - kb
        redFromCr = 2 * (1 - kr) * chromaScale
        blueFromCb = 2 * (1 - kb) * chromaScale
        greenFromCb = 2 * kb * (1 - kb) / kg * chromaScale
        greenFromCr = 2 * kr * (1 - kr) / kg * chromaScale
    }

    fun argb(luma: Int, cb: Int, cr: Int): Int {
        val y = (luma - lumaOffset) * lumaScale
        val pb = (cb - CHROMA_ZERO).toFloat()
        val pr = (cr - CHROMA_ZERO).toFloat()
        val r = channel(y + redFromCr * pr)
        val g = channel(y - greenFromCb * pb - greenFromCr * pr)
        val b = channel(y + blueFromCb * pb)
        return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    }

    private fun channel(value: Float): Int = value.roundToInt().coerceIn(0, 255)

    private companion object {
        const val CHROMA_ZERO = 128
    }
}
