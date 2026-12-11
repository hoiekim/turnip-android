package com.hoiekim.turnip.photos

import android.graphics.Bitmap
import com.hoiekim.turnip.foundation.CGSize
import java.io.File
import java.net.URI

/**
 * The asynchronous, cancellable requests made of the media library for a video's playable file and its
 * thumbnails: `PHImageManager`'s counterpart. Each request answers an id [cancelImageRequest] takes; a cancelled
 * request may or may not still call its handler, as PhotoKit's may or may not. [MediaStoreImageManager] is the
 * device implementation; tests script this interface the way the iOS tests subclass `PHImageManager`.
 */
interface PhotoImageManager {
    /**
     * `requestAVAsset(forVideo:options:resultHandler:)`: the video as something readable, or nil and the reason
     * in `info`. Called back on an arbitrary thread.
     */
    fun requestAVAsset(
        asset: MediaAsset,
        options: VideoRequestOptions,
        resultHandler: (RequestedVideo?, ImageRequestInfo?) -> Unit,
    ): Int

    /**
     * `requestExportSession(forVideo:options:exportPreset:resultHandler:)`: a session that writes the video to a
     * file, for a [RequestedVideo.Composition], which has none of its own.
     */
    fun requestExportSession(
        asset: MediaAsset,
        options: VideoRequestOptions,
        exportPreset: String,
        resultHandler: (ExportSession?, ImageRequestInfo?) -> Unit,
    ): Int

    /**
     * `requestImage(for:targetSize:contentMode:options:resultHandler:)`: a thumbnail of at least about
     * [targetSize] pixels. May call back twice under opportunistic delivery (degraded, then final, flagged in
     * `info`); a cached image comes back synchronously, before this returns. Called back on the main thread.
     */
    fun requestImage(
        asset: MediaAsset,
        targetSize: CGSize,
        contentMode: ImageContentMode,
        options: ImageRequestOptions?,
        resultHandler: (Bitmap?, ImageRequestInfo?) -> Unit,
    ): Int

    fun cancelImageRequest(requestID: Int)

    companion object {
        /** `PHImageManager.default()`. */
        val default: PhotoImageManager by lazy { MediaStoreImageManager() }

        /** `AVAssetExportPresetHighestQuality`. */
        const val exportPresetHighestQuality = "HighestQuality"
    }
}

/**
 * `PHCachingImageManager`: a [PhotoImageManager] that decodes ahead of the screen. Nothing is cached on its own —
 * only what [startCachingImages] is handed — and a cache hit needs the same size, content mode and options the
 * prefetch used.
 */
interface PhotoCachingImageManager : PhotoImageManager {
    var allowsCachingHighQualityImages: Boolean

    fun startCachingImages(
        assets: List<MediaAsset>,
        targetSize: CGSize,
        contentMode: ImageContentMode,
        options: ImageRequestOptions?,
    )

    fun stopCachingImages(
        assets: List<MediaAsset>,
        targetSize: CGSize,
        contentMode: ImageContentMode,
        options: ImageRequestOptions?,
    )

    fun stopCachingImagesForAllAssets()
}

/**
 * What a video request hands back: `AVAsset`'s two shapes. A MediaStore video is always [Url], its content URI,
 * which the app reads directly — Android's library has no cloud-only originals and no compositions — but the
 * resolver keeps PhotoKit's two paths behind this seam.
 */
sealed interface RequestedVideo {
    /** A readable video (`AVURLAsset`): a `content://` URI, or a `file:` URI for a file of the app's own. */
    data class Url(val url: URI) : RequestedVideo

    /** A video with no file of its own (`AVComposition`): it has to be exported to one. */
    data object Composition : RequestedVideo
}

/** The info dictionary PhotoKit hands each result handler, typed. */
data class ImageRequestInfo(
    /** `PHImageCancelledKey`. */
    val isCancelled: Boolean = false,
    /** `PHImageErrorKey`. */
    val error: Throwable? = null,
    /** `PHImageResultIsDegradedKey`. */
    val isDegraded: Boolean = false,
)

/** `PHImageContentMode`. */
enum class ImageContentMode {
    aspectFit,
    aspectFill,
}

/** `PHImageRequestOptions`. */
class ImageRequestOptions {
    enum class DeliveryMode { opportunistic, highQualityFormat, fastFormat }

    enum class ResizeMode { none, fast, exact }

    var deliveryMode: DeliveryMode = DeliveryMode.opportunistic
    var resizeMode: ResizeMode = ResizeMode.fast
    var isNetworkAccessAllowed: Boolean = false
}

/** `PHVideoRequestOptions`. */
class VideoRequestOptions {
    enum class Version { current, original }

    enum class DeliveryMode { automatic, highQualityFormat, mediumQualityFormat, fastFormat }

    var isNetworkAccessAllowed: Boolean = false
    var version: Version = Version.current
    var deliveryMode: DeliveryMode = DeliveryMode.automatic

    /** Download progress, 0…1, reported only while the library fetches the video from the network. */
    var progressHandler: ((Double) -> Unit)? = null
}

/** `AVAssetExportSession`, as the resolver drives it. */
interface ExportSession {
    enum class Status { unknown, waiting, exporting, completed, failed, cancelled }

    var outputFile: File?
    val status: Status
    val error: Throwable?

    /** Writes the video to [outputFile]; returns once [status] is final. Cancelling the caller cancels it. */
    suspend fun export()

    /** Callable from any thread. */
    fun cancelExport()
}
