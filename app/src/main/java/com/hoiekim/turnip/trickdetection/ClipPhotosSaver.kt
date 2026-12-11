package com.hoiekim.turnip.trickdetection

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import com.hoiekim.turnip.foundation.AppEnvironment
import com.hoiekim.turnip.photos.PhotoLibraryAuthorization
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.time.Instant

/**
 * Failures saving an exported clip to the gallery, typed so the caller can tell "send the user to system settings"
 * apart from "retry" without string-matching — the outcome [ClipExportError]'s doc comment says the exporter's typed
 * errors exist to prevent.
 */
sealed class ClipPhotosSaveError(message: String) : Exception(message) {
    /** The exported file was missing when the save was attempted. */
    data class MissingInputFile(val value: File) : ClipPhotosSaveError("This video is no longer available to save.")

    /**
     * The user denied access to the gallery. [restricted] is true when a parental-control / device-management
     * restriction blocks access — in that case the user can't fix it from system settings, so the UI shouldn't send
     * them there.
     */
    data class AuthorizationDenied(val restricted: Boolean) : ClipPhotosSaveError(
        if (restricted) {
            "Gallery access is restricted on this device, so Turnip can't save to it."
        } else {
            "Turnip needs access to your gallery to save this video. Allow access in system settings."
        },
    )

    /** The media library rejected the save after authorization was granted. */
    data class SaveRejected(val reason: String) :
        ClipPhotosSaveError("Couldn't save this video to your gallery. ($reason)")
}

/**
 * Where [ClipPhotosSaver] writes: the device's shared media library, behind a seam so tests can stand in for it
 * without MediaStore — iOS's `PHPhotoLibrary.shared()` change block.
 */
interface ClipMediaLibrary {
    /**
     * Inserts [file] as a new video, in the album titled [albumTitle] when one is given and dated [creationDate] when
     * one is given, returning the new asset's identifier — or `null` when the library declined to create it. Throws
     * when the write itself fails (out of space, a rejected file).
     */
    suspend fun insertVideo(file: File, albumTitle: String?, creationDate: Instant?): String?
}

/**
 * Writes exported clips into the user's gallery.
 *
 * Contribute-only: the app writes its own videos into the shared media library, which needs no permission on the
 * Android versions the app runs on (API 29+, scoped storage) — the counterpart of iOS's add-only authorization. The
 * v1 "nothing leaves the device" promise still holds: the save stays inside the device's own media library, never
 * the network.
 *
 * An album here is a folder: Android galleries group videos by the folder they sit in, so a clip saved to an album
 * lands in `Movies/<album>`, the folder created on first use and reused after — re-saving with the same album name
 * adds to the one album, with none of iOS's same-titled-duplicate caveat.
 */
class ClipPhotosSaver(
    /**
     * Resolves gallery access, collapsed onto the app's shared photos-domain authorization model
     * ([PhotoLibraryAuthorization], also used by the Home gallery). Injected so tests can drive the denial paths
     * without a system prompt; production is always authorized, since contributing to the media library takes no
     * runtime permission.
     */
    var authorization: suspend () -> PhotoLibraryAuthorization = { PhotoLibraryAuthorization.Authorized },
    /** The library the save writes into; MediaStore in production. */
    var library: ClipMediaLibrary = MediaStoreClipLibrary(),
) {
    /**
     * Saves one exported video file to the gallery, returning the created asset's identifier — the MediaStore id,
     * `MediaAsset.localIdentifier`'s form. The file must exist; the caller decides when to delete the app's own copy
     * afterwards.
     *
     * [albumTitle] is the Settings screen's "Save to an album" option (`TurnipSettings.albumDestination`): `null`
     * (the default) creates the asset with no album, landing in `Movies` where an ordinary save lands. A non-null
     * title puts the new asset in that album, creating it first if it doesn't already exist, in the same insert, so
     * the asset and its album membership either both land or neither does.
     *
     * [creationDate] dates the asset in the gallery: a draft's take, saved long after it was recorded, sorts among
     * the videos of its own time. `null` leaves the date to the media library.
     */
    suspend fun saveVideo(fileURL: File, albumTitle: String? = null, creationDate: Instant? = null): String {
        if (!fileURL.exists()) {
            throw ClipPhotosSaveError.MissingInputFile(fileURL)
        }
        when (val status = authorization()) {
            PhotoLibraryAuthorization.Authorized -> Unit
            is PhotoLibraryAuthorization.Denied -> throw ClipPhotosSaveError.AuthorizationDenied(status.restricted)
            // Contributing needs no prompt, so these mean a status this build doesn't understand — fail closed
            // rather than saving into a library state we can't reason about.
            PhotoLibraryAuthorization.NotDetermined, PhotoLibraryAuthorization.Limited ->
                throw ClipPhotosSaveError.AuthorizationDenied(restricted = false)
        }
        // A declined insert is reported as null; the write itself throws a raw platform error (out of space, file
        // rejected), wrapped so every failure out of this method is a ClipPhotosSaveError.
        val createdIdentifier = try {
            library.insertVideo(fileURL, albumTitle, creationDate)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            throw ClipPhotosSaveError.SaveRejected(reason = e.localizedMessage ?: e.toString())
        }
        return createdIdentifier
            ?: throw ClipPhotosSaveError.SaveRejected(
                reason = "Gallery rejected the creation request for ${fileURL.name}",
            )
    }
}

/**
 * [ClipMediaLibrary] over MediaStore: inserts the row pending (`IS_PENDING`, so galleries skip the half-written
 * file), copies the video in, then publishes it. A failed copy deletes the row, so nothing half-saved lingers.
 */
class MediaStoreClipLibrary(
    private val context: () -> Context = { AppEnvironment.appContext },
) : ClipMediaLibrary {
    override suspend fun insertVideo(file: File, albumTitle: String?, creationDate: Instant?): String? =
        withContext(Dispatchers.IO) {
            val resolver = context().contentResolver
            val values = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, file.name)
                put(MediaStore.Video.Media.MIME_TYPE, mimeType(file))
                put(MediaStore.Video.Media.RELATIVE_PATH, relativePath(albumTitle))
                put(MediaStore.Video.Media.IS_PENDING, 1)
                if (creationDate != null) {
                    put(MediaStore.Video.Media.DATE_TAKEN, creationDate.toEpochMilli())
                }
            }
            val collection = MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            val uri = resolver.insert(collection, values) ?: return@withContext null
            try {
                copy(file, uri)
                val published = ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }
                resolver.update(uri, published, null, null)
            } catch (e: Exception) {
                resolver.delete(uri, null, null)
                throw e
            }
            ContentUris.parseId(uri).toString()
        }

    private fun copy(file: File, uri: Uri) {
        val output = context().contentResolver.openOutputStream(uri)
            ?: throw IOException("Couldn't open ${file.name} in the media library")
        output.use { sink -> file.inputStream().use { it.copyTo(sink) } }
    }

    companion object {
        /** Where a saved video goes: `Movies`, or the album's folder inside it. */
        fun relativePath(albumTitle: String?): String {
            val album = albumTitle?.let(::folderName)
            return if (album.isNullOrEmpty()) "Movies" else "Movies/$album"
        }

        /**
         * [title] as one folder name: path separators can't nest the album or climb out of `Movies`, and a leading
         * dot would hide the folder from galleries.
         */
        fun folderName(title: String): String = title.trim().replace('/', '_').replace('\\', '_').trimStart('.')

        private fun mimeType(file: File): String =
            MimeTypeMap.getSingleton().getMimeTypeFromExtension(file.extension.lowercase()) ?: "video/mp4"
    }
}
