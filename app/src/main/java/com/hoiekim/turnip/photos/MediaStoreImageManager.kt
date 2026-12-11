package com.hoiekim.turnip.photos

import android.content.ContentResolver
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.util.LruCache
import android.util.Size
import androidx.core.net.toUri
import com.hoiekim.turnip.foundation.AppEnvironment
import com.hoiekim.turnip.foundation.CGSize
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.net.URI
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * [PhotoCachingImageManager] over MediaStore: `PHCachingImageManager`'s counterpart.
 *
 * - **Videos.** A MediaStore video is its content URI, readable by the app directly: there is no cloud-only
 *   original to download and no composition to export, so a video request checks the row still opens and
 *   answers [RequestedVideo.Url] at once, never reporting download progress. [requestExportSession] still
 *   answers a session — a byte copy of the video into the file the resolver names — so the resolver's export
 *   path stays whole behind the seam.
 * - **Thumbnails.** `ContentResolver.loadThumbnail` (MediaProvider's own cached thumbnails), two decodes at a time,
 *   into an in-memory LRU keyed by identifier, size and content mode — a hit needs the same size and mode the
 *   prefetch used, as PhotoKit's does. Nothing is written to disk (docs/PRIVACY.md). A hit is delivered
 *   synchronously; anything else on the main thread, once, final: MediaStore has no degraded first pass.
 *
 * The context is read on first use, so constructing one touches nothing (the view models build theirs eagerly).
 */
class MediaStoreImageManager(context: () -> Context = { AppEnvironment.appContext }) : PhotoCachingImageManager {
    private val context: Context by lazy(context)
    private val resolver: ContentResolver get() = context.contentResolver

    /** Kept for PhotoKit parity; MediaStore thumbnails come in one quality, so it changes nothing here. */
    override var allowsCachingHighQualityImages: Boolean = true

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val decodeDispatcher = Dispatchers.IO.limitedParallelism(DECODE_PARALLELISM)
    private val nextRequestID = AtomicInteger(0)
    private val requests = ConcurrentHashMap<Int, Job>()

    private val lock = Any()

    /** Created on the first decode, so a manager that never decodes never builds one. */
    private var cache: LruCache<ThumbnailKey, Bitmap>? = null

    /** In-flight decodes, shared by every request and prefetch of the same key. */
    private val loads = HashMap<ThumbnailKey, Load>()

    private data class ThumbnailKey(
        val localIdentifier: String,
        val width: Int,
        val height: Int,
        val contentMode: ImageContentMode,
    )

    private class Load(val deferred: Deferred<Bitmap>) {
        /** Requests awaiting this decode: while any is, a prefetch stopping doesn't cancel it. */
        var waiters = 0

        /** Whether the caching window still wants it. */
        var isPrefetch = false
    }

    // MARK: - Videos

    override fun requestAVAsset(
        asset: MediaAsset,
        options: VideoRequestOptions,
        resultHandler: (RequestedVideo?, ImageRequestInfo?) -> Unit,
    ): Int = launchRequest {
        val outcome = runCatching {
            resolver.openFileDescriptor(asset.contentUri.toUri(), "r")?.close()
                ?: throw FileNotFoundException(asset.contentUri)
        }
        // A cancelled request isn't called back, which the resolver allows for.
        currentCoroutineContext().ensureActive()
        outcome.fold(
            onSuccess = { resultHandler(RequestedVideo.Url(URI(asset.contentUri)), null) },
            onFailure = { resultHandler(null, ImageRequestInfo(error = it)) },
        )
    }

    override fun requestExportSession(
        asset: MediaAsset,
        options: VideoRequestOptions,
        exportPreset: String,
        resultHandler: (ExportSession?, ImageRequestInfo?) -> Unit,
    ): Int = launchRequest {
        resultHandler(ContentCopyExportSession(resolver, asset.contentUri.toUri()), null)
    }

    // MARK: - Thumbnails

    override fun requestImage(
        asset: MediaAsset,
        targetSize: CGSize,
        contentMode: ImageContentMode,
        options: ImageRequestOptions?,
        resultHandler: (Bitmap?, ImageRequestInfo?) -> Unit,
    ): Int {
        val key = key(asset, targetSize, contentMode)
        val cached = synchronized(lock) { cache?.get(key) }
        if (cached != null) {
            resultHandler(cached, ImageRequestInfo())
            return nextRequestID.incrementAndGet()
        }
        return launchRequest {
            val load = acquire(key, asset, prefetch = false)
            try {
                val outcome = try {
                    Result.success(load.deferred.await())
                } catch (e: CancellationException) {
                    // This request cancelled: no callback. The shared decode cancelled under it: report that.
                    currentCoroutineContext().ensureActive()
                    Result.failure(e)
                } catch (e: IOException) {
                    Result.failure(e)
                } catch (e: RuntimeException) {
                    Result.failure(e)
                }
                withContext(Dispatchers.Main) {
                    ensureActive()
                    val error = outcome.exceptionOrNull()
                    resultHandler(
                        outcome.getOrNull(),
                        ImageRequestInfo(isCancelled = error is CancellationException, error = error),
                    )
                }
            } finally {
                release(key, load)
            }
        }
    }

    override fun cancelImageRequest(requestID: Int) {
        requests.remove(requestID)?.cancel()
    }

    override fun startCachingImages(
        assets: List<MediaAsset>,
        targetSize: CGSize,
        contentMode: ImageContentMode,
        options: ImageRequestOptions?,
    ) {
        for (asset in assets) {
            val key = key(asset, targetSize, contentMode)
            synchronized(lock) {
                if (cache?.get(key) == null) acquire(key, asset, prefetch = true)
            }
        }
    }

    override fun stopCachingImages(
        assets: List<MediaAsset>,
        targetSize: CGSize,
        contentMode: ImageContentMode,
        options: ImageRequestOptions?,
    ) {
        synchronized(lock) {
            for (asset in assets) {
                val key = key(asset, targetSize, contentMode)
                cache?.remove(key)
                loads[key]?.let { stopPrefetch(key, it) }
            }
        }
    }

    override fun stopCachingImagesForAllAssets() {
        synchronized(lock) {
            cache?.evictAll()
            for ((key, load) in loads.entries.toList()) stopPrefetch(key, load)
        }
    }

    private fun stopPrefetch(key: ThumbnailKey, load: Load) {
        load.isPrefetch = false
        if (load.waiters == 0) {
            load.deferred.cancel()
            loads.remove(key)
        }
    }

    private fun acquire(key: ThumbnailKey, asset: MediaAsset, prefetch: Boolean): Load = synchronized(lock) {
        val load = loads[key] ?: Load(scope.async(decodeDispatcher, start = CoroutineStart.LAZY) { decode(asset, key) })
            .also { load ->
                loads[key] = load
                load.deferred.invokeOnCompletion { failure -> finished(key, load, failure) }
                load.deferred.start()
            }
        if (prefetch) load.isPrefetch = true else load.waiters += 1
        load
    }

    private fun release(key: ThumbnailKey, load: Load) = synchronized(lock) {
        load.waiters -= 1
        // A tile that scrolled away before its decode finished, with no prefetch interest left in it.
        if (load.waiters == 0 && !load.isPrefetch && !load.deferred.isCompleted) {
            load.deferred.cancel()
            if (loads[key] === load) loads.remove(key)
        }
    }

    private fun finished(key: ThumbnailKey, load: Load, failure: Throwable?) = synchronized(lock) {
        if (loads[key] === load) loads.remove(key)
        if (failure == null) cacheOrCreate().put(key, load.deferred.getCompleted())
    }

    private suspend fun decode(asset: MediaAsset, key: ThumbnailKey): Bitmap {
        currentCoroutineContext().ensureActive()
        return resolver.loadThumbnail(asset.contentUri.toUri(), Size(key.width, key.height), null)
    }

    private fun cacheOrCreate(): LruCache<ThumbnailKey, Bitmap> = cache ?: run {
        val budget = minOf(Runtime.getRuntime().maxMemory() / CACHE_MEMORY_FRACTION, MAX_CACHE_BYTES).toInt()
        object : LruCache<ThumbnailKey, Bitmap>(max(budget, 1)) {
            override fun sizeOf(key: ThumbnailKey, value: Bitmap): Int = value.allocationByteCount
        }.also { cache = it }
    }

    private fun key(asset: MediaAsset, targetSize: CGSize, contentMode: ImageContentMode) = ThumbnailKey(
        asset.localIdentifier,
        max(targetSize.width.roundToInt(), 1),
        max(targetSize.height.roundToInt(), 1),
        contentMode,
    )

    /** Starts [block] as a request with an id; the id is registered before the request can finish. */
    private fun launchRequest(block: suspend CoroutineScope.() -> Unit): Int {
        val id = nextRequestID.incrementAndGet()
        val job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                block()
            } finally {
                requests.remove(id)
            }
        }
        requests[id] = job
        job.start()
        return id
    }

    private companion object {
        const val DECODE_PARALLELISM = 2

        /** At most an eighth of the heap, and no more than this: a few screens of tiles is tens of megabytes. */
        const val CACHE_MEMORY_FRACTION = 8L
        const val MAX_CACHE_BYTES = 96L * 1024 * 1024
    }
}

