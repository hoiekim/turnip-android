package com.hoiekim.turnip.pose

import com.hoiekim.turnip.foundation.CGAffineTransform
import kotlin.math.floor
import kotlin.math.roundToInt

/**
 * `CIContext.render(image.transformed(by:), to:)` for the one render the pose path does: a source frame through an
 * affine transform into a 32BGRA destination. Core Image is the iOS app's renderer; this reproduces the parts of
 * its behavior the letterbox relies on, so `FramePreprocessor`'s geometry means the same thing on both platforms:
 *
 * - **Core Image's coordinate space.** An image's extent is `(0, 0)…(width, height)` with the origin at the
 *   bottom-left and y up, so a transform written for Core Image (`FramePreprocessor.uprightTransform`'s quarter
 *   turns) turns the picture the same way here. The buffers' rows still run top-down in memory.
 * - **Only the image's extent is drawn.** A destination pixel whose center falls outside the transformed source
 *   extent is left untouched — which is why the letterbox pad keeps the zeroes the target was allocated with.
 * - **Linear sampling, clear outside the source.** Each pixel samples the source bilinearly at the inverse-mapped
 *   pixel center, with transparent black beyond the source's edges, and is written premultiplied; an exact
 *   quarter turn or integer scale lands on source pixel centers and copies them exactly.
 *
 * Stateless and thread-safe, as `CIContext` is documented to be.
 */
object PixelRenderer {
    fun render(image: PixelBuffer, transform: CGAffineTransform, destination: PixelBuffer) {
        require(destination.pixelFormat == PixelFormat.bgra32) {
            "The render target must be 32BGRA, got ${destination.pixelFormat}"
        }
        val determinant = transform.a * transform.d - transform.b * transform.c
        if (determinant == 0.0) return
        val inverse = transform.inverted()
        val sourceWidth = image.width
        val sourceHeight = image.height
        val target = destination.planes[0]
        val targetHeight = destination.height
        val sample = FloatArray(CHANNELS)
        for (row in 0 until targetHeight) {
            // The destination pixel's center in Core Image space: y up from the bottom edge.
            val py = targetHeight - row - 0.5
            var sx = inverse.a * 0.5 + inverse.c * py + inverse.tx
            var sy = inverse.b * 0.5 + inverse.d * py + inverse.ty
            for (col in 0 until destination.width) {
                if (sx >= 0 && sx < sourceWidth && sy >= 0 && sy < sourceHeight) {
                    // Source memory coordinates of the sample point, measured between pixel centers.
                    val u = sx - 0.5
                    val v = (sourceHeight - sy) - 0.5
                    sampleBilinear(image, u, v, sample)
                    val offset = target.offset + row * target.rowStride + col * target.pixelStride
                    val buffer = target.buffer
                    buffer.put(offset, sample[BLUE].roundToInt().coerceIn(0, 255).toByte())
                    buffer.put(offset + 1, sample[GREEN].roundToInt().coerceIn(0, 255).toByte())
                    buffer.put(offset + 2, sample[RED].roundToInt().coerceIn(0, 255).toByte())
                    buffer.put(offset + 3, sample[ALPHA].roundToInt().coerceIn(0, 255).toByte())
                }
                sx += inverse.a
                sy += inverse.b
            }
        }
    }

    /** The premultiplied B, G, R, A at ([u], [v]) into [out], blending the four nearest pixels. */
    private fun sampleBilinear(image: PixelBuffer, u: Double, v: Double, out: FloatArray) {
        val x0 = floor(u).toInt()
        val y0 = floor(v).toInt()
        val fx = (u - x0).toFloat()
        val fy = (v - y0).toFloat()
        out.fill(0f)
        accumulate(image, x0, y0, (1 - fx) * (1 - fy), out)
        accumulate(image, x0 + 1, y0, fx * (1 - fy), out)
        accumulate(image, x0, y0 + 1, (1 - fx) * fy, out)
        accumulate(image, x0 + 1, y0 + 1, fx * fy, out)
    }

    private fun accumulate(image: PixelBuffer, x: Int, y: Int, weight: Float, out: FloatArray) {
        if (weight == 0f || x < 0 || y < 0 || x >= image.width || y >= image.height) return
        val argb = image.argb(x, y)
        val alpha = (argb ushr 24) and 0xFF
        // Interleaved sources are premultiplied, as Core Image reads a 32BGRA buffer; Y′CbCr is opaque.
        out[BLUE] += weight * (argb and 0xFF)
        out[GREEN] += weight * ((argb shr 8) and 0xFF)
        out[RED] += weight * ((argb shr 16) and 0xFF)
        out[ALPHA] += weight * alpha
    }

    private const val CHANNELS = 4
    private const val BLUE = 0
    private const val GREEN = 1
    private const val RED = 2
    private const val ALPHA = 3
}
