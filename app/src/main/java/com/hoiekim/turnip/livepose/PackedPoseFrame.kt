package com.hoiekim.turnip.livepose

import com.hoiekim.turnip.foundation.TimeInterval
import com.hoiekim.turnip.pose.DetectedPerson
import com.hoiekim.turnip.pose.MultiPoseFrame
import com.hoiekim.turnip.pose.PoseKeypoint
import com.hoiekim.turnip.trickdetection.NormalizedRect

/**
 * One scored person with the model's numbers and nothing else: the score, the box, and the keypoints as flat floats
 * in COCO order — (y, x, confidence) per joint, the order MoveNet emits them and the order `PoseKeypoint.names` lists
 * them in. No per-keypoint UUID or name: the name of joint `i` is `PoseKeypoint.names[i]`, so storing it per frame
 * would repeat the same 17 strings 10 times a second. A packed person is ~224 bytes (score + box + 51 floats) against
 * ~900 for the rich `DetectedPerson` it unpacks to.
 */
data class PackedPosePerson(
    val score: Float,
    val box: NormalizedRect,
    /**
     * 3 floats per joint — (y, x, confidence) — in `PoseKeypoint.names` order. Any count is representable (fixtures
     * carry a single joint); production frames always carry 17.
     */
    val keypoints: List<Float>,
) {
    constructor(person: DetectedPerson) : this(
        score = person.score,
        box = person.box,
        keypoints = person.keypoints.flatMap { listOf(it.y, it.x, it.confidence) },
    )

    /**
     * Rebuilds the rich person. Keypoints get fresh UUIDs: identity is not part of the packed form, and nothing
     * downstream compares keypoint identity across the store — detection compares values (windows, crop rects), and
     * the overlay reads the live rich frames, never the stored ones.
     */
    fun unpack(): DetectedPerson {
        val unpacked = (0 until keypoints.size / 3).map { index ->
            val base = index * 3
            PoseKeypoint(
                name = if (index < PoseKeypoint.names.size) PoseKeypoint.names[index] else "keypoint-$index",
                y = keypoints[base],
                x = keypoints[base + 1],
                confidence = keypoints[base + 2],
            )
        }
        return DetectedPerson(score = score, box = box, keypoints = unpacked)
    }
}

/**
 * One scored frame in packed form: the frame's place on the take's timeline plus every person the model found, as
 * flat floats. ~250 bytes with one person against ~1.8 KB for the rich `MultiPoseFrame` (whose primary repeats the
 * most-confident person's keypoints). The frame index and timestamp ride along so unpacking restores the exact frame
 * the model scored.
 */
data class PackedPoseFrame(
    val frameIndex: Int,
    val timestamp: TimeInterval,
    val people: List<PackedPosePerson>,
) {
    constructor(frame: MultiPoseFrame) : this(
        frameIndex = frame.frameIndex,
        timestamp = frame.timestamp,
        people = frame.people.map(::PackedPosePerson),
    )

    /**
     * Rebuilds the rich frame. The primary is re-derived from the most-confident person, exactly as
     * `MultiPoseFrame(frameIndex, timestamp, people)` does, so the unpacked frame holds the same values as the packed
     * one.
     */
    fun unpack(): MultiPoseFrame =
        MultiPoseFrame(frameIndex = frameIndex, timestamp = timestamp, people = people.map { it.unpack() })
}
