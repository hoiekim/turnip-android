package com.hoiekim.turnip.home

import com.hoiekim.turnip.camera.CameraCaptureViewModel
import com.hoiekim.turnip.foundation.AppDirectories
import com.hoiekim.turnip.foundation.uuidString
import com.hoiekim.turnip.livepose.PoseFrameStore
import com.hoiekim.turnip.photos.ExportSession
import com.hoiekim.turnip.photos.ImageRequestInfo
import com.hoiekim.turnip.photos.MediaAsset
import com.hoiekim.turnip.photos.PhotoImageManager
import com.hoiekim.turnip.photos.PhotoLibraryError
import com.hoiekim.turnip.photos.RequestedVideo
import com.hoiekim.turnip.photos.VideoRequestOptions
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.File
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.URI
import java.net.UnknownHostException
import java.time.Instant
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.ReentrantLock
import javax.net.ssl.SSLException
import kotlin.concurrent.withLock
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Why a picked video couldn't be turned into a readable one. Deliberately separate from `PoseError` (and from
 * whatever the pipeline will throw): a failed download is a connectivity problem the user can fix, not an
 * analysis failure, and the UI should say so.
 */
sealed class VideoResolutionError(message: String, cause: Throwable?) : Exception(message, cause) {
    /**
     * The video lives only in the cloud and fetching it failed — no network, signed out, download interrupted.
     * (iOS: an iCloud-only asset. MediaStore lists local files only, so the device library never raises it.)
     */
    class ICloudDownloadFailed(val underlying: Throwable?) :
        VideoResolutionError(describe("Couldn't download this video. Check your connection and try again.", underlying), underlying)

    /** The library handed back a composition (slow-mo, edited) and exporting it to a file failed. */
    class ExportFailed(val underlying: Throwable?) :
        VideoResolutionError(describe("Couldn't prepare this video for analysis.", underlying), underlying)

    /** The library returned nothing and gave no reason (video deleted mid-flight, unsupported format). */
    class Unavailable(val underlying: Throwable?) :
        VideoResolutionError(describe("This video isn't available.", underlying), underlying)

    private companion object {
        /** Appends the underlying error's own description, never substitutes it. */
        fun describe(message: String, underlying: Throwable?): String {
            if (underlying == null) return message
            return "$message (${underlying.localizedMessage ?: underlying.javaClass.simpleName})"
        }
    }
}

/**
 * Where a [PhotoVideoResolver.resolve] call currently is, so the UI can label each phase honestly instead of
 * branching on whether a bare download fraction happens to be non-nil.
 */
sealed class ResolutionProgress {
    /**
     * A download is in flight, with the library's 0…1 fraction. Only videos the library actually downloads ever
     * report this; a local one resolves without a single event.
     */
    data class Downloading(val value: Double) : ResolutionProgress()

    /**
     * The download (if there was one) finished and the composition export started. Emitted exactly once,
     * immediately before the export begins — never for videos that resolve to a URI directly.
     */
    data object Exporting : ResolutionProgress()
}

/**
 * Resolves a [MediaAsset] to a URI the pipeline can read.
 *
 * The common case is free: the library answers a readable URI for an ordinary recording, and that object is
 * handed on as-is. On Android that is always the case — a MediaStore video is its content URI, readable directly,
 * with nothing to download — so resolution completes at once. The two slower paths PhotoKit has stay behind the
 * [imageManager] seam, with their progress reporting, because the UI's progress surfaces are built on them:
 *
 * - **Cloud-only videos.** Network access is allowed, so the library downloads first and reports
 *   [ResolutionProgress.Downloading] fractions through `onProgress`. Failures surface as
 *   [VideoResolutionError.ICloudDownloadFailed], not a generic error.
 * - **Compositions.** A video with no file of its own is exported to a temp file and returned as that file's URI;
 *   the export is reported as [ResolutionProgress.Exporting], a second, often slower phase the download bar must
 *   not pretend to measure.
 *
 * Cancelling the calling coroutine cancels the in-flight request or export.
 */
