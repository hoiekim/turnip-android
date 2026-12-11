package com.hoiekim.turnip.photos

import android.Manifest
import android.annotation.SuppressLint
import android.app.RecoverableSecurityException
import android.content.ContentResolver
import android.content.Context
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.database.Cursor
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.provider.MediaStore
import androidx.core.net.toUri
import com.hoiekim.turnip.foundation.AppEnvironment
import com.hoiekim.turnip.foundation.KeyValueStore
import com.hoiekim.turnip.foundation.TurnipLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArraySet

/**
 * The device's media library over MediaStore: videos newest first, favorites (`IS_FAVORITE`, Android 11+), albums
 * (`BUCKET_DISPLAY_NAME`), a coalescing `ContentObserver` standing in for `PHPhotoLibraryChangeObserver`, and
 * authorization read off the media permissions (`READ_MEDIA_VIDEO` on 13+, `READ_MEDIA_VISUAL_USER_SELECTED` on
 * 14+ for partial access — iOS's Limited — and `READ_EXTERNAL_STORAGE` up to 12).
 *
 * Asking the user anything needs an Activity, so the dialogs go through [presenter], which `MainActivity` wires
 * (an [ActivityPhotoLibraryPresenter]); without one the library answers the status as it stands and declines to
 * delete. The context and the defaults store are read on first use, so constructing one (as `PhotoLibrary.shared`
 * is, behind a view model's default argument) touches nothing.
 */
