package com.hoiekim.turnip.pose

import android.graphics.Bitmap
import android.graphics.ImageFormat
import android.media.Image
import android.media.MediaFormat
import java.nio.ByteBuffer

/*
 * The platform side of [PixelBuffer]: wrapping what Android's decoders and camera hand over. Kept out of
 * PixelBuffer.kt so the pixel math stays free of `android.*` for the JVM tests.
 */

/**
 * The frame in [image], wrapped without copying: valid only until the image is closed. Reads `YUV_420_888` (any
 * plane layout), the high bytes of 10-bit `YCBCR_P010`, and `RGBA_8888`. [yCbCrMatrix] and [isFullRange] say how
 * its Y′CbCr is encoded (see [yCbCrEncoding]); the camera's analysis frames are full-range BT.601 when the caller
 * has nothing better.
 */
fun PixelBuffer.Companion.wrapping(
    image: Image,
    yCbCrMatrix: YCbCrMatrix = YCbCrMatrix.itu601,
    isFullRange: Boolean = false,
): PixelBuffer {
    val planes = image.planes
    return when (image.format) {
        ImageFormat.YUV_420_888 -> PixelBuffer(
            width = image.width,
            height = image.height,
            pixelFormat = if (isFullRange) PixelFormat.yCbCr420FullRange else PixelFormat.yCbCr420VideoRange,
            planes = planes.map { PixelBuffer.Plane(it.buffer.slice(), 0, it.rowStride, it.pixelStride) },
            yCbCrMatrix = yCbCrMatrix,
        )
        // 16-bit little-endian samples with the value in the top ten bits: the second byte of each is its top eight.
        ImageFormat.YCBCR_P010 -> PixelBuffer(
            width = image.width,
            height = image.height,
            pixelFormat = if (isFullRange) PixelFormat.yCbCr420FullRange else PixelFormat.yCbCr420VideoRange,
            planes = planes.map { PixelBuffer.Plane(it.buffer.slice(), 1, it.rowStride, it.pixelStride) },
            yCbCrMatrix = yCbCrMatrix,
        )
        android.graphics.PixelFormat.RGBA_8888 -> PixelBuffer(
            width = image.width,
            height = image.height,
            pixelFormat = PixelFormat.rgba32,
            planes = listOf(PixelBuffer.Plane(planes[0].buffer.slice(), 0, planes[0].rowStride, planes[0].pixelStride)),
        )
        else -> throw PoseError.InferenceFailed("Unsupported image format ${image.format}")
    }
}

/**
 * A copy of [bitmap]'s pixels as [PixelFormat.rgba32] (`ARGB_8888` keeps red, green, blue, alpha bytes in memory). A
 * bitmap in any other config (a hardware one, RGB_565, …) is converted to `ARGB_8888` first.
 */
fun PixelBuffer.Companion.copying(bitmap: Bitmap): PixelBuffer {
    val argb = if (bitmap.config == Bitmap.Config.ARGB_8888) {
        bitmap
    } else {
        bitmap.copy(Bitmap.Config.ARGB_8888, false)
            ?: throw PoseError.InferenceFailed("Could not convert a ${bitmap.config} bitmap to ARGB_8888")
    }
    try {
        val bytes = ByteBuffer.allocate(argb.rowBytes * argb.height)
        argb.copyPixelsToBuffer(bytes)
        return PixelBuffer.withBytes(argb.width, argb.height, bytes.array(), argb.rowBytes, PixelFormat.rgba32)
    } finally {
        if (argb !== bitmap) argb.recycle()
    }
}

/**
 * How a decoder's or a track's [format] encodes Y′CbCr: its matrix (`color-standard`) and whether it is full range
 * (`color-range`). Absent keys read as limited range, BT.709 from 720 lines up and BT.601 below — the convention
 * decoders and players fall back on.
 */
fun yCbCrEncoding(format: MediaFormat?, height: Int): Pair<YCbCrMatrix, Boolean> {
    fun integer(key: String): Int? = if (format != null && format.containsKey(key)) format.getInteger(key) else null
    val matrix = when (integer(MediaFormat.KEY_COLOR_STANDARD)) {
        MediaFormat.COLOR_STANDARD_BT709 -> YCbCrMatrix.itu709
        MediaFormat.COLOR_STANDARD_BT601_PAL, MediaFormat.COLOR_STANDARD_BT601_NTSC -> YCbCrMatrix.itu601
        MediaFormat.COLOR_STANDARD_BT2020 -> YCbCrMatrix.itu2020
        else -> if (height >= HD_LINES) YCbCrMatrix.itu709 else YCbCrMatrix.itu601
    }
    val isFullRange = integer(MediaFormat.KEY_COLOR_RANGE) == MediaFormat.COLOR_RANGE_FULL
    return matrix to isFullRange
}

private const val HD_LINES = 720