data class PhotoVideoResolver(val imageManager: PhotoImageManager = PhotoImageManager.default) {
    suspend fun resolve(asset: MediaAsset, onProgress: (ResolutionProgress) -> Unit): URI {
        val options = VideoRequestOptions()
        options.isNetworkAccessAllowed = true
        options.version = VideoRequestOptions.Version.current
        // The pipeline crops from the full frame, so never accept a downscaled cloud rendition.
        options.deliveryMode = VideoRequestOptions.DeliveryMode.highQualityFormat
        // The library only calls this while downloading, which is also how we know a subsequent failure was a
        // download failure rather than a local one. Set from the progress callback, read from the result
        // handler — possibly on different threads.
        val sawDownload = AtomicBoolean(false)
        options.progressHandler = { progress ->
            sawDownload.set(true)
            onProgress(ResolutionProgress.Downloading(progress))
        }

        val video: RequestedVideo = request(
            errorKind = { underlying ->
                if (sawDownload.get() || looksLikeNetworkError(underlying)) {
                    VideoResolutionError.ICloudDownloadFailed(underlying)
                } else {
                    VideoResolutionError.Unavailable(underlying)
                }
            },
        ) { handler ->
            imageManager.requestAVAsset(asset, options) { video, info -> handler(video, info) }
        }

        if (video is RequestedVideo.Url) {
            return video.url
        }
        // Don't start an export the user has already backed out of.
        currentCoroutineContext().ensureActive()
        // The download phase (if there was one) is over: report the composition export so the UI drops the
        // determinate download bar instead of leaving it parked at 100%.
        onProgress(ResolutionProgress.Exporting)
        return export(asset, options)
    }

    // MARK: - Composition export

    private suspend fun export(asset: MediaAsset, options: VideoRequestOptions): URI {
        // Not passthrough: slow-mo compositions carry time-scaled segments that passthrough can't re-mux.
        val session: ExportSession = request(errorKind = { VideoResolutionError.ExportFailed(it) }) { handler ->
            imageManager.requestExportSession(
                asset,
                options,
                exportPreset = PhotoImageManager.exportPresetHighestQuality,
            ) { session, info -> handler(session, info) }
        }

        val outputFile = AppDirectories.temporary
            .resolve("$temporaryExportFilenamePrefix${UUID.randomUUID().uuidString}.mp4")
        session.outputFile = outputFile

        // A failed or cancelled export leaves a half-written file nobody owns (no SelectedVideo is ever created
        // on the throw path); remove it here so a failed export cleans up in-session instead of waiting for the
        // next launch sweep.
        var exportSucceeded = false
        try {
            try {
                session.export()
            } catch (e: CancellationException) {
                session.cancelExport()
                throw e
            }
            when (session.status) {
                ExportSession.Status.completed -> {
                    exportSucceeded = true
                    return outputFile.toURI()
                }
                ExportSession.Status.cancelled -> throw CancellationException("The export was cancelled")
                else -> throw VideoResolutionError.ExportFailed(session.error)
            }
        } finally {
            if (!exportSucceeded) outputFile.delete()
        }
    }

    // MARK: - Library request → suspend

    /**
     * Bridges one callback-style library request into a suspending call, honoring cancellation. [start] kicks off
     * the request and returns its id; the handler it's given receives the result and the request's info.
     */
    private suspend fun <T : Any> request(
        errorKind: (Throwable?) -> VideoResolutionError,
        start: (handler: (T?, ImageRequestInfo?) -> Unit) -> Int,
    ): T {
        val box = RequestBox<T>(imageManager)
        return suspendCancellableCoroutine { continuation ->
            box.store(continuation)
            // Runs at once when the caller is already cancelled on entry, ahead of the request: the box then
            // cancels the request as soon as its id is known.
            continuation.invokeOnCancellation { box.cancel() }
            val requestID = start { value, info -> box.resume(result(value, info, errorKind)) }
            box.began(requestID)
        }
    }

