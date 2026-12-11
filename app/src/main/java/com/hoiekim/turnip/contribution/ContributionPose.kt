package com.hoiekim.turnip.contribution

import com.hoiekim.turnip.foundation.TimeInterval
import com.hoiekim.turnip.pose.PoseFrameResult
import com.hoiekim.turnip.trickdetection.TrickWindow
import kotlinx.serialization.Serializable
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sign
import kotlin.math.truncate

/**
 * One source's pose as contribution sends it (`POSE_FORMAT.md`, the farm's wire format): the analysis's own
 * detections on a uniform grid at the rate they were sampled, one slot per sample, and a gap wherever no keypoint
 * cleared the detector's confidence floor or no sample landed. Raw, never reconstructed: the farm resamples to its
 * canonical 10 Hz on ingest and refuses to interpolate across gaps, so nothing here fills one in
 * (`docs/CONTRIBUTION_DESIGN.md` §2.2).
 *
 * [sampleRate] is the grid's samples per second, a float32 because that is what the blob's header and the farm's
 * frame-count arithmetic carry. [slots] holds, per grid slot, x/y/confidence for the 17 COCO keypoints, or null for
 * a gap.
 */
@Serializable
data class ContributionPose(
    val sampleRate: Float,
    val slots: List<List<@Serializable(with = PoseValueSerializer::class) Float>?>,
) {
    /**
     * The farm's canonical frame count for this grid (`POSE_FORMAT.md` §6), computed exactly as its ingest does —
     * float32 rate, double arithmetic, a 10 Hz grid passed through — so the count registered and the count
     * ingested agree to the frame.
     */
    val canonicalFrameCount: Int
        get() {
            val count = slots.size
            val rate = sampleRate.toDouble()
            if (rate == canonicalRate.toDouble()) return count
            return floor((count - 1).toDouble() / rate * canonicalRate.toDouble()).toInt() + 1
        }

    /**
     * A clip window in canonical frames, end exclusive, inside `0 until canonicalFrameCount`: the frames the farm
     * validates and trains on.
     */
    fun canonicalFrames(window: TrickWindow): CanonicalFrames = canonicalFrames(window, canonicalFrameCount)

    /**
     * The share of grid slots inside [windows] that are gaps — what decides whether the clips are worth
     * contributing (`docs/CONTRIBUTION_DESIGN.md` §2.3). 1 when no slot falls inside.
     */
    fun gapFraction(windows: List<TrickWindow>): Double {
        val rate = sampleRate.toDouble()
        var inside = 0
        var gaps = 0
        slots.forEachIndexed { index, slot ->
            val time = index.toDouble() / rate
            if (windows.none { it.startTime <= time && time <= it.endTime }) return@forEachIndexed
            inside += 1
            if (slot == null) gaps += 1
        }
        return if (inside == 0) 1.0 else gaps.toDouble() / inside.toDouble()
    }

    /**
     * The uncompressed blob: the 24-byte header (`sample_rate_hz` the canonical 10, the grid's own rate as
     * `source_sample_rate_hz`), then every slot's 17 × (x, y, confidence) float32 little-endian, gaps as 204 zero
     * bytes.
     */
    val tkp1: ByteArray
        get() {
            val gap = List(keypointCount * 3) { 0f }
            val valueCount = slots.sumOf { (it ?: gap).size }
            val data = ByteBuffer.allocate(headerSize + valueCount * Float.SIZE_BYTES).order(ByteOrder.LITTLE_ENDIAN)
            data.put(magic)
            data.putShort(1)
            data.putShort(keypointCount.toShort())
            data.putInt(slots.size)
            data.putInt(canonicalRate.toRawBits())
            data.putInt(sampleRate.toRawBits())
            data.putInt(0)
            for (slot in slots) {
                for (value in slot ?: gap) data.putInt(value.toRawBits())
            }
            return data.array()
        }

    /** The blob as uploaded: the whole of [tkp1] as one gzip member. */
    val gzippedTKP1: ByteArray?
        get() = gzip(tkp1)

    /** A window's canonical frames, end exclusive. */
    data class CanonicalFrames(val start: Int, val end: Int)

    companion object {
        const val canonicalRate: Float = 10f
        const val keypointCount = 17
        private const val headerSize = 24
        private val magic = "TKP1".toByteArray(Charsets.US_ASCII)

        /**
         * Lays [frames] on a grid anchored at the video's start (iOS's `init?(frames:duration:)`): slot `j` sits at
         * `j / rate`, the rate read off the frames' own spacing (the median step, so a dropped sample doesn't skew
         * it), and the grid runs to [duration]. A frame lands in the slot nearest its timestamp; a second frame for a
         * slot already taken is dropped rather than averaged in. Null without at least two frames to read a rate
         * from.
         */
        fun frames(frames: List<PoseFrameResult>, duration: TimeInterval): ContributionPose? {
            val sorted = frames.sortedBy { it.timestamp }
            val steps = sorted.zipWithNext { earlier, later -> later.timestamp - earlier.timestamp }
                .filter { it > 0 }
                .sorted()
            if (steps.isEmpty()) return null
            val measured = 1 / steps[steps.size / 2]
            val rate = min(max((measured * 1000).roundedHalfAwayFromZero() / 1000, 1.0), 30.0).toFloat()
            val lastSlot = floor(rate.toDouble() * max(duration, sorted.lastOrNull()?.timestamp ?: 0.0)).toInt()
            val slots = arrayOfNulls<List<Float>>(lastSlot + 1)
            for (frame in sorted) {
                val slot = (frame.timestamp * rate.toDouble()).roundedHalfAwayFromZero().toInt()
                if (slot !in slots.indices || slots[slot] != null) continue
                slots[slot] = values(frame)
            }
            return ContributionPose(sampleRate = rate, slots = slots.toList())
        }

        /** [ContributionPose.canonicalFrames] for a timeline of [frameCount] canonical frames. */
        fun canonicalFrames(window: TrickWindow, frameCount: Int): CanonicalFrames {
            val rate = canonicalRate.toDouble()
            val start = min(max(floor(window.startTime * rate).toInt(), 0), max(frameCount - 1, 0))
            val end = min(max(ceil(window.endTime * rate).toInt(), start + 1), frameCount)
            return CanonicalFrames(start, end)
        }

        /**
         * Reads back what [tkp1] wrote, slot for slot (iOS's `init?(tkp1:)`): a slot of all zeros is a gap, which a
         * real sample can't be, since one needs a keypoint above the confidence floor. Null for anything but one
         * whole blob of this version and keypoint layout.
         */
        fun tkp1(tkp1: ByteArray): ContributionPose? {
            if (tkp1.size < headerSize || !tkp1.copyOfRange(0, magic.size).contentEquals(magic)) return null
            val bytes = ByteBuffer.wrap(tkp1).order(ByteOrder.LITTLE_ENDIAN)
            if (bytes.getShort(4).toInt() and 0xFFFF != 1 || bytes.getShort(6).toInt() and 0xFFFF != keypointCount) {
                return null
            }
            val count = bytes.getInt(8).toLong() and 0xFFFF_FFFFL
            val rate = Float.fromBits(bytes.getInt(16))
            val width = keypointCount * 3
            val stride = width * Float.SIZE_BYTES
            if (!rate.isFinite() || rate <= 0 || count <= 0 || tkp1.size.toLong() != headerSize + count * stride) {
                return null
            }
            val slots = (0 until count.toInt()).map { slot ->
                val start = headerSize + slot * stride
                val values = List(width) { Float.fromBits(bytes.getInt(start + it * Float.SIZE_BYTES)) }
                if (values.all { it == 0f }) null else values
            }
            return ContributionPose(sampleRate = rate, slots = slots)
        }

        /** Reads back what [gzippedTKP1] wrote (iOS's `init?(gzippedTKP1:)`). */
        fun gzippedTKP1(gzippedTKP1: ByteArray): ContributionPose? = gunzip(gzippedTKP1)?.let { tkp1(it) }

        /** [input] as one gzip member, at zlib's default compression level. */
        fun gzip(input: ByteArray): ByteArray? = try {
            val output = ByteArrayOutputStream()
            GZIPOutputStream(output).use { it.write(input) }
            output.toByteArray()
        } catch (_: Exception) {
            null
        }

        /** One gzip member's contents; null when it is cut short or corrupt, which the member's own CRC catches. */
        fun gunzip(input: ByteArray): ByteArray? = try {
            GZIPInputStream(ByteArrayInputStream(input)).use { it.readBytes() }
        } catch (_: Exception) {
            null
        }

        /**
         * x, y, confidence per keypoint as the model emitted them, unclamped; null for a frame with no usable
         * keypoint, which the blob writes as a gap.
         */
        private fun values(frame: PoseFrameResult): List<Float>? {
            if (frame.keypoints.size != keypointCount || frame.usableKeypointCount <= 0) return null
            return frame.keypoints.flatMap { listOf(it.x, it.y, it.confidence) }
        }
    }
}

/** Swift's `rounded()`: to the nearest integer, a tie away from zero (Kotlin's `round` takes ties to even). */
internal fun Double.roundedHalfAwayFromZero(): Double {
    val whole = truncate(this)
    return if (abs(this - whole) >= 0.5) whole + sign(this) else whole
}
