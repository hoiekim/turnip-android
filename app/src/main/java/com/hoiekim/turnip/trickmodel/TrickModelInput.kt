package com.hoiekim.turnip.trickmodel

import com.hoiekim.turnip.contribution.*
import com.hoiekim.turnip.foundation.*
import com.hoiekim.turnip.pose.*
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.sign
import kotlin.math.truncate

/**
 * The grid resampled onto the canonical 10 Hz timeline, frame `k` at `k / 10` seconds, the way the farm resamples a
 * contributed blob on ingest (`POSE_FORMAT.md` §6): linear in x, y and confidence between the two grid slots around
 * each canonical time, a gap wherever either of them is one, and a grid slot copied as it is when a canonical time
 * lands on it. The arithmetic is the farm's, in doubles with its snap of near-integer positions, so the trick model
 * reads the same canonical frames on device that it was trained on.
 */
val ContributionPose.canonicalSlots: List<List<Float>?>
    get() {
        val rate = sampleRate.toDouble()
        val canonical = ContributionPose.canonicalRate.toDouble()
        if (rate == canonical) return slots
        return (0 until canonicalFrameCount).map { frame ->
            var position = frame.toDouble() * rate / canonical
            val nearest = position.roundedHalfAwayFromZero()
            if (abs(position - nearest) <= 1e-9 * max(1.0, abs(position))) position = nearest
            val index = floor(position).toInt()
            val fraction = position - index.toDouble()
            if (index !in slots.indices) return@map null
            if (fraction == 0.0) return@map slots[index]
            if (index + 1 !in slots.indices) return@map null
            val before = slots[index] ?: return@map null
            val after = slots[index + 1] ?: return@map null
            before.zip(after) { b, a -> ((1 - fraction) * b.toDouble() + fraction * a.toDouble()).toFloat() }
        }
    }

/** Swift's `rounded()`: to the nearest integer, a tie away from zero. */
private fun Double.roundedHalfAwayFromZero(): Double {
    val whole = truncate(this)
    return if (abs(this - whole) >= 0.5) whole + sign(this) else whole
}

/**
 * The trick model's input (`MODEL_CONTRACT.md` §3.1, §3.4): the canonical 10 Hz frames as `T × 52` float32, row-major,
 * each row 17 × (x, y, confidence) in COCO order and then the gap indicator. A gap row is all zeros with the indicator
 * at 1, as the canonical blob stores a gap. x and y stay as the pose model emitted them, in source-frame coordinates:
 * where the athlete is in the frame is part of what the model reads. Low-confidence keypoints stay in too, with their
 * confidence: the model trained on contributed pose, which records them as they were.
 */
class TrickModelInput private constructor(
    /** The number of canonical frames, `T`. */
    val frameCount: Int,
    internal val floats: FloatArray,
) {
    constructor(canonicalSlots: List<List<Float>?>) : this(canonicalSlots.size, rows(canonicalSlots))

    /** The input for a pose already on its grid, one the clip library kept or one just laid out. */
    constructor(pose: ContributionPose) : this(pose.canonicalSlots)

    /** `frameCount × channels` values, row-major. */
    val values: List<Float> get() = floats.asList()

    override fun equals(other: Any?): Boolean =
        other is TrickModelInput && frameCount == other.frameCount && floats.contentEquals(other.floats)

    override fun hashCode(): Int = frameCount * 31 + floats.contentHashCode()

    override fun toString(): String = "TrickModelInput(frameCount=$frameCount)"

    companion object {
        val channels: Int = ContributionPose.keypointCount * 3 + 1

        /**
         * The input for one person's scored frames: laid on the analysis grid as contribution lays them
         * (`ContributionPose`), then resampled to 10 Hz. `null` without the two frames a grid needs. [duration]
         * extends the grid to the end of the video when it is known.
         */
        fun frames(frames: List<PoseFrameResult>, duration: TimeInterval?): TrickModelInput? =
            ContributionPose.frames(frames, duration ?: 0.0)?.let { TrickModelInput(it) }

        private fun rows(canonicalSlots: List<List<Float>?>): FloatArray {
            val width = ContributionPose.keypointCount * 3
            val values = FloatArray(canonicalSlots.size * channels)
            canonicalSlots.forEachIndexed { frame, slot ->
                val row = frame * channels
                if (slot != null && slot.size == width) {
                    slot.forEachIndexed { channel, value -> values[row + channel] = value }
                } else {
                    values[row + width] = 1f
                }
            }
            return values
        }
    }
}