class MediaStorePhotoLibrary(
    context: () -> Context = { AppEnvironment.appContext },
    defaults: () -> KeyValueStore = { KeyValueStore.standard },
) : PhotoLibrary {
    private val context: Context by lazy(context)
    private val defaults: KeyValueStore by lazy(defaults)
    private val resolver: ContentResolver get() = context.contentResolver

    /** The Activity-bound dialogs. Set by the app while its activity exists. */
    @Volatile
    var presenter: PhotoLibraryPresenter? = null

    private val observers = CopyOnWriteArraySet<PhotoLibraryChangeObserver>()
    private var contentObserver: ContentObserver? = null
    private val observerThread: HandlerThread by lazy { HandlerThread("turnip-photo-library").apply { start() } }
    private val observerHandler: Handler by lazy { Handler(observerThread.looper) }

    /**
     * Hands every observer one change, [CHANGE_COALESCING_MILLIS] after the last MediaStore notification of a
     * burst: MediaProvider notifies per row, and a single import can touch hundreds.
     */
    private val dispatchChange = Runnable {
        val change = MediaStoreChange(this)
        for (observer in observers) observer.photoLibraryDidChange(change)
    }

    // MARK: - Authorization

    override fun authorizationStatus(accessLevel: PhotoLibraryAccessLevel): PhotoLibraryAuthorizationStatus {
        if (accessLevel == PhotoLibraryAccessLevel.addOnly) return PhotoLibraryAuthorizationStatus.authorized
        val sdk = Build.VERSION.SDK_INT
        val full = fullAccessPermission(sdk)
        if (isGranted(full)) return PhotoLibraryAuthorizationStatus.authorized
        if (sdk >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && isGranted(PARTIAL_ACCESS_PERMISSION)) {
            return PhotoLibraryAuthorizationStatus.limited
        }
        if (context.packageManager.isPermissionRevokedByPolicy(full, context.packageName)) {
            return PhotoLibraryAuthorizationStatus.restricted
        }
        // Android keeps no "never asked" state of its own, so the library remembers having asked.
        return if (defaults.getBoolean(REQUESTED_KEY) == true) {
            PhotoLibraryAuthorizationStatus.denied
        } else {
            PhotoLibraryAuthorizationStatus.notDetermined
        }
    }

    override suspend fun requestAuthorization(accessLevel: PhotoLibraryAccessLevel): PhotoLibraryAuthorizationStatus {
        val current = authorizationStatus(accessLevel)
        // As on iOS, the prompt is shown once: a decided status is answered as it stands, and a denial points at
        // system settings rather than asking again.
        if (current != PhotoLibraryAuthorizationStatus.notDetermined) return current
        val presenter = presenter ?: return current
        defaults.putBoolean(REQUESTED_KEY, true)
        presenter.requestPermissions(readPermissions(Build.VERSION.SDK_INT))
        return authorizationStatus(accessLevel)
    }

    override suspend fun presentLimitedLibraryPicker(): PhotoLibraryAuthorizationStatus {
        val sdk = Build.VERSION.SDK_INT
        // Partial access exists from Android 14; before it there's no selection to extend.
        if (sdk >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            presenter?.requestPermissions(readPermissions(sdk))
        }
        return authorizationStatus(PhotoLibraryAccessLevel.readWrite)
    }

    private fun isGranted(permission: String): Boolean =
        context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    // MARK: - Fetching

    override fun fetchAssets(options: MediaFetchOptions): MediaFetchResult = fetch(Query.of(options, null))

    override fun fetchAssets(collection: MediaAssetCollection, options: MediaFetchOptions): MediaFetchResult =
        fetch(
            Query.of(
                options,
                MediaPredicate("${MediaColumnNames.BUCKET_ID} = ?", listOf(collection.localIdentifier)),
            ),
        )

    override fun fetchAssets(localIdentifiers: List<String>): MediaFetchResult {
        val ids = localIdentifiers.filter { it.toLongOrNull() != null }
        val found = HashMap<String, MediaAsset>()
        // SQLite caps a statement's parameters (999 on older releases).
        for (chunk in ids.chunked(MAX_SELECTION_ARGS)) {
            val byId = MediaPredicate(
                "${MediaColumnNames.ID} IN (${chunk.joinToString(",") { "?" }})",
                chunk,
            )
            for (asset in query(Query.of(MediaFetchOptions(predicate = byId), null))) {
                found[asset.localIdentifier] = asset
            }
        }
        val assets = ids.distinct().mapNotNull { found[it] }
        return MediaStoreFetchResult(query = null, assets = assets)
    }

    override fun fetchAssetCollections(): List<MediaAssetCollection> {
        val collections = LinkedHashMap<String, MediaAssetCollection>()
        try {
            resolver.query(
                collectionUri,
                arrayOf(MediaColumnNames.BUCKET_ID, MediaColumnNames.BUCKET_DISPLAY_NAME),
                VIDEO_SELECTION,
                arrayOf(MediaColumnNames.MEDIA_TYPE_VIDEO.toString()),
                null,
            )?.use { cursor ->
                val idColumn = cursor.getColumnIndexOrThrow(MediaColumnNames.BUCKET_ID)
                val nameColumn = cursor.getColumnIndexOrThrow(MediaColumnNames.BUCKET_DISPLAY_NAME)
                while (cursor.moveToNext()) {
                    if (cursor.isNull(idColumn)) continue
                    val id = cursor.getLong(idColumn).toString()
                    if (id !in collections) {
                        collections[id] = MediaAssetCollection(id, cursor.getStringOrNull(nameColumn))
                    }
                }
            }
        } catch (e: RuntimeException) {
            // A provider failure (or a permission revoked under us) reads as an empty album list, as a PhotoKit
            // fetch without access does.
            logger.error("Listing albums failed", e)
        }
        return collections.values.toList()
    }

    private fun fetch(query: Query): MediaStoreFetchResult = MediaStoreFetchResult(query, query(query))

    /** Runs [query] and materializes every row. A failure reads as an empty result. */
    private fun query(query: Query): List<MediaAsset> {
        val sdk = Build.VERSION.SDK_INT
        val projection = projection(sdk)
        val assets = ArrayList<MediaAsset>()
        try {
            resolver.query(
                collectionUri,
                projection,
                query.selection,
                query.selectionArgs.toTypedArray(),
                query.sortOrder,
            )?.use { cursor ->
                val columns = Columns(cursor)
                while (cursor.moveToNext()) assets += columns.asset(cursor)
            }
        } catch (e: RuntimeException) {
            // Includes Android 10 asked for favorites, which has no `is_favorite` column: no favorites there.
            logger.error("Fetching videos failed", e)
        }
        return assets
    }

    /** The row columns a [MediaAsset] is built from, on this release. */
    private fun projection(sdk: Int): Array<String> {
        val columns = mutableListOf(
            MediaColumnNames.ID,
            MediaColumnNames.DATE_TAKEN,
            MediaColumnNames.DATE_ADDED,
            MediaColumnNames.DATE_MODIFIED,
            MediaColumnNames.DURATION,
            MediaColumnNames.WIDTH,
            MediaColumnNames.HEIGHT,
            MediaColumnNames.ORIENTATION,
            MediaColumnNames.BUCKET_DISPLAY_NAME,
        )
        if (sdk >= Build.VERSION_CODES.R) {
            columns += listOf(
                MediaColumnNames.IS_FAVORITE,
                MediaColumnNames.CAPTURE_FRAMERATE,
                MediaColumnNames.GENERATION_MODIFIED,
            )
        }
        return columns.toTypedArray()
    }

    /**
     * What [change] means for [fetchResult]: the same query run again and compared row by row. Nil when nothing
     * in it moved or changed. Every change is incremental here — two snapshots can always be diffed — and an
     * asset counts as changed when any of its properties did (a favorite toggle, an edit's new modification
     * date or length), as PhotoKit's `changedObjects` counts property changes too.
     */
    internal fun changeDetails(fetchResult: MediaStoreFetchResult): FetchResultChangeDetails? {
        val updated = if (fetchResult.query != null) {
            fetch(fetchResult.query)
        } else {
            fetchAssets(fetchResult.assets.map { it.localIdentifier }) as MediaStoreFetchResult
        }
        if (updated.assets == fetchResult.assets) return null
        val before = fetchResult.assets.associateBy { it.localIdentifier }
        val changed = updated.assets.filter { asset ->
            val previous = before[asset.localIdentifier]
            previous != null && previous != asset
        }
        return FetchResultChangeDetails(updated, hasIncrementalChanges = true, changedObjects = changed)
    }

    // MARK: - Deleting

    override suspend fun deleteAssets(assets: List<MediaAsset>) {
        if (assets.isEmpty()) return
        val presenter = presenter ?: throw PhotoLibraryError(PhotoLibraryError.Code.accessUserDenied)
        val uris = assets.map { it.contentUri.toUri() }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            // One system confirmation for every video, as PhotoKit asks once per change; it deletes them itself.
            val request = MediaStore.createDeleteRequest(resolver, uris)
            if (!presenter.startIntentSender(request.intentSender)) {
                throw PhotoLibraryError(PhotoLibraryError.Code.userCancelled)
            }
        } else {
            // Android 10 has no batch request: deleting another app's video raises a recoverable security
            // exception carrying the system's confirmation for that one video.
            for (uri in uris) deleteOne(uri, presenter)
        }
    }

    private suspend fun deleteOne(uri: Uri, presenter: PhotoLibraryPresenter) {
        try {
            withContext(Dispatchers.IO) { resolver.delete(uri, null, null) }
        } catch (e: RecoverableSecurityException) {
            if (!presenter.startIntentSender(e.userAction.actionIntent.intentSender)) {
                throw PhotoLibraryError(PhotoLibraryError.Code.userCancelled)
            }
            withContext(Dispatchers.IO) { resolver.delete(uri, null, null) }
        }
    }

    // MARK: - Change observation

    override fun register(observer: PhotoLibraryChangeObserver) {
        synchronized(this) {
            observers += observer
            if (contentObserver == null) {
                val contentObserver = object : ContentObserver(observerHandler) {
                    override fun onChange(selfChange: Boolean) {
                        observerHandler.removeCallbacks(dispatchChange)
                        observerHandler.postDelayed(dispatchChange, CHANGE_COALESCING_MILLIS)
                    }
                }
                resolver.registerContentObserver(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, true, contentObserver)
                this.contentObserver = contentObserver
            }
        }
    }

    override fun unregisterChangeObserver(observer: PhotoLibraryChangeObserver) {
        synchronized(this) {
            observers -= observer
            val registered = contentObserver
            if (observers.isEmpty() && registered != null) {
                resolver.unregisterContentObserver(registered)
                contentObserver = null
                observerHandler.removeCallbacks(dispatchChange)
            }
        }
    }

    /** A query as a fetch result keeps it, so a change can run it again. */
    internal data class Query(val selection: String, val selectionArgs: List<String>, val sortOrder: String?) {
        companion object {
            fun of(options: MediaFetchOptions, extra: MediaPredicate?): Query {
                val predicate = MediaPredicate.and(
                    listOfNotNull(
                        MediaPredicate(VIDEO_SELECTION, listOf(MediaColumnNames.MEDIA_TYPE_VIDEO.toString())),
                        options.predicate,
                        extra,
                    ),
                )
                val sortOrder = options.sortDescriptors.takeIf { it.isNotEmpty() }
                    ?.joinToString(", ") { "${it.key} ${if (it.ascending) "ASC" else "DESC"}" }
                return Query(predicate.selection, predicate.selectionArgs, sortOrder)
            }
        }
    }

    /** Column indexes resolved once per cursor. */
    private class Columns(cursor: Cursor) {
        private val id = cursor.getColumnIndexOrThrow(MediaColumnNames.ID)
        private val dateTaken = cursor.getColumnIndexOrThrow(MediaColumnNames.DATE_TAKEN)
        private val dateAdded = cursor.getColumnIndexOrThrow(MediaColumnNames.DATE_ADDED)
        private val dateModified = cursor.getColumnIndexOrThrow(MediaColumnNames.DATE_MODIFIED)
        private val duration = cursor.getColumnIndexOrThrow(MediaColumnNames.DURATION)
        private val width = cursor.getColumnIndexOrThrow(MediaColumnNames.WIDTH)
        private val height = cursor.getColumnIndexOrThrow(MediaColumnNames.HEIGHT)
        private val orientation = cursor.getColumnIndexOrThrow(MediaColumnNames.ORIENTATION)
        private val bucketName = cursor.getColumnIndexOrThrow(MediaColumnNames.BUCKET_DISPLAY_NAME)
        private val isFavorite = cursor.getColumnIndex(MediaColumnNames.IS_FAVORITE)
        private val captureFrameRate = cursor.getColumnIndex(MediaColumnNames.CAPTURE_FRAMERATE)

        fun asset(cursor: Cursor): MediaAsset {
            val localIdentifier = cursor.getLong(id).toString()
            val created = cursor.getLongOrNull(dateTaken)?.takeIf { it > 0 }?.let(Instant::ofEpochMilli)
                ?: cursor.getLongOrNull(dateAdded)?.let(Instant::ofEpochSecond)
            // MediaStore keeps a video's encoded dimensions and its rotation apart; PhotoKit's pixel size is the
            // upright one.
            val rotated = (cursor.getIntOrNull(orientation) ?: 0).mod(FULL_TURN) % HALF_TURN != 0
            val encodedWidth = cursor.getIntOrNull(width) ?: 0
            val encodedHeight = cursor.getIntOrNull(height) ?: 0
            return MediaAsset(
                localIdentifier = localIdentifier,
                contentUri = MediaAsset.contentUriFor(localIdentifier),
                creationDate = created,
                modificationDate = cursor.getLongOrNull(dateModified)?.let(Instant::ofEpochSecond),
                duration = (cursor.getLongOrNull(duration) ?: 0L) / MILLIS_PER_SECOND,
                pixelWidth = if (rotated) encodedHeight else encodedWidth,
                pixelHeight = if (rotated) encodedWidth else encodedHeight,
                isFavorite = isFavorite >= 0 && cursor.getIntOrNull(isFavorite) == 1,
                bucketName = cursor.getStringOrNull(bucketName),
                isHighFrameRate = captureFrameRate >= 0 &&
                    (cursor.getFloatOrNull(captureFrameRate) ?: 0f) > HIGH_FRAME_RATE_THRESHOLD,
            )
        }
    }

    private companion object {
        val logger = TurnipLog("PhotoLibrary")

        const val REQUESTED_KEY = "photos.libraryAuthorizationRequested"
        const val CHANGE_COALESCING_MILLIS = 150L
        const val MAX_SELECTION_ARGS = 900
        const val MILLIS_PER_SECOND = 1000.0
        const val FULL_TURN = 360
        const val HALF_TURN = 180

        /** Above the 60 fps an ordinary recording reaches: a slow-motion capture (120, 240 fps). */
        const val HIGH_FRAME_RATE_THRESHOLD = 60f
        const val VIDEO_SELECTION = "${MediaColumnNames.MEDIA_TYPE} = ?"

        @SuppressLint("InlinedApi") // Only read on 14+.
        const val PARTIAL_ACCESS_PERMISSION = Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED

        /** MediaStore's files collection: the one that answers `media_type` selections, filtered to videos. */
        val collectionUri: Uri get() = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL)

        @SuppressLint("InlinedApi") // Branches on the release.
        fun fullAccessPermission(sdk: Int): String = if (sdk >= Build.VERSION_CODES.TIRAMISU) {
            Manifest.permission.READ_MEDIA_VIDEO
        } else {
            Manifest.permission.READ_EXTERNAL_STORAGE
        }

        /** What the gallery asks for: full access, and on 14+ the partial access the dialog offers beside it. */
        fun readPermissions(sdk: Int): List<String> = if (sdk >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            listOf(fullAccessPermission(sdk), PARTIAL_ACCESS_PERMISSION)
        } else {
            listOf(fullAccessPermission(sdk))
        }
    }
}