/**
 * The "export" a MediaStore video takes when the resolver asks for one: its bytes copied into [outputFile].
 * Cancellable from any thread ([cancelExport]) and by cancelling the caller.
 */
private class ContentCopyExportSession(private val resolver: ContentResolver, private val uri: Uri) : ExportSession {
    @Volatile
    override var outputFile: File? = null

    @Volatile
    override var status: ExportSession.Status = ExportSession.Status.waiting
        private set

    @Volatile
    override var error: Throwable? = null
        private set

    @Volatile
    private var cancelRequested = false

    override suspend fun export() {
        val output = outputFile
        if (output == null) {
            error = IllegalStateException("No output file")
            status = ExportSession.Status.failed
            return
        }
        status = ExportSession.Status.exporting
        try {
            withContext(Dispatchers.IO) {
                val input = resolver.openInputStream(uri) ?: throw FileNotFoundException(uri.toString())
                input.use { source ->
                    output.outputStream().use { sink ->
                        val buffer = ByteArray(COPY_BUFFER_BYTES)
                        while (!cancelRequested) {
                            ensureActive()
                            val read = source.read(buffer)
                            if (read < 0) break
                            sink.write(buffer, 0, read)
                        }
                    }
                }
            }
            status = if (cancelRequested) ExportSession.Status.cancelled else ExportSession.Status.completed
        } catch (e: CancellationException) {
            status = ExportSession.Status.cancelled
            throw e
        } catch (e: IOException) {
            error = e
            status = ExportSession.Status.failed
        } catch (e: SecurityException) {
            error = e
            status = ExportSession.Status.failed
        }
    }

    override fun cancelExport() {
        cancelRequested = true
    }

    private companion object {
        const val COPY_BUFFER_BYTES = 1 shl 16
    }
}
