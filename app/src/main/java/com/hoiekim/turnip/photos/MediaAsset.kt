package com.hoiekim.turnip.photos

import com.hoiekim.turnip.foundation.TimeInterval
import java.time.Instant

/**
 * A video in the device's media library: `PHAsset`'s counterpart, read from MediaStore.
 *
 * [localIdentifier] is the MediaStore row id as a decimal string. It belongs to the device's media library, not
 * to the app, so it survives a reinstall the way `PHAsset.localIdentifier` does, and video identity
 * (`"turnip:phasset:" + localIdentifier`, CONTRIBUTION_DESIGN.md §1) and every per-video store key off it.
 * [contentUri] is the `content://` URI as a string, so this type stays usable in plain JVM tests;
 * `android.net.Uri.parse` it at the platform boundary.
 */
data class MediaAsset(
    val localIdentifier: String,
    val contentUri: String,
    val creationDate: Instant? = null,
    val modificationDate: Instant? = null,
    val duration: TimeInterval = 0.0,
    val pixelWidth: Int = 0,
    val pixelHeight: Int = 0,
    val isFavorite: Boolean = false,
    /** MediaStore's `BUCKET_DISPLAY_NAME`: the folder a gallery shows as the video's album. */
    val bucketName: String? = null,
    /** Captured at a high frame rate (slow motion), `PHAssetMediaSubtype.videoHighFrameRate`'s counterpart. */
    val isHighFrameRate: Boolean = false,
) {
    companion object {
        /** The content URI of the MediaStore video with this id, the form [contentUri] holds. */
        fun contentUriFor(localIdentifier: String): String = "content://media/external/video/media/$localIdentifier"
    }
}
