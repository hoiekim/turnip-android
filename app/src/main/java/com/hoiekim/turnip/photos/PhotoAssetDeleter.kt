package com.hoiekim.turnip.photos

/**
 * Deletes videos from the device's media library by their [MediaAsset.localIdentifier]s. A separate type from
 * `ClipPhotosSaver`, which only ever adds.
 *
 * The system shows its own confirmation before anything is deleted (`MediaStore.createDeleteRequest`, iOS's
 * "Allow Turnip to delete?"); a decline throws [PhotoLibraryError] with [PhotoLibraryError.Code.userCancelled],
 * which `LibraryClipRemoval` reads as the user changing their mind, and the videos stay in place.
 */
class PhotoAssetDeleter(private val library: PhotoLibrary = PhotoLibrary.shared) {
    /**
     * Deletes every video the identifiers still resolve to in one change, so the system asks once for all of
     * them; a decline keeps every one. An identifier that no longer resolves is skipped — already deleted (by
     * this call or elsewhere) is the same outcome as deleted — and none resolving is a no-op.
     */
    suspend fun delete(assetIdentifiers: List<String>) {
        val assets = library.fetchAssets(assetIdentifiers)
        if (assets.count <= 0) return
        library.deleteAssets(assets.objects(0..<assets.count))
    }
}
