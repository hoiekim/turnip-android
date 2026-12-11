package com.hoiekim.turnip.media

import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import androidx.core.net.toUri
import com.hoiekim.turnip.foundation.AppEnvironment
import com.hoiekim.turnip.foundation.CGAffineTransform
import com.hoiekim.turnip.foundation.CGSize
import com.hoiekim.turnip.foundation.CMTime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.net.URI
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * `AVURLAsset`'s counterpart: a video the app can read, at a `content://` URI (a MediaStore video — the gallery's
 * URI is what carries read access to it, as the object PhotoKit returns does on iOS) or a `file:` URI (a draft's
 * take, an export, a test movie). Kept by Apple's name, like the foundation's Core Graphics and Core Media types, so
 * the pipeline code ported from iOS reads the same. Equality is by URI.
 *
 * The loads are suspend functions running on [Dispatchers.IO], as AVFoundation's `load(_:)` is async; the readers
 * (`MediaExtractor`, `MediaMetadataRetriever`) are opened per use and must be released by whoever opens them.
 */
data class AVURLAsset(val url: URI) {
    /** `AVURLAsset(url:)` for a file URL, which the port carries as a [File]. */
    constructor(url: File) : this(url.toURI())

    companion object {
        /**
         * The asset at [location], a URI string (`content://…`, `file:…`) or a bare file path — the form the clip
         * editor carries a video in (`ClipEditorSource.asset`).
         */
        fun of(location: String): AVURLAsset =
            if (location.startsWith("/")) AVURLAsset(File(location)) else AVURLAsset(URI.create(location))
    }

    /** The file behind a `file:` URI, or `null` for a content URI. */
    val file: File? get() = if (url.scheme == "file") File(url) else null

    /** `asset.load(.duration)`: the longest track's, as AVFoundation reports an asset's. Zero when none says. */
    suspend fun loadDuration(): CMTime = withContext(Dispatchers.IO) {
        val extractor = makeExtractor()
        try {
            val longest = (0 until extractor.trackCount).maxOfOrNull { index ->
                val format = extractor.getTrackFormat(index)
                if (format.containsKey(MediaFormat.KEY_DURATION)) format.getLong(MediaFormat.KEY_DURATION) else 0L
            } ?: 0L
            CMTime.fromMicroseconds(longest)
        } finally {
            extractor.release()
        }
    }

    /** `asset.loadTracks(withMediaType: .video).first`: the first video track, or `null` when there is none. */
    suspend fun loadVideoTrack(): AVAssetTrack? = loadTracks("video/").firstOrNull()

    /** The tracks whose MIME type starts with [mimePrefix] (`video/`, `audio/`, `application/`), in file order. */
    suspend fun loadTracks(mimePrefix: String): List<AVAssetTrack> = withContext(Dispatchers.IO) {
        val extractor = makeExtractor()
        try {
            (0 until extractor.trackCount).mapNotNull { index ->
                val format = extractor.getTrackFormat(index)
                val mime = format.getString(MediaFormat.KEY_MIME) ?: return@mapNotNull null
                if (mime.startsWith(mimePrefix)) AVAssetTrack(this@AVURLAsset, index, format) else null
            }
        } finally {
            extractor.release()
        }
    }

    /** A `MediaExtractor` over this asset, nothing selected. The caller releases it. Throws `IOException`. */
    fun makeExtractor(): MediaExtractor {
        val extractor = MediaExtractor()
        try {
            when (url.scheme) {
                "file" -> extractor.setDataSource(File(url).path)
                "content", "android.resource" ->
                    extractor.setDataSource(AppEnvironment.appContext, url.toString().toUri(), null)
                else -> extractor.setDataSource(url.toString())
            }
        } catch (e: Exception) {
            extractor.release()
            throw e
        }
        return extractor
    }

    /** A `MediaMetadataRetriever` over this asset. The caller releases it. */
    fun makeMetadataRetriever(): MediaMetadataRetriever {
        val retriever = MediaMetadataRetriever()
        try {
            when (url.scheme) {
                "file" -> retriever.setDataSource(File(url).path)
                "content", "android.resource" ->
                    retriever.setDataSource(AppEnvironment.appContext, url.toString().toUri())
                else -> retriever.setDataSource(url.toString(), emptyMap())
            }
        } catch (e: Exception) {
            retriever.release()
            throw e
        }
        return retriever
    }
}

/** AVFoundation reads every asset through `AVAsset`; here every asset is a URL asset. */
typealias AVAsset = AVURLAsset

/**
 * `AVAssetTrack`'s counterpart: one track of an [AVURLAsset], as `MediaExtractor` describes it.
 *
 * [naturalSize] is the encoded frame's size, and [preferredTransform] the iPhone-style transform that uprights it,
 * built from the track's clockwise display rotation (`rotation-degrees`, the only orientation an Android track
 * carries) — so [VideoTrackGeometry] derives the displayed frame exactly as on iOS. The timing values AVFoundation
 * reads off the sample table ([loadNominalFrameRate], [loadMinFrameDuration]) are read off the samples' timestamps
 * once, on first use, without decoding them.
 */
