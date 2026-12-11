package com.hoiekim.turnip.media

import android.media.MediaCodec
import android.media.MediaFormat
import android.media.MediaMuxer
import com.hoiekim.turnip.foundation.CMTime
import com.hoiekim.turnip.foundation.CMTimeRange
import com.hoiekim.turnip.foundation.TimeInterval
import com.hoiekim.turnip.trickdetection.TrickWindow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/**
 * The camera's roll, carried inside a take as a timed metadata track: written by the in-app camera while it records
 * (`RollTrackRecorder`), read back by the editor's Auto rotate (`ClipLeveler`). The recordings' pictures give no
 * reliable roll — a horizon detector locks onto a gym's trusses and floor lines with full confidence — but the
 * phone's own gravity reading does, and a track in the file survives the save to the gallery and sharing where an
 * app-private sidecar would not.
 *
 * On Android the track is an MP4 timed-metadata track (`mett`) that `MediaMuxer` writes and `MediaExtractor` reads
 * back, identified by its MIME type [mimeType]; each sample is one Float64, big-endian as QuickTime stores a
 * `Float64` item.
 *
 * Each sample is the horizon's tilt in the displayed frame, in `HorizonLeveler`'s screen convention (y down, positive
 * clockwise, so a horizon whose right end sits lower reads positive): the one quantity the leveler already negates
 * into a rotation, so a take with a track and a take without one go through the same
 * `levelingRotation(tilts)`.
 */
object RollTrack {
    /**
     * The metadata item identifier, in the `mdta` key space, as the iOS app writes it: the name the writer and the
     * reader agree on. Android identifies the track by [mimeType], which carries the same name.
     */
    const val identifier = "mdta/com.hoiekim.turnip.roll"

    /** The track's MIME type: `MediaMuxer` takes a metadata track whose type starts with `application/`. */
    const val mimeType = "application/com.hoiekim.turnip.roll"

    /** `kCMMetadataBaseDataType_Float64`: what each sample holds. */
    const val dataType = "com.apple.metadata.datatype.float64"

    /**
     * How often the recorder samples gravity. The roll of a handheld phone changes slowly next to the athlete, and
     * the editor averages a window's samples anyway.
     */
    const val sampleInterval: TimeInterval = 1.0 / 30

    /**
     * Each group's duration as appended: shorter than the interval so the next group's start never has to be pushed
     * past its real time to keep the groups non-overlapping when motion updates arrive late or bunched. In the file a
     * sample stays in force until the next one starts regardless, so a reader over a window also gets the sample
     * that was in force as the window opened. The last sample of a take lasts this long.
     */
    val sampleDuration = CMTime(1, 60)

    /** The bytes of one sample. */
    private const val sampleBytes = 8

    /**
     * The track's format, for `MediaMuxer.addTrack`: the counterpart of the boxed-metadata format description the
     * iOS writer and capture input take. Added before the muxer starts, like every track.
     */
    fun makeFormatDescription(): MediaFormat = MediaFormat().apply { setString(MediaFormat.KEY_MIME, mimeType) }

    /** One sample, ready to write to a muxer's roll track with [write]: `AVTimedMetadataGroup`'s counterpart. */
    data class TimedGroup(val tilt: Double, val timeRange: CMTimeRange) {
        /** The sample's payload: the tilt as a big-endian Float64. */
        val data: ByteArray
            get() = ByteBuffer.allocate(sampleBytes).order(ByteOrder.BIG_ENDIAN).putDouble(tilt).array()
    }

    /** One sample, ready to append to a muxer with [write]. */
    fun timedGroup(tilt: Double, start: CMTime, duration: CMTime = sampleDuration): TimedGroup =
        TimedGroup(tilt = tilt, timeRange = CMTimeRange(start, duration))

    /**
     * Writes [group] to [muxer]'s roll track [trackIndex] (the index `addTrack(makeFormatDescription())` returned).
     * Samples go in time order; the file keeps each in force until the next one starts.
     */
    fun write(group: TimedGroup, muxer: MediaMuxer, trackIndex: Int) {
        val bytes = group.data
        val info = MediaCodec.BufferInfo().apply { set(0, bytes.size, group.timeRange.start.microseconds, 0) }
        muxer.writeSampleData(trackIndex, ByteBuffer.wrap(bytes), info)
    }

    // Gravity to tilt

