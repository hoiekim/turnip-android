package com.hoiekim.turnip.spinach

import com.hoiekim.turnip.foundation.CGAffineTransform
import com.hoiekim.turnip.foundation.CGFloat
import com.hoiekim.turnip.foundation.CGSize
import com.hoiekim.turnip.media.VideoTrackGeometry
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Pure geometry math for stitching multiple clips of potentially different resolutions and orientations onto one
 * shared output canvas without stretching or cropping off the athlete.
 */
object SpinachExportGeometry {
    /** Maximum long-edge dimension for stitched Spinach exports (Full HD 1080p). */
    const val maxLongEdge: CGFloat = 1920.0

    /** Fallback output size when a reference clip reports degenerate dimensions. */
    val fallbackSize = CGSize(1080.0, 1920.0)

    /**
     * Computes the shared even-pixel output canvas size from the first clip's upright displayed size, preserving its
     * aspect ratio without upscaling and capping the long edge at [maxLongEdge].
     */
    fun outputSize(referenceDisplaySize: CGSize): CGSize {
        if (!referenceDisplaySize.width.isFinite() || !referenceDisplaySize.height.isFinite() ||
            referenceDisplaySize.width <= 0.0 || referenceDisplaySize.height <= 0.0
        ) {
            return fallbackSize
        }
        val longEdge = max(referenceDisplaySize.width, referenceDisplaySize.height)
        val scale = if (longEdge > maxLongEdge) maxLongEdge / longEdge else 1.0
        return CGSize(
            width = evenDimension(referenceDisplaySize.width * scale),
            height = evenDimension(referenceDisplaySize.height * scale),
        )
    }

    /**
     * Computes the transform that uprights one source video track and aspect-fits it centered inside [outputSize]
     * (letterboxed/pillarboxed in black when aspect ratios differ).
     */
    fun aspectFitTransform(
        naturalSize: CGSize,
        preferredTransform: CGAffineTransform,
        outputSize: CGSize,
    ): CGAffineTransform {
        val geometry = VideoTrackGeometry(naturalSize = naturalSize, preferredTransform = preferredTransform)
        val displayed = geometry.displayedSize
        if (displayed.width <= 0.0 || displayed.height <= 0.0 ||
            outputSize.width <= 0.0 || outputSize.height <= 0.0
        ) {
            return geometry.uprightTransform
        }
        val scale = min(outputSize.width / displayed.width, outputSize.height / displayed.height)
        val offsetX = (outputSize.width - displayed.width * scale) / 2.0
        val offsetY = (outputSize.height - displayed.height * scale) / 2.0
        return geometry.uprightTransform
            .concatenating(CGAffineTransform.scale(scale, scale))
            .concatenating(CGAffineTransform.translation(offsetX, offsetY))
    }

    /** Rounds [value] to the nearest positive even integer (at least 2) required by H.264. */
    fun evenDimension(value: CGFloat): CGFloat {
        if (!value.isFinite() || value <= 0.0) return 2.0
        val rounded = (value / 2.0).roundToInt() * 2
        return max(2, rounded).toDouble()
    }
}
