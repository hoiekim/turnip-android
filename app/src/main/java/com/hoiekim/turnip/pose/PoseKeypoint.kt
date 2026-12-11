package com.hoiekim.turnip.pose

import com.hoiekim.turnip.foundation.TimeInterval
import com.hoiekim.turnip.trickdetection.NormalizedRect
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import java.util.UUID

/**
 * One keypoint the pose model found. `Identifiable` by a fresh [id], which equality includes as Swift's synthesized
 * `Hashable` does: a keypoint equals itself, not another one built from the same values.
 */
data class PoseKeypoint(
    val name: String,
    /**
     * Nominally normalized 0-1 relative to the source frame — but honest about pad-region keypoints: a joint
     * landing in the letterbox pad maps outside [0, 1] rather than being clamped to the edge, so downstream code
     * must tolerate out-of-range values. MoveNet's output order is (y, x, score) — y before x.
     */
    val y: Float,
    val x: Float,
    val confidence: Float,
    val id: UUID = UUID.randomUUID(),
) {
    companion object {
        const val confidenceThreshold: Float = 0.3f

        /** COCO keypoint order, the order MoveNet emits each person's keypoints in. */
        val names = listOf(
            "nose", "left_eye", "right_eye", "left_ear", "right_ear",
            "left_shoulder", "right_shoulder", "left_elbow", "right_elbow",
            "left_wrist", "right_wrist", "left_hip", "right_hip",
            "left_knee", "right_knee", "left_ankle", "right_ankle",
        )

        /**
         * Parses a flattened [y, x, score] x 17 tensor into keypoints. MoveNet emits y before x per keypoint — a
         * well-known source of integration bugs if swapped.
         */
        fun parse(values: List<Float>): List<PoseKeypoint> {
            if (values.size != names.size * 3) {
                throw PoseError.InferenceFailed("Expected ${names.size * 3} values in model output, got ${values.size}")
            }
            return names.mapIndexed { index, name ->
                val base = index * 3
                PoseKeypoint(name = name, y = values[base], x = values[base + 1], confidence = values[base + 2])
            }
        }
    }
}

/**
 * One person the pose model found in a frame: how sure it is that someone is there, the box around them, and their
 * 17 keypoints. Frame-normalized like [PoseKeypoint] once `LetterboxMapping.frameNormalized(person)` has mapped it.
 */
data class DetectedPerson(
    val score: Float,
    val box: NormalizedRect,
    val keypoints: List<PoseKeypoint>,
) {
    companion object {
        /** Below this the model is guessing that anyone is there at all. The reference implementation's own default. */
        const val minimumScore: Float = 0.25f

        /** The most people MultiPose's output holds per frame. */
        const val maximumCount = 6

        /** Per person: 17 × (y, x, score), then the box as (ymin, xmin, ymax, xmax), then the score. */
        val valuesPerPerson = PoseKeypoint.names.size * 3 + 5

        /**
         * Parses MultiPose's flattened `[1, 6, 56]` output into the people scoring at least [minimumScore], in the
         * model's order and still in its normalized input space. The box is y-first like the keypoints.
         */
        fun parse(values: List<Float>): List<DetectedPerson> {
            if (values.size != maximumCount * valuesPerPerson) {
                throw PoseError.InferenceFailed(
                    "Expected ${maximumCount * valuesPerPerson} values in model output, got ${values.size}",
                )
            }
            val keypointValues = PoseKeypoint.names.size * 3
            return (0 until maximumCount).mapNotNull { index ->
                val person = values.subList(index * valuesPerPerson, (index + 1) * valuesPerPerson)
                val score = person[keypointValues + 4]
                if (score < minimumScore) return@mapNotNull null
                DetectedPerson(
                    score = score,
                    box = NormalizedRect(
                        minX = person[keypointValues + 1],
                        maxX = person[keypointValues + 3],
                        minY = person[keypointValues],
                        maxY = person[keypointValues + 2],
                    ),
                    keypoints = PoseKeypoint.parse(person.subList(0, keypointValues)),
                )
            }
        }
    }
}

/**
 * The keypoints of the person the model is surest of, or none when it found nobody: the one pose a consumer that
 * follows a single person reads per frame.
 */
