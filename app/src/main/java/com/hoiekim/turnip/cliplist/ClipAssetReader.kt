package com.hoiekim.turnip.cliplist

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import androidx.core.net.toUri
import com.hoiekim.turnip.foundation.AppEnvironment
import com.hoiekim.turnip.foundation.CGAffineTransform
import com.hoiekim.turnip.foundation.CGSize
import com.hoiekim.turnip.foundation.CMTime
import com.hoiekim.turnip.foundation.TimeInterval
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.URI
import kotlin.math.roundToLong

/**
 * What Clip List reads of its source video: the iOS code's `AVAsset` loads (`load(.duration)`,
 * `loadTracks(withMediaType: .video)` and the track's geometry) and `AVAssetImageGenerator`'s one-frame decode,
 * behind an interface so the list's logic runs in plain JVM tests with a fake, as the iOS tests run it over an
 * asset that resolves to nothing.
 *
 * The asset is the video's URI, `AVURLAsset`'s URL: a `content://` URI for a gallery video, `file:` for a draft's
 * take.
 *
 * Android hands every frame upright — `MediaMetadataRetriever` applies the track's rotation, and so does ExoPlayer
 * ahead of its video effects — so a track is described here as already upright: [ClipVideoTrack.naturalSize] is
 * the displayed size and [ClipVideoTrack.preferredTransform] the identity. Every crop and follow-crop transform
 * the iOS code composes with `preferredTransform` then works unchanged on the frames Android delivers.
 */
interface ClipAssetReader {
    /** The video's duration in seconds; `null` when it can't be read, or isn't finite and positive. */
    suspend fun duration(asset: URI): TimeInterval?

    /** The video track's geometry; `null` for an asset with no video track or one that can't be read. */
    suspend fun videoTrack(asset: URI): ClipVideoTrack?

    /**
     * The upright frame at [time], no larger than [maxPixelSize]: exactly that frame when [tolerance] is zero, a
     * nearby one otherwise. `null` when it can't be decoded.
     */
    suspend fun frame(asset: URI, time: TimeInterval, tolerance: TimeInterval, maxPixelSize: CGSize): Bitmap?
}

/** A video track's geometry and timing, as the iOS code loads them off an `AVAssetTrack`. */
data class ClipVideoTrack(
    val naturalSize: CGSize,
    val preferredTransform: CGAffineTransform,
    val nominalFrameRate: Float,
    /** The track's exact frame spacing; [CMTime.invalid] when it can't be read, as on Android. */
    val minFrameDuration: CMTime,
)

/** An asset that resolves to nothing: every load fails, as an `AVURLAsset` over `/dev/null` does. */
object UnreadableClipAsset : ClipAssetReader {
    override suspend fun duration(asset: URI): TimeInterval? = null

    override suspend fun videoTrack(asset: URI): ClipVideoTrack? = null

    override suspend fun frame(asset: URI, time: TimeInterval, tolerance: TimeInterval, maxPixelSize: CGSize): Bitmap? =
        null
}

/** [ClipAssetReader] over `MediaMetadataRetriever` and `MediaExtractor`, off the main thread. */
class MediaClipAssetReader(private val context: () -> Context = { AppEnvironment.appContext }) : ClipAssetReader {
    override suspend fun duration(asset: URI): TimeInterval? = withContext(Dispatchers.IO) {
        retrieving(asset, context) { retriever ->
            val millis = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
            millis?.let { it / 1000.0 }?.takeIf { it.isFinite() && it > 0 }
        }
    }

    override suspend fun videoTrack(asset: URI): ClipVideoTrack? = withContext(Dispatchers.IO) {
        val size = retrieving(asset, context) { retriever ->
            val hasVideo = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO) == "yes"
            if (!hasVideo) return@retrieving null
            val width = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull()
            val height = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull()
            val rotation =
                retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            if (width == null || height == null) return@retrieving null
            if (rotation % 180 != 0) {
                CGSize(height.toDouble(), width.toDouble())
            } else {
                CGSize(width.toDouble(), height.toDouble())
            }
        } ?: return@withContext null
        ClipVideoTrack(
            naturalSize = size,
            preferredTransform = CGAffineTransform.identity,
            nominalFrameRate = nominalFrameRate(asset),
            minFrameDuration = CMTime.invalid,
        )
    }

    override suspend fun frame(asset: URI, time: TimeInterval, tolerance: TimeInterval, maxPixelSize: CGSize): Bitmap? =
        withContext(Dispatchers.IO) { retrieving(asset, context) { frame(it, time, tolerance, maxPixelSize) } }

    /** The track's nominal rate (`MediaFormat.KEY_FRAME_RATE`), 0 when it isn't recorded, as on iOS. */
    private fun nominalFrameRate(asset: URI): Float {
        val extractor = MediaExtractor()
        return try {
            when (asset.scheme) {
                "file", null -> extractor.setDataSource(asset.path)
                else -> extractor.setDataSource(context(), asset.toString().toUri(), null)
            }
            (0 until extractor.trackCount).asSequence()
                .map { extractor.getTrackFormat(it) }
                .firstOrNull { it.getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true }
                ?.let { format ->
                    if (!format.containsKey(MediaFormat.KEY_FRAME_RATE)) return@let 0f
                    try {
                        format.getInteger(MediaFormat.KEY_FRAME_RATE).toFloat()
                    } catch (_: ClassCastException) {
                        format.getFloat(MediaFormat.KEY_FRAME_RATE)
                    }
                } ?: 0f
        } catch (_: Exception) {
            0f
        } finally {
            extractor.release()
        }
    }

    companion object {
        /**
         * The frame at [time]: `OPTION_CLOSEST` decodes exactly that frame, as an `AVAssetImageGenerator` with zero
         * tolerances does; a tolerance takes the nearest sync frame instead. Scaled down to fit [maxPixelSize] like
         * the generator's `maximumSize`, never up.
         */
        internal fun frame(
            retriever: MediaMetadataRetriever,
            time: TimeInterval,
            tolerance: TimeInterval,
            maxPixelSize: CGSize,
        ): Bitmap? {
            val timeUs = (time * 1_000_000).roundToLong().coerceAtLeast(0)
            val option = if (tolerance > 0) {
                MediaMetadataRetriever.OPTION_CLOSEST_SYNC
            } else {
                MediaMetadataRetriever.OPTION_CLOSEST
            }
            val width = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
            val height = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
            val fits = width > 0 && height > 0 &&
                maxOf(width, height) <= maxOf(maxPixelSize.width, maxPixelSize.height) &&
                minOf(width, height) <= minOf(maxPixelSize.width, maxPixelSize.height)
            return if (fits) {
                retriever.getFrameAtTime(timeUs, option)
            } else {
                retriever.getScaledFrameAtTime(timeUs, option, maxPixelSize.width.toInt(), maxPixelSize.height.toInt())
            }
        }

        /** Runs [read] over a retriever opened on [asset], released after; `null` when it can't be opened. */
        internal fun <T> retrieving(asset: URI, context: () -> Context, read: (MediaMetadataRetriever) -> T?): T? {
            val retriever = MediaMetadataRetriever()
            return try {
                when (asset.scheme) {
                    "file", null -> retriever.setDataSource(asset.path)
                    else -> retriever.setDataSource(context(), asset.toString().toUri())
                }
                read(retriever)
            } catch (_: Exception) {
                null
            } finally {
                try {
                    retriever.release()
                } catch (_: Exception) {
                    // Releasing a retriever that never opened.
                }
            }
        }
    }
}
