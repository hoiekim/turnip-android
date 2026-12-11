package com.hoiekim.turnip.media

import com.hoiekim.turnip.foundation.CGAffineTransform
import com.hoiekim.turnip.foundation.CGPoint
import com.hoiekim.turnip.foundation.CGRect
import com.hoiekim.turnip.foundation.CGSize
import com.hoiekim.turnip.trickdetection.NormalizedRect

/**
 * A video track's encoded frame and the transform that uprights it for display — the one place the displayed
 * (upright) frame is derived from `naturalSize` + `preferredTransform`.
 *
 * Portrait recordings are landscape-encoded with a 90° display rotation, so the displayed frame is the encoded
 * frame's bounding box through that transform: its size is `naturalSize` transposed. Everything that decodes,
 * previews, crops or exports a frame has to agree on that space, since `NormalizedRect` crop rects and pose
 * keypoints are normalized in it — denormalizing them in the encoded size silently lands on the wrong region.
 *
 * An Android track carries only a clockwise rotation in degrees; [preferredTransform] turns that into the transform
 * an iPhone writes, so the rest of this type is the iOS arithmetic unchanged.
 */
data class VideoTrackGeometry(
    val naturalSize: CGSize,
    val preferredTransform: CGAffineTransform,
) {
    /**
     * The encoded frame's bounding box through [preferredTransform]. Not necessarily at the origin: a transform that
     * rotates about the origin places the content at negative coordinates, which [uprightTransform] normalizes away.
     */
    val displayedBounds: CGRect
        get() = CGRect(CGPoint.zero, naturalSize).applying(preferredTransform)

    /** The frame size as the player shows it, so a 90°-rotated track reports portrait dimensions. */
    val displayedSize: CGSize
        get() = displayedBounds.size

    /**
     * Maps encoded-frame coordinates into origin-based displayed space, `[0, displayedSize]`. A camera recording's
     * transform carries the normalizing translation already; one that rotates about the origin need not, and
     * without it a render lands correctly sized frames of pure background.
     */
    val uprightTransform: CGAffineTransform
        get() {
            val bounds = displayedBounds
            return preferredTransform.concatenating(CGAffineTransform.translation(-bounds.minX, -bounds.minY))
        }

    /**
     * [cropRect], normalized in display orientation (y down from the top) per `NormalizedRect`'s space contract, in
     * displayed pixels. Denormalized against the displayed size directly — no trip through [preferredTransform].
     * `null` for an unknown frame size or a degenerate rect.
     */
    fun displayedCropRect(cropRect: NormalizedRect): CGRect? {
        if (!(naturalSize.width > 0 && naturalSize.height > 0)) return null
        val displayed = cropRect.denormalized(displayedSize)
        if (!(displayed.width > 0 && displayed.height > 0)) return null
        return displayed
    }

    companion object {
        /**
         * The transform an iPhone writes for a track shown turned [rotationDegrees] clockwise: the rotation plus the
         * translation that keeps the turned frame at the origin, with exact 0/±1 entries. A value that is not a
         * multiple of 90 reads as unturned, as players treat it.
         */
        fun preferredTransform(naturalSize: CGSize, rotationDegrees: Int): CGAffineTransform {
            val width = naturalSize.width
            val height = naturalSize.height
            return when ((rotationDegrees % 360 + 360) % 360) {
                90 -> CGAffineTransform(a = 0.0, b = 1.0, c = -1.0, d = 0.0, tx = height, ty = 0.0)
                180 -> CGAffineTransform(a = -1.0, b = 0.0, c = 0.0, d = -1.0, tx = width, ty = height)
                270 -> CGAffineTransform(a = 0.0, b = -1.0, c = 1.0, d = 0.0, tx = 0.0, ty = width)
                else -> CGAffineTransform.identity
            }
        }

        /** The geometry of a track whose encoded frame is [naturalSize], shown turned [rotationDegrees] clockwise. */
        fun fromRotation(naturalSize: CGSize, rotationDegrees: Int): VideoTrackGeometry =
            VideoTrackGeometry(naturalSize, preferredTransform(naturalSize, rotationDegrees))

        /**
         * The clockwise quarter turn [transform] shows a track at — what a movie muxer's orientation hint takes:
         * 0, 90, 180 or 270, from the transform's rotation angle to the nearest quarter.
         */
        fun rotationDegrees(transform: CGAffineTransform): Int {
            val degrees = Math.toDegrees(transform.rotationAngle)
            val quarters = Math.round(degrees / 90.0).toInt()
            return ((quarters * 90) % 360 + 360) % 360
        }
    }
}