    /**
     * The horizon's tilt in the recorded picture, from the gravity vector in the device frame (x to the right of the
     * portrait screen, y toward the top of the phone, pointing toward the ground as `CMDeviceMotion.gravity` does;
     * z, out of the screen, is normal to the picture and plays no part), the recording's clockwise rotation in
     * camera rotation terms, and which camera is recording. Android's gravity sensor reports the opposite direction,
     * in m/s²: the recorder negates it and divides by standard gravity before calling this.
     *
     * The picture's own up and right directions are expressed in the device frame, then the roll is the angle gravity
     * makes with the picture's down: a phone the holder rolls clockwise (the top swinging right) shows the world
     * turned counterclockwise through the back camera, so the horizon's right end rises and the tilt is negative —
     * the sign the horizon detector's own fixture pins. The front camera looks the other way, so the same roll tilts
     * its picture the other way, and its picture-right is the device's left.
     *
     * Portrait (90°) and upside-down (270°) follow from the camera facing alone. The two landscape rotations assume
     * the usual mountings — the back sensor's native picture is upright with the phone's top to the left, the front
     * sensor's with it to the right — which nothing here can check; the camera never sets a landscape rotation today.
     *
     * `null` when gravity has almost no component in the picture plane (the camera pointing nearly straight down or
     * up), where a roll is not defined.
     */
    fun tilt(gravityX: Double, gravityY: Double, videoRotationDegrees: Int, isFrontCamera: Boolean): Double? {
        val radians = videoRotationDegrees.toDouble() * Math.PI / 180
        val upX = if (isFrontCamera) -cos(radians) else cos(radians)
        val upY = sin(radians)
        // Picture-right is picture-up turned a quarter turn: clockwise as the holder sees the phone for the back
        // camera, counterclockwise for the front one, which faces the holder.
        val rightX = if (isFrontCamera) -upY else upY
        val rightY = if (isFrontCamera) upX else -upX
        val alongRight = gravityX * rightX + gravityY * rightY
        val alongUp = gravityX * upX + gravityY * upY
        if (!(alongRight.isFinite() && alongUp.isFinite() && hypot(alongRight, alongUp) >= minimumInPlaneGravity)) {
            return null
        }
        return -atan2(alongRight, -alongUp)
    }

    /**
     * The least of gravity (in g) that has to lie in the picture plane for the roll to mean anything: below it the
     * camera points nearly along gravity.
     */
    const val minimumInPlaneGravity = 0.2

    // Reading

    /**
     * The tilt samples inside [window], or `null` when [asset] carries no roll track at all — an imported video, or
     * an edit whose export dropped the track — so a caller can tell "nothing recorded" from "recorded, but no sample
     * in this window". A sample counts when it is in force at any moment of the window, the one in force as it opens
     * included. Throws on a reader failure; a sample that isn't a finite number is skipped.
     */
    suspend fun tilts(asset: AVAsset, window: TrickWindow): List<Double>? = withContext(Dispatchers.IO) {
        val track = rollTrack(asset) ?: return@withContext null
        val samples = readSamples(asset, track)
        val start = CMTime.of(window.startTime, 600).microseconds
        val end = CMTime.of(window.endTime, 600).microseconds
        samples.indices.mapNotNull { index ->
            val (time, value) = samples[index]
            val until = samples.getOrNull(index + 1)?.first ?: (time + sampleDuration.microseconds)
            if (time < end && until > start && value.isFinite()) value else null
        }
    }

    /** The asset's roll track: the first metadata track of type [mimeType]. */
    private suspend fun rollTrack(asset: AVAsset): AVAssetTrack? =
        asset.loadTracks("application/").firstOrNull { it.mimeType == mimeType }

    /** Every sample of [track]: its presentation time in microseconds and its tilt, in time order. */
    private fun readSamples(asset: AVAsset, track: AVAssetTrack): List<Pair<Long, Double>> {
        val extractor = asset.makeExtractor()
        try {
            extractor.selectTrack(track.trackIndex)
            val buffer = ByteBuffer.allocate(maxOf(sampleBytes, MAX_SAMPLE_BYTES))
            val samples = mutableListOf<Pair<Long, Double>>()
            while (true) {
                buffer.clear()
                val size = extractor.readSampleData(buffer, 0)
                if (size < 0) break
                val time = extractor.sampleTime
                val value = if (size >= sampleBytes) buffer.order(ByteOrder.BIG_ENDIAN).getDouble(0) else Double.NaN
                samples += time to value
                if (!extractor.advance()) break
            }
            return samples.sortedBy { it.first }
        } catch (_: IllegalArgumentException) {
            throw RollTrackError.Unreadable
        } finally {
            extractor.release()
        }
    }

    private const val MAX_SAMPLE_BYTES = 256
}

sealed class RollTrackError(message: String) : Exception(message) {
    data class FormatDescriptionFailed(val value: Int) : RollTrackError("Roll track format description failed: $value")

    data object Unreadable : RollTrackError("The roll track can't be read")
}
