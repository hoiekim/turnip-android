package com.hoiekim.turnip.photos

import android.content.IntentSender

/**
 * The device's media library as the app sees it: `PHPhotoLibrary`'s counterpart, plus the static fetches iOS
 * makes on `PHAsset` / `PHAssetCollection`, which on Android go through the one ContentResolver this wraps.
 * [MediaStorePhotoLibrary] is the device implementation; JVM tests fake this interface the way the iOS tests
 * fake PhotoKit, so nothing above it touches `android.*`.
 */
interface PhotoLibrary {
    /** `PHPhotoLibrary.authorizationStatus(for:)`: never prompts. */
    fun authorizationStatus(
        accessLevel: PhotoLibraryAccessLevel = PhotoLibraryAccessLevel.readWrite,
    ): PhotoLibraryAuthorizationStatus

    /**
     * `PHPhotoLibrary.requestAuthorization(for:)`: shows the system permission dialog while the status is
     * [PhotoLibraryAuthorizationStatus.notDetermined], and answers the status as it then stands; once determined
     * it answers without asking again, as iOS does.
     */
    suspend fun requestAuthorization(
        accessLevel: PhotoLibraryAccessLevel = PhotoLibraryAccessLevel.readWrite,
    ): PhotoLibraryAuthorizationStatus

    /**
     * Limited access's "select more": iOS's `presentLimitedLibraryPicker`. On Android 14 that is the permission
     * request again, which with partial access granted opens the system's own selection picker. Answers the
     * status afterwards — unlike iOS's picker, Android's also offers "Allow all", which turns limited into full.
     */
    suspend fun presentLimitedLibraryPicker(): PhotoLibraryAuthorizationStatus

    /** `PHAsset.fetchAssets(with:)`: every video the app can see that matches [options]. */
    fun fetchAssets(options: MediaFetchOptions): MediaFetchResult

    /** `PHAsset.fetchAssets(in:options:)`: the videos of one album. */
    fun fetchAssets(collection: MediaAssetCollection, options: MediaFetchOptions): MediaFetchResult

    /** `PHAsset.fetchAssets(withLocalIdentifiers:options:)`: identifiers that no longer resolve are left out. */
    fun fetchAssets(localIdentifiers: List<String>): MediaFetchResult

    /** `PHAssetCollection.fetchAssetCollections(with: .album, …)`: the albums (MediaStore buckets) holding videos. */
    fun fetchAssetCollections(): List<MediaAssetCollection>

    /**
     * Deletes [assets] in one change, behind the system's own confirmation (`PHAssetChangeRequest.deleteAssets`
     * inside `performChanges`). A decline throws [PhotoLibraryError] with [PhotoLibraryError.Code.userCancelled]
     * and every asset stays.
     */
    suspend fun deleteAssets(assets: List<MediaAsset>)

    /** `PHPhotoLibrary.register(_:)`: [observer] hears every library change, on a background thread. */
    fun register(observer: PhotoLibraryChangeObserver)

    fun unregisterChangeObserver(observer: PhotoLibraryChangeObserver)

    companion object {
        /** `PHPhotoLibrary.shared()`. The app wires its [MediaStorePhotoLibrary.presenter] in `MainActivity`. */
        val shared: MediaStorePhotoLibrary by lazy { MediaStorePhotoLibrary() }
    }
}

/** `PHAccessLevel`. */
enum class PhotoLibraryAccessLevel {
    /** Adding videos only. Android needs no permission for the app's own MediaStore inserts (API 29+). */
    addOnly,

    /** Enumerating the library (Home's gallery) and deleting from it behind the system's confirmation. */
    readWrite,
}

/**
 * `PHAuthorizationStatus`'s counterpart, read off Android's media permissions by [MediaStorePhotoLibrary]:
 * granted `READ_MEDIA_VIDEO` (`READ_EXTERNAL_STORAGE` before 13) is [authorized], granted
 * `READ_MEDIA_VISUAL_USER_SELECTED` alone (14+) is [limited], a permission revoked by device policy is
 * [restricted], and otherwise it is [denied] once the app has asked, [notDetermined] before.
 */
enum class PhotoLibraryAuthorizationStatus {
    notDetermined,
    restricted,
    denied,
    authorized,
    limited,
}

/**
 * An album: `PHAssetCollection`'s counterpart. On Android it is a MediaStore bucket (`BUCKET_ID`, the folder a
 * gallery shows as an album); [localIdentifier] is the bucket id as a decimal string.
 */
data class MediaAssetCollection(
    val localIdentifier: String,
    /** `BUCKET_DISPLAY_NAME`; nil for a bucket MediaStore has no name for. */
    val localizedTitle: String?,
)

/**
 * A MediaStore selection: `NSPredicate`'s counterpart for a fetch. [selection] is the SQL `WHERE` clause with `?`
 * placeholders, [selectionArgs] their values, in order.
 */
data class MediaPredicate(val selection: String, val selectionArgs: List<String> = emptyList()) {
    /** The selection with its arguments written in, as `NSPredicate.predicateFormat` reads: for tests and logs. */
    val predicateFormat: String
        get() {
            val args = selectionArgs.iterator()
            return buildString {
                for (character in selection) {
                    if (character == '?' && args.hasNext()) append(args.next()) else append(character)
                }
            }
        }

