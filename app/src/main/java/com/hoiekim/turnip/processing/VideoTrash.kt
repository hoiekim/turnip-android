package com.hoiekim.turnip.processing

import android.app.Activity
import android.app.RecoverableSecurityException
import android.content.ContentResolver
import android.content.ContentUris
import android.content.Context
import android.content.IntentSender
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.util.UUID
import kotlin.coroutines.resume

/**
 * What Processing's trash (`docs/UIUX.md` § "Processing") takes to delete the video on screen, and where the screen
 * goes once it is gone. Processing never sees the gallery's own asset type, as with [BrowseNeighbor]: whoever pushes
 * the screen supplies both.
 */
data class VideoTrash(
    /**
     * Whether the screen asks before deleting: true for a draft, which nothing outside the app asks about. A video
     * in the gallery needs no question of the app's own, since the system asks before it deletes.
     */
    val asksFirst: Boolean,
    /** Deletes the video and says what became of it. Called on the main thread. */
    val delete: suspend () -> VideoTrashOutcome,
)

/** What a tap on Processing's trash came to. */
sealed class VideoTrashOutcome {
    /** Nothing was deleted: the user declined the system's confirmation. */
    data object Kept : VideoTrashOutcome()

    /** The video couldn't be deleted, for this reason. */
    data class Failed(val value: String) : VideoTrashOutcome()

    /**
     * The video is gone and the one beside it in [value]'s direction takes its place: [browse] lands on it once the
     * page has slid aside, as a committed swipe's browse does.
     */
    data class Slide(val value: BrowseSwipe.Direction, val browse: () -> Boolean) : VideoTrashOutcome()

    /** The video is gone with no video beside it to show: the screen leaves. */
    data object Close : VideoTrashOutcome()
}

/**
 * Deletes videos from the gallery by their MediaStore ids (`MediaAsset.localIdentifier`): Photos'
 * `PHAssetChangeRequest.deleteAssets` counterpart, behind which the trash's `delete` runs. The system shows its own
 * confirmation before anything is deleted, and a decline throws [GalleryDeletionDeclined], which a caller reads as
 * the user changing their mind ([VideoTrashOutcome.Kept]); the videos stay in place.
 */
interface GalleryVideoDeleting {
    /**
     * Deletes every video the identifiers still resolve to in one request, so the system asks once for all of
     * them; a decline keeps every one. An identifier that no longer resolves is skipped — already deleted is the
     * same outcome as deleted — and none resolving is a no-op.
     */
    suspend fun delete(assetIdentifiers: List<String>)
}

/** The user declined the system's delete confirmation (`PHPhotosError.userCancelled`'s counterpart). */
class GalleryDeletionDeclined : Exception("The video was kept.")

/**
 * Shows a system confirmation the platform hands over as an [IntentSender] and says whether the user agreed. The
 * delete confirmation needs an activity to start it from; [ActivityResultIntentSenderLauncher] is the app's.
 */
fun interface IntentSenderLaunching {
    suspend fun launch(intentSender: IntentSender): Boolean
}

/**
 * [IntentSenderLaunching] through an activity's [ActivityResultRegistry] (`ComponentActivity.activityResultRegistry`).
 * Each launch registers its own one-shot callback by key rather than through `registerForActivityResult`, which
 * would have to be set up before the activity starts; the registration ends with the answer or a cancel.
 */
class ActivityResultIntentSenderLauncher(private val registry: ActivityResultRegistry) : IntentSenderLaunching {
    override suspend fun launch(intentSender: IntentSender): Boolean = withContext(Dispatchers.Main.immediate) {
        suspendCancellableCoroutine { continuation ->
            var launcher: ActivityResultLauncher<IntentSenderRequest>? = null
            launcher = registry.register(
                "turnip.intent-sender." + UUID.randomUUID(),
                ActivityResultContracts.StartIntentSenderForResult(),
            ) { result ->
                launcher?.unregister()
                if (continuation.isActive) continuation.resume(result.resultCode == Activity.RESULT_OK)
            }
            continuation.invokeOnCancellation { launcher.unregister() }
            launcher.launch(IntentSenderRequest.Builder(intentSender).build())
        }
    }
}

/**
 * [GalleryVideoDeleting] over MediaStore. Android 11 and later: one `MediaStore.createDeleteRequest` for every
 * video, the system's own "Allow Turnip to delete?" sheet. Android 10 has no such request: an app may delete only
 * the videos it inserted, and deleting another app's throws [RecoverableSecurityException], whose action asks the
 * user for that one video; once granted, the delete is made again.
 */
class MediaStoreVideoDeleter(
    private val context: Context,
    private val launcher: IntentSenderLaunching,
) : GalleryVideoDeleting {
    private val resolver: ContentResolver get() = context.contentResolver

    override suspend fun delete(assetIdentifiers: List<String>) {
        val uris = withContext(Dispatchers.IO) { existing(assetIdentifiers) }
        if (uris.isEmpty()) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val request = MediaStore.createDeleteRequest(resolver, uris)
            if (!launcher.launch(request.intentSender)) throw GalleryDeletionDeclined()
        } else {
            for (uri in uris) {
                deleteAskingForAccess(uri)
            }
        }
    }

    /** Android 10: deletes [uri], asking the user first when it belongs to another app. */
    private suspend fun deleteAskingForAccess(uri: Uri) {
        try {
            withContext(Dispatchers.IO) { resolver.delete(uri, null, null) }
        } catch (e: RecoverableSecurityException) {
            if (!launcher.launch(e.userAction.actionIntent.intentSender)) throw GalleryDeletionDeclined()
            withContext(Dispatchers.IO) { resolver.delete(uri, null, null) }
        }
    }

    /** The content URIs of the identifiers that still name a video in the gallery. */
    private fun existing(assetIdentifiers: List<String>): List<Uri> {
        val ids = assetIdentifiers.mapNotNull { it.toLongOrNull() }.distinct()
        if (ids.isEmpty()) return emptyList()
        val collection = MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        val found = mutableSetOf<Long>()
        resolver.query(
            collection,
            arrayOf(MediaStore.Video.Media._ID),
            "${MediaStore.Video.Media._ID} IN (${ids.joinToString(",") { "?" }})",
            ids.map { it.toString() }.toTypedArray(),
            null,
        )?.use { cursor ->
            val column = cursor.getColumnIndexOrThrow(MediaStore.Video.Media._ID)
            while (cursor.moveToNext()) {
                found += cursor.getLong(column)
            }
        }
        return ids.filter { it in found }.map { ContentUris.withAppendedId(collection, it) }
    }
}
