package com.hoiekim.turnip.contribution

import com.hoiekim.turnip.foundation.hexString
import com.hoiekim.turnip.foundation.sha256

/**
 * The farm's `video_id` for a gallery video (`docs/CONTRIBUTION_DESIGN.md` §1.1): the lowercase hex SHA-256 of
 * `"turnip:phasset:" + localIdentifier`, the same derivation as iOS. On Android the identifier is the MediaStore
 * id (`photos.MediaAsset.localIdentifier`), which belongs to the device's media library rather than the app, so the
 * id is recomputed after a reinstall rather than stored, and one-way, so the raw identifier never leaves the
 * device. Camera takes are saved to the gallery first and take this path too.
 */
object VideoIdentity {
    fun videoID(localIdentifier: String): String =
        sha256Hex(("turnip:phasset:" + localIdentifier).toByteArray(Charsets.UTF_8))

    fun sha256Hex(data: ByteArray): String = data.sha256().hexString()
}