/** A fetch's snapshot: every row of [query], materialized. */
internal class MediaStoreFetchResult(
    /** Nil for a fetch by identifiers, which a change re-runs by the same identifiers. */
    val query: MediaStorePhotoLibrary.Query?,
    val assets: List<MediaAsset>,
) : MediaFetchResult {
    override val count: Int get() = assets.size

    override fun objects(indices: IntRange): List<MediaAsset> = assets.subList(indices.first, indices.last + 1)

    override fun objectAt(index: Int): MediaAsset = assets[index]
}

/** One coalesced MediaStore notification. Each fetch result's details are worked out once, when first asked. */
private class MediaStoreChange(private val library: MediaStorePhotoLibrary) : PhotoLibraryChange {
    private val details = ConcurrentHashMap<MediaFetchResult, Result<FetchResultChangeDetails?>>()

    override fun changeDetails(fetchResult: MediaFetchResult): FetchResultChangeDetails? {
        if (fetchResult !is MediaStoreFetchResult) return null
        return details.getOrPut(fetchResult) { Result.success(library.changeDetails(fetchResult)) }.getOrNull()
    }
}

private fun Cursor.getLongOrNull(index: Int): Long? = if (isNull(index)) null else getLong(index)

private fun Cursor.getIntOrNull(index: Int): Int? = if (isNull(index)) null else getInt(index)

private fun Cursor.getFloatOrNull(index: Int): Float? = if (isNull(index)) null else getFloat(index)

private fun Cursor.getStringOrNull(index: Int): String? = if (isNull(index)) null else getString(index)
