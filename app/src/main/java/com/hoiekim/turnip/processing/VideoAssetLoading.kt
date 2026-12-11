package com.hoiekim.turnip.processing

import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import com.hoiekim.turnip.foundation.AppEnvironment
import com.hoiekim.turnip.foundation.CMTime
import com.hoiekim.turnip.foundation.CMTimeRange
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.URI

/**
 * What a run reads off the video's file itself, apart from decoding its frames: on iOS the `AVURLAsset` loads
 * `loadTracks(withMediaType: .video)`, `load(.duration)`, the track's `load(.nominalFrameRate)` and
 * `load(.timeRange)`, and `VideoPoseArchive.Fingerprint.of(asset)`. iOS needs no seam here — its tests read a real
 * file `TestVideoWriter` writes — but a plain JVM test can't open a video, so the pipeline takes these through this
 * interface: [MediaVideoAssetLoader] on the device, a fake that describes the same file in the JVM tests.
 *
 * The asset is the readable video `SelectedVideo.asset` carries: a `content://` URI for a gallery video, a
 * `file://` URI for a draft's take.
 */
interface VideoAssetLoading {
    /** The asset's first video track, or null when it has none. Throws when the file can't be read. */
    suspend fun loadVideoTrack(asset: URI): VideoAssetTrack?

    /** The asset's length, the container's own figure. Throws when the file can't be read. */
    suspend fun loadDuration(asset: URI): CMTime

    /** The file's fingerprint ([VideoPoseArchive.Fingerprint.of]); null when it can't be read. */
    suspend fun fingerprint(asset: URI): VideoPoseArchive.Fingerprint?
}

/**
 * A video track's timing, what the pipeline loads off `AVAssetTrack`: the rate it declares (0 when it declares
 * none) and the stretch of the file it spans.
 */
data class VideoAssetTrack(
    val nominalFrameRate: Float,
    val timeRange: CMTimeRange,
)

/**
 * [VideoAssetLoading] over the platform's media stack: `MediaExtractor` for the tracks and their timing, with
 * `MediaMetadataRetriever`'s frame count standing in for a frame rate the container doesn't declare.
 */
class MediaVideoAssetLoader(
    private val context: () -> Context = { AppEnvironment.appContext },
) : VideoAssetLoading {
    override suspend fun loadVideoTrack(asset: URI): VideoAssetTrack? = withContext(Dispatchers.IO) {
        val extractor = openExtractor(context(), asset)
        try {
            val index = (0 until extractor.trackCount).firstOrNull { isVideo(extractor.getTrackFormat(it)) }
                ?: return@withContext null
            val format = extractor.getTrackFormat(index)
            val duration = if (format.containsKey(MediaFormat.KEY_DURATION)) {
                CMTime.fromMicroseconds(format.getLong(MediaFormat.KEY_DURATION))
            } else {
                CMTime.invalid
            }
            VideoAssetTrack(
                nominalFrameRate = declaredFrameRate(format) ?: countedFrameRate(asset, duration) ?: 0f,
                timeRange = CMTimeRange(CMTime.zero, duration),
            )
        } finally {
            extractor.release()
        }
    }

    override suspend fun loadDuration(asset: URI): CMTime = withContext(Dispatchers.IO) {
        val micros = durationMicroseconds(context(), asset) ?: throw IOException("The video has no duration")
        CMTime.fromMicroseconds(micros)
    }

    override suspend fun fingerprint(asset: URI): VideoPoseArchive.Fingerprint? = VideoPoseArchive.Fingerprint.of(asset)

    /** Frames over seconds, for a track whose format names no rate: what `nominalFrameRate` averages to. */
    private fun countedFrameRate(asset: URI, duration: CMTime): Float? {
        val seconds = duration.seconds
        if (!seconds.isFinite() || seconds <= 0) return null
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(context(), uri(asset))
            val frames = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_FRAME_COUNT)
                ?.toIntOrNull()
            frames?.takeIf { it > 0 }?.let { (it / seconds).toFloat() }
        } catch (e: RuntimeException) {
            null
        } finally {
            retriever.release()
        }
    }

    companion object {
        /** [asset] as the platform's URI type. */
        fun uri(asset: URI): Uri = Uri.parse(asset.toString())

        /** An extractor over [asset]; throws when the file can't be opened. Release it when done. */
        fun openExtractor(context: Context, asset: URI): MediaExtractor {
            val extractor = MediaExtractor()
            try {
                extractor.setDataSource(context, uri(asset), null)
            } catch (e: IOException) {
                extractor.release()
                throw e
            }
            return extractor
        }

        /**
         * The container's length in microseconds: its longest track's, as `AVAsset.duration` reports, falling back
         * to the retriever's millisecond figure. Null when neither knows; throws when the file can't be opened.
         */
        fun durationMicroseconds(context: Context, asset: URI): Long? {
            val extractor = openExtractor(context, asset)
            val longest = try {
                (0 until extractor.trackCount)
                    .map { extractor.getTrackFormat(it) }
                    .filter { it.containsKey(MediaFormat.KEY_DURATION) }
                    .maxOfOrNull { it.getLong(MediaFormat.KEY_DURATION) }
            } finally {
                extractor.release()
            }
            if (longest != null && longest > 0) return longest
            val retriever = MediaMetadataRetriever()
            return try {
                retriever.setDataSource(context, uri(asset))
                retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
                    ?.takeIf { it > 0 }?.let { it * 1000 }
            } catch (e: RuntimeException) {
                null
            } finally {
                retriever.release()
            }
        }

        private fun isVideo(format: MediaFormat): Boolean =
            format.getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true

        /** The rate the track's format declares, stored as an integer or a float depending on the container. */
        private fun declaredFrameRate(format: MediaFormat): Float? {
            if (!format.containsKey(MediaFormat.KEY_FRAME_RATE)) return null
            return format.getNumber(MediaFormat.KEY_FRAME_RATE)?.toFloat()?.takeIf { it > 0 }
        }
    }
}