val List<DetectedPerson>.mostConfidentKeypoints: List<PoseKeypoint>
    get() = maxByOrNull { it.score }?.keypoints ?: emptyList()

/**
 * Everyone the pose model found in one sampled frame, plus the frame as a consumer that follows a single person reads
 * it.
 */
data class MultiPoseFrame(
    /**
     * The pose of the person the model is surest of, or no pose when it found nobody. Built once rather than on
     * each read, so it keeps one identity however often a consumer asks for it.
     */
    val primary: PoseFrameResult,
    val people: List<DetectedPerson>,
) {
    constructor(frameIndex: Int, timestamp: TimeInterval, people: List<DetectedPerson>) : this(
        primary = PoseFrameResult(
            frameIndex = frameIndex,
            timestamp = timestamp,
            keypoints = people.mostConfidentKeypoints,
        ),
        people = people,
    )

    val frameIndex: Int get() = primary.frameIndex
    val timestamp: TimeInterval get() = primary.timestamp

    /** For extensions (test fixtures build frames through it). */
    companion object
}

/**
 * One person followed across a take: their pose at every sample from the first they were found in to the last,
 * with an empty pose wherever the model lost them in between. A missed sample stays an unknown sample to the
 * motion signal, which divides by the time between consecutive frames, rather than becoming one longer step.
 */
@Serializable
data class PoseTrack(
    val id: Int,
    val frames: List<PoseFrameResult>,
)

/**
 * One sampled frame's pose. Equality covers every field, the fresh [id] included (Swift's synthesized `Hashable`),
 * so a video's frames can ride in `DetectedClips` on a `SelectedVideo`.
 *
 * What a draft keeps of it (`DraftStore`) is each frame's index, time and keypoints, as `[y, x, confidence]` triples
 * in [PoseKeypoint.names]' order, with the names written only for a frame whose keypoints aren't in that order
 * ([PoseFrameResultSerializer]). The ids are not kept: a decoded frame gets fresh ones, as every frame does.
 */
@Serializable(with = PoseFrameResultSerializer::class)
data class PoseFrameResult(
    val frameIndex: Int,
    val timestamp: TimeInterval,
    val keypoints: List<PoseKeypoint>,
    val id: UUID = UUID.randomUUID(),
) {
    val averageConfidence: Double
        get() {
            if (keypoints.isEmpty()) return 0.0
            val total = keypoints.fold(0.0) { sum, keypoint -> sum + keypoint.confidence.toDouble() }
            return total / keypoints.size
        }

    val usableKeypointCount: Int
        get() = keypoints.count { it.confidence > PoseKeypoint.confidenceThreshold }
}

/** [PoseFrameResult]'s stored form, under the iOS `CodingKeys`: `f`, `t`, `k` and (only when needed) `n`. */
object PoseFrameResultSerializer : KSerializer<PoseFrameResult> {
    @Serializable
    private class Stored(
        @SerialName("f") val frameIndex: Int,
        @SerialName("t") val timestamp: Double,
        @SerialName("k") val values: List<Float>,
        @SerialName("n") val names: List<String>? = null,
    )

    override val descriptor: SerialDescriptor = Stored.serializer().descriptor

    override fun serialize(encoder: Encoder, value: PoseFrameResult) {
        val names = value.keypoints.map { it.name }
        encoder.encodeSerializableValue(
            Stored.serializer(),
            Stored(
                frameIndex = value.frameIndex,
                timestamp = value.timestamp,
                values = value.keypoints.flatMap { listOf(it.y, it.x, it.confidence) },
                names = if (names != PoseKeypoint.names) names else null,
            ),
        )
    }

    override fun deserialize(decoder: Decoder): PoseFrameResult {
        val stored = decoder.decodeSerializableValue(Stored.serializer())
        val names = stored.names ?: PoseKeypoint.names
        if (stored.values.size != names.size * 3) throw SerializationException("Expected three values per keypoint")
        return PoseFrameResult(
            frameIndex = stored.frameIndex,
            timestamp = stored.timestamp,
            keypoints = names.mapIndexed { index, name ->
                PoseKeypoint(
                    name = name,
                    y = stored.values[index * 3],
                    x = stored.values[index * 3 + 1],
                    confidence = stored.values[index * 3 + 2],
                )
            },
        )
    }
}