class AVAssetTrack internal constructor(
    val asset: AVURLAsset,
    /** The track's index in a `MediaExtractor` over [asset]. */
    val trackIndex: Int,
    /** The extractor's description of the track. */
    val format: MediaFormat,
) {
    val mimeType: String = format.getString(MediaFormat.KEY_MIME).orEmpty()

    val naturalSize: CGSize =
        CGSize(integer(MediaFormat.KEY_WIDTH).toDouble(), integer(MediaFormat.KEY_HEIGHT).toDouble())

    /** Clockwise degrees the encoded frame turns for display: 0, 90, 180 or 270. */
    val rotationDegrees: Int = ((integer(MediaFormat.KEY_ROTATION) % 360) + 360) % 360

    val preferredTransform: CGAffineTransform = VideoTrackGeometry.preferredTransform(naturalSize, rotationDegrees)

    val geometry: VideoTrackGeometry get() = VideoTrackGeometry(naturalSize, preferredTransform)

    /** The track's own duration, as its header states it; [CMTime.invalid] when it doesn't. */
    val duration: CMTime =
        if (format.containsKey(MediaFormat.KEY_DURATION)) {
            CMTime.fromMicroseconds(format.getLong(MediaFormat.KEY_DURATION))
        } else {
            CMTime.invalid
        }

    private val timingLock = Mutex()
    private var timing: SampleTiming? = null

    /**
     * `track.load(.nominalFrameRate)`: samples per second over the track — the spacing of its first and last
     * presentation times — or the header's `frame-rate`, or `0` when it can't be determined.
     */
    suspend fun loadNominalFrameRate(): Float = loadTiming().nominalFrameRate

    /**
     * `track.load(.minFrameDuration)`: the shortest gap between consecutive presentation times, on the frame
     * rate's exact grid where it sits within a microsecond of one (`1/30`, `1001/30000`), else in microseconds;
     * [CMTime.invalid] for a track of fewer than two samples.
     */
    suspend fun loadMinFrameDuration(): CMTime = loadTiming().minFrameDuration

    /** Every sample's presentation time, in microseconds, ascending. */
    suspend fun loadSampleTimes(): List<Long> = loadTiming().sampleTimes

    private suspend fun loadTiming(): SampleTiming = timingLock.withLock {
        timing ?: withContext(Dispatchers.IO) { scanTiming() }.also { timing = it }
    }

    private fun scanTiming(): SampleTiming {
        val extractor = asset.makeExtractor()
        val times = mutableListOf<Long>()
        try {
            extractor.selectTrack(trackIndex)
            extractor.seekTo(0, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            while (true) {
                val time = extractor.sampleTime
                if (time < 0) break
                times += time
                if (!extractor.advance()) break
            }
        } finally {
            extractor.release()
        }
        times.sort()
        val minimumGap = times.zipWithNext { earlier, later -> later - earlier }.filter { it > 0 }.minOrNull()
        val headerRate = if (format.containsKey(MediaFormat.KEY_FRAME_RATE)) frameRateFromHeader() else 0f
        val nominal = if (times.size >= 2 && times.last() > times.first()) {
            ((times.size - 1) * MICROSECONDS_PER_SECOND / (times.last() - times.first())).toFloat()
        } else {
            headerRate
        }
        return SampleTiming(
            sampleTimes = times,
            nominalFrameRate = nominal,
            minFrameDuration = minimumGap?.let(::frameDuration) ?: CMTime.invalid,
        )
    }

    private fun frameRateFromHeader(): Float = try {
        format.getFloat(MediaFormat.KEY_FRAME_RATE)
    } catch (_: ClassCastException) {
        format.getInteger(MediaFormat.KEY_FRAME_RATE).toFloat()
    }

    private fun integer(key: String): Int = if (format.containsKey(key)) format.getInteger(key) else 0

    private class SampleTiming(val sampleTimes: List<Long>, val nominalFrameRate: Float, val minFrameDuration: CMTime)

    internal companion object {
        const val MICROSECONDS_PER_SECOND = 1_000_000.0

        /**
         * A gap of [microseconds] as a frame duration: the file's timescale isn't exposed, so a gap within a
         * microsecond of a whole frame rate's (`1/r`) or an NTSC rate's (`1001/(1000 r)`) period is taken to be
         * exactly that, which keeps a frame grid counted in thousands of frames from drifting.
         */
        fun frameDuration(microseconds: Long): CMTime {
            val rate = MICROSECONDS_PER_SECOND / microseconds
            val whole = rate.roundToInt()
            if (whole >= 1 && abs(MICROSECONDS_PER_SECOND / whole - microseconds) <= 1) return CMTime(1, whole)
            val ntsc = (rate * NTSC_FACTOR).roundToInt()
            if (ntsc >= 1 && abs(NTSC_FACTOR * MICROSECONDS_PER_SECOND / ntsc - microseconds) <= 1) {
                return CMTime(NTSC_NUMERATOR, ntsc * NTSC_DENOMINATOR_SCALE)
            }
            return CMTime.fromMicroseconds(microseconds)
        }

        private const val NTSC_FACTOR = 1.001
        private const val NTSC_NUMERATOR = 1001L
        private const val NTSC_DENOMINATOR_SCALE = 1000
    }
}