    companion object {
        /**
         * Filename prefix for the composition exports [export] writes into the temporary directory. A bare UUID
         * would be indistinguishable from every other temp file; the prefix lets [deleteTemporaryExport] and
         * [deleteOrphanedTemporaryExports] recognize files this resolver created — and only those.
         */
        const val temporaryExportFilenamePrefix = "turnip-composition-export-"

        /**
         * Deletes the backing file of a resolved video when it is a composition export this resolver created.
         * An ordinary library video resolves to its content URI — deleting what that names would delete the
         * user's video — so only a `file:` URI sitting directly in `AppDirectories.temporary` *and* carrying
         * [temporaryExportFilenamePrefix] is removed. Anything else is left alone; this is best-effort cleanup,
         * so failures are swallowed.
         */
        fun deleteTemporaryExport(asset: URI) {
            if (asset.scheme != "file") return
            val file = try {
                File(asset).absoluteFile.normalize()
            } catch (_: IllegalArgumentException) {
                return
            }
            if (!file.name.startsWith(temporaryExportFilenamePrefix) ||
                file.parentFile != AppDirectories.temporary.absoluteFile.normalize()
            ) {
                return
            }
            file.delete()
        }

        /**
         * Removes composition exports orphaned by sessions that never reached their cleanup (crash, force-stop,
         * process death). Called once at launch from `TurnipApplication`; without it a user who opens many
         * slow-mo videos would accumulate gigabytes in the cache invisibly.
         *
         * The sweep runs off the main thread, concurrently with the resolution path, so this session could
         * already be exporting a fresh composition while the sweep is still running. To close that race, only
         * files dated before [launchDate] are deleted; anything written after launch belongs to this session.
         */
        fun deleteOrphanedTemporaryExports(launchDate: Instant) {
            deleteOrphanedTemporaryFiles(temporaryExportFilenamePrefix, launchDate)
        }

        /**
         * Removes recordings orphaned by sessions that never reached the camera's cleanup — the same leak the
         * export sweep bounds, for the camera's temp files. Called at launch beside the export sweep, with the
         * same launch-date bound.
         */
        fun deleteOrphanedTemporaryRecordings(launchDate: Instant) {
            deleteOrphanedTemporaryFiles(CameraCaptureViewModel.recordingFilenamePrefix, launchDate)
        }

        /**
         * Removes live-pose stores orphaned by sessions that never reached their cleanup — the same leak the
         * export sweep bounds, for the drain's temp files. Called at launch beside the export sweep, with the
         * same launch-date bound.
         */
        fun deleteOrphanedTemporaryPoseStores(launchDate: Instant) {
            deleteOrphanedTemporaryFiles(PoseFrameStore.temporaryFilenamePrefix, launchDate)
        }

        /**
         * A file's date is its last modification: Android exposes no file creation time, and a scratch file is
         * written once, from when it is created until it is finished, so a file written by this session is dated
         * after launch either way. An unreadable date (0) reads as long ago: the sweep's job is to bound
         * accumulation, and a file with no date cannot be proven new.
         */
        private fun deleteOrphanedTemporaryFiles(prefix: String, launchDate: Instant) {
            val files = AppDirectories.temporary.listFiles() ?: return
            for (file in files) {
                if (!file.name.startsWith(prefix)) continue
                val created = Instant.ofEpochMilli(file.lastModified())
                if (created < launchDate) {
                    file.delete()
                }
            }
        }

        private fun <T : Any> result(
            value: T?,
            info: ImageRequestInfo?,
            errorKind: (Throwable?) -> VideoResolutionError,
        ): Result<T> {
            if (value != null) {
                return Result.success(value)
            }
            if (info?.isCancelled == true) {
                return Result.failure(CancellationException("The library cancelled the request"))
            }
            return Result.failure(errorKind(info?.error))
        }

        /**
         * A failed download shows up either as a URL-loading failure (a host that doesn't resolve, a dropped or
         * timed-out socket, a failed TLS handshake) or as one of the library's two network codes; neither is
         * surfaced as a typed "download failed".
         */
        private fun looksLikeNetworkError(error: Throwable?): Boolean = when (error) {
            null -> false
            is UnknownHostException, is SocketException, is SocketTimeoutException, is SSLException -> true
            is PhotoLibraryError ->
                error.code == PhotoLibraryError.Code.networkAccessRequired ||
                    error.code == PhotoLibraryError.Code.networkError
            else -> false
        }
    }
}

/**
 * Holds the continuation and request id for one in-flight library request so it is resumed exactly once, from
 * whichever arrives first: the result handler, or cancellation. Guards against the library calling the handler
 * after cancellation (or not at all — nothing promises a callback for a cancelled request, so cancellation ends
 * the wait itself, through the cancellable continuation).
 *
 * Cancellation can also arrive *before* the request id exists — the caller cancelled on entry, or while [start]
 * runs — so [began] cancels the request as soon as its id is known.
 */
private class RequestBox<T : Any>(private val imageManager: PhotoImageManager) {
    private val lock = ReentrantLock()
    private var continuation: CancellableContinuation<T>? = null
    private var requestID: Int? = null
    private var isCancelled = false

    fun store(continuation: CancellableContinuation<T>) {
        lock.withLock { this.continuation = continuation }
    }

    /**
     * Records the request id once the library returns it. If cancellation already happened (a race the result
     * handler can't see), cancel the request now that we finally have its id.
     */
    fun began(requestID: Int) {
        val cancelNow = lock.withLock {
            this.requestID = requestID
            isCancelled
        }
        if (cancelNow) {
            imageManager.cancelImageRequest(requestID)
        }
    }

    fun resume(result: Result<T>) {
        val continuation = lock.withLock {
            val pending = continuation
            continuation = null
            pending
        } ?: return
        result.fold(
            onSuccess = { continuation.resume(it) },
            onFailure = { continuation.resumeWithException(it) },
        )
    }

    fun cancel() {
        val requestID = lock.withLock {
            isCancelled = true
            continuation = null
            requestID
        }
        if (requestID != null) {
            imageManager.cancelImageRequest(requestID)
        }
    }
}
