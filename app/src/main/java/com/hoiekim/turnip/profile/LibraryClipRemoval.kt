package com.hoiekim.turnip.profile

import com.hoiekim.turnip.photos.PhotoAssetDeleter
import com.hoiekim.turnip.photos.PhotoLibraryError

/**
 * Removes saved clips from the clip library (`docs/PROFILE_DESIGN.md` §5.2), deleting their videos from the gallery
 * first when the user chose that too: the Clip view's delete, Needs a name's remove, and a trick's clips removed
 * together. The system asks its own confirmation before it deletes (MediaStore's delete request), once for all of
 * them; declining it is the user changing their mind, so every clip stays, with its video, and nothing is reported.
 */
data class LibraryClipRemoval(
    val library: ClipLibrary,
    /**
     * Deletes the videos with these `MediaAsset.localIdentifier`s in one gallery change. Injected so tests needn't
     * reach the gallery.
     */
    val deleteVideos: suspend (assetIdentifiers: List<String>) -> Unit = { identifiers ->
        PhotoAssetDeleter().delete(assetIdentifiers = identifiers)
    },
) {
    /**
     * Whether the clips left the library: `false` when the user declined the system's confirmation. Any other failure
     * to delete the videos throws, and keeps every clip too.
     */
    suspend fun remove(clips: List<LibraryClip>, alsoFromPhotos: Boolean): Boolean {
        if (clips.isEmpty()) return false
        if (alsoFromPhotos) {
            try {
                deleteVideos(clips.map { it.exportAssetID })
            } catch (error: PhotoLibraryError) {
                if (error.code == PhotoLibraryError.Code.userCancelled) return false
                throw error
            }
        }
        library.delete(clips.map { it.id }.toSet())
        return true
    }
}

/**
 * The clips a removal asks about, taken when the user asks to remove them, and whether any of their videos is still in
 * the gallery to offer deleting: read once, there, rather than each time the screen under the confirmation draws.
 */
data class LibraryClipRemovalPrompt(
    val clips: List<LibraryClip>,
) {
    val offersPhotos: Boolean = LibraryClipMedia.anyInPhotos(clips)
}