    companion object {
        /** `NSCompoundPredicate(andPredicateWithSubpredicates:)`. */
        fun and(subpredicates: List<MediaPredicate>): MediaPredicate = MediaPredicate(
            selection = subpredicates.joinToString(" AND ") { "(${it.selection})" },
            selectionArgs = subpredicates.flatMap { it.selectionArgs },
        )
    }
}

/** `NSSortDescriptor` over MediaStore columns. */
data class MediaSortDescriptor(val key: String, val ascending: Boolean) {
    companion object {
        /**
         * PhotoKit's `creationDate`: when the video was taken (`DATE_TAKEN`), then when it reached the library
         * (`DATE_ADDED`) for a video with no capture date, then the row id so the order is total.
         */
        fun creationDate(ascending: Boolean): List<MediaSortDescriptor> = listOf(
            MediaSortDescriptor(MediaColumnNames.DATE_TAKEN, ascending),
            MediaSortDescriptor(MediaColumnNames.DATE_ADDED, ascending),
            MediaSortDescriptor(MediaColumnNames.ID, ascending),
        )
    }
}

/** `PHFetchOptions`. */
data class MediaFetchOptions(
    val sortDescriptors: List<MediaSortDescriptor> = emptyList(),
    val predicate: MediaPredicate? = null,
)

/**
 * `PHFetchResult<PHAsset>`: an immutable snapshot of a fetch, in its sort order. Indexes stay valid for the
 * snapshot's lifetime; a library change hands over a new one ([FetchResultChangeDetails.fetchResultAfterChanges]).
 */
interface MediaFetchResult {
    val count: Int

    /** `objects(at: IndexSet(integersIn:))`. */
    fun objects(indices: IntRange): List<MediaAsset>

    /** `object(at:)` (`object` is a Kotlin keyword). */
    fun objectAt(index: Int): MediaAsset

    val firstObject: MediaAsset? get() = if (count > 0) objectAt(0) else null
}

/** `PHPhotoLibraryChangeObserver`. Called on a background thread. */
fun interface PhotoLibraryChangeObserver {
    fun photoLibraryDidChange(changeInstance: PhotoLibraryChange)
}

/** `PHChange`: one library change, asked about each fetch result it may have touched. */
fun interface PhotoLibraryChange {
    /** `changeDetails(for:)`: nil when the change leaves [fetchResult] as it was. */
    fun changeDetails(fetchResult: MediaFetchResult): FetchResultChangeDetails?
}

/** `PHFetchResultChangeDetails`. */
data class FetchResultChangeDetails(
    val fetchResultAfterChanges: MediaFetchResult,
    /** Whether [changedObjects] is meaningful; false means "reload everything". */
    val hasIncrementalChanges: Boolean,
    /** Assets in both snapshots whose content or properties changed. */
    val changedObjects: List<MediaAsset>,
)

/**
 * `PHPhotosError`'s counterpart: the media library's own failures, by code. [Code.userCancelled] is the user
 * declining the system's confirmation, which callers read as the user changing their mind.
 */
class PhotoLibraryError(val code: Code, message: String = code.description) : Exception(message) {
    enum class Code(val description: String) {
        /** The user declined the system's confirmation. */
        userCancelled("The request was cancelled."),

        /** The app has no access to the library, or no screen to ask the user from. */
        accessUserDenied("Turnip doesn't have access to your gallery."),

        /** The item is only in the cloud and network access wasn't allowed. */
        networkAccessRequired("This video needs a network connection to download."),

        /** Downloading the item failed. */
        networkError("The video couldn't be downloaded."),

        /** The item's file can't be read. */
        invalidResource("The video's file couldn't be read."),
    }
}

/**
 * The system dialogs the media library needs an Activity for: the permission request and the confirmation an
 * `IntentSender` carries (MediaStore's delete request). The app wires one in `MainActivity` —
 * [ActivityPhotoLibraryPresenter] — so the library itself, and every view model over it, needs no Activity.
 */
interface PhotoLibraryPresenter {
    /** Shows the permission dialog for [permissions]; answers each one's grant. */
    suspend fun requestPermissions(permissions: List<String>): Map<String, Boolean>

    /** Launches [intentSender]'s system UI; answers whether it finished with `RESULT_OK`. */
    suspend fun startIntentSender(intentSender: IntentSender): Boolean
}

/**
 * The MediaStore column names the library reads, as literals: `MediaStore.MediaColumns` constants, some of them
 * API 30+, which the library only queries on a release that has them. Plain strings keep the fetch arithmetic
 * (`GalleryFilter.predicate`, sort descriptors) free of `android.*` for JVM tests.
 */
object MediaColumnNames {
    const val ID = "_id"
    const val MEDIA_TYPE = "media_type"

    /** `MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO`. */
    const val MEDIA_TYPE_VIDEO = 3
    const val DATE_TAKEN = "datetaken"
    const val DATE_ADDED = "date_added"
    const val DATE_MODIFIED = "date_modified"
    const val DURATION = "duration"
    const val WIDTH = "width"
    const val HEIGHT = "height"
    const val ORIENTATION = "orientation"
    const val BUCKET_ID = "bucket_id"
    const val BUCKET_DISPLAY_NAME = "bucket_display_name"

    /** API 30+. */
    const val IS_FAVORITE = "is_favorite"

    /** API 30+. */
    const val CAPTURE_FRAMERATE = "capture_framerate"

    /** API 30+. */
    const val GENERATION_MODIFIED = "generation_modified"
}
