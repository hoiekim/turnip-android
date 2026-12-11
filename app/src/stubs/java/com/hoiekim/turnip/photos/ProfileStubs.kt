package com.hoiekim.turnip.photos

import android.graphics.Bitmap
import com.hoiekim.turnip.foundation.CGSize

// Stubs for the profile part (docs/PORTING.md §7): deleted at merge, replaced by the real port.

interface PhotoLibrary {
    fun authorizationStatus(
        accessLevel: PhotoLibraryAccessLevel = PhotoLibraryAccessLevel.readWrite,
    ): PhotoLibraryAuthorizationStatus

    fun fetchAssets(options: MediaFetchOptions): MediaFetchResult

    fun fetchAssets(localIdentifiers: List<String>): MediaFetchResult

    companion object {
        val shared: PhotoLibrary get() = TODO("stub")
    }
}

enum class PhotoLibraryAccessLevel { addOnly, readWrite }

enum class PhotoLibraryAuthorizationStatus { notDetermined, restricted, denied, authorized, limited }

sealed class PhotoLibraryAuthorization {
    data object NotDetermined : PhotoLibraryAuthorization()

    data object Authorized : PhotoLibraryAuthorization()

    data object Limited : PhotoLibraryAuthorization()

    data class Denied(val restricted: Boolean) : PhotoLibraryAuthorization()

    companion object {
        operator fun invoke(status: PhotoLibraryAuthorizationStatus): PhotoLibraryAuthorization = TODO("stub")
    }
}

data class MediaPredicate(val selection: String, val selectionArgs: List<String> = emptyList())

data class MediaFetchOptions(val predicate: MediaPredicate? = null)

interface MediaFetchResult {
    val count: Int

    fun objects(indices: IntRange): List<MediaAsset>

    val firstObject: MediaAsset?
}

object MediaColumnNames {
    val DATE_TAKEN: String get() = TODO("stub")

    val DATE_ADDED: String get() = TODO("stub")
}

class PhotoLibraryError(val code: Code, message: String = "stub") : Exception(message) {
    enum class Code { userCancelled, accessUserDenied, networkAccessRequired, networkError, invalidResource }
}

interface PhotoImageManager {
    fun requestImage(
        asset: MediaAsset,
        targetSize: CGSize,
        contentMode: ImageContentMode,
        options: ImageRequestOptions?,
        resultHandler: (Bitmap?, ImageRequestInfo?) -> Unit,
    ): Int

    fun cancelImageRequest(requestID: Int)

    companion object {
        val default: PhotoImageManager get() = TODO("stub")
    }
}

data class ImageRequestInfo(val isCancelled: Boolean = false)

enum class ImageContentMode { aspectFit, aspectFill }

class ImageRequestOptions {
    enum class DeliveryMode { opportunistic, highQualityFormat, fastFormat }

    enum class ResizeMode { none, fast, exact }

    var deliveryMode: DeliveryMode
        get() = TODO("stub")
        set(@Suppress("UNUSED_PARAMETER") value) = TODO("stub")
    var resizeMode: ResizeMode
        get() = TODO("stub")
        set(@Suppress("UNUSED_PARAMETER") value) = TODO("stub")
    var isNetworkAccessAllowed: Boolean
        get() = TODO("stub")
        set(@Suppress("UNUSED_PARAMETER") value) = TODO("stub")
}

class PhotoAssetDeleter {
    /** `delete(assetIdentifiers:)`: a decline throws [PhotoLibraryError] with code `userCancelled`. */
    suspend fun delete(assetIdentifiers: List<String>): Unit = TODO("stub")
}
