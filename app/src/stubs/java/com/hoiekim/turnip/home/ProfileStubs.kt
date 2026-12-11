package com.hoiekim.turnip.home

import com.hoiekim.turnip.photos.MediaAsset
import java.net.URI

// Stubs for the profile part (docs/PORTING.md §7): deleted at merge, replaced by the real port.

sealed class ResolutionProgress {
    data class Downloading(val value: Double) : ResolutionProgress()

    data object Exporting : ResolutionProgress()
}

class PhotoVideoResolver {
    /** `resolve(_:onProgress:)`: the readable video, `AVURLAsset`'s counterpart. */
    suspend fun resolve(asset: MediaAsset, onProgress: (ResolutionProgress) -> Unit): URI = TODO("stub")

    companion object {
        /** `deleteTemporaryExport(for:)`. */
        fun deleteTemporaryExport(asset: URI): Unit = TODO("stub")
    }
}

sealed class VideoResolutionError : Exception() {
    class ICloudDownloadFailed(val underlying: Throwable?) : VideoResolutionError()
}
