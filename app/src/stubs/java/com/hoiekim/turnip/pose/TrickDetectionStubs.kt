package com.hoiekim.turnip.pose

import com.hoiekim.turnip.foundation.CMTime
import com.hoiekim.turnip.foundation.TimeInterval
import com.hoiekim.turnip.trickdetection.NormalizedRect

// Stubs for the trickdetection part (docs/PORTING.md §7): the members it uses of Turnip/Pose/PoseKeypoint.swift and
// Turnip/Pose/VideoFrameSampler.swift, mirrored by PORTING.md's naming rules. Literal constants and stored
// properties are declarations; every computed member is TODO("stub"). Deleted when the pose port merges.

data class PoseKeypoint(
    val name: String,
    val y: Float,
    val x: Float,
    val confidence: Float,
) {
    companion object {
        val confidenceThreshold: Float = 0.3f

        val names: List<String> = listOf(
            "nose", "left_eye", "right_eye", "left_ear", "right_ear",
            "left_shoulder", "right_shoulder", "left_elbow", "right_elbow",
            "left_wrist", "right_wrist", "left_hip", "right_hip",
            "left_knee", "right_knee", "left_ankle", "right_ankle",
        )
    }
}

data class DetectedPerson(
    val score: Float,
    val box: NormalizedRect,
    val keypoints: List<PoseKeypoint>,
)

data class MultiPoseFrame(
    val primary: PoseFrameResult,
    val people: List<DetectedPerson>,
) {
    constructor(frameIndex: Int, timestamp: TimeInterval, people: List<DetectedPerson>) : this(
        primary = TODO("stub"),
        people = people,
    )

    val frameIndex: Int get() = TODO("stub")

    val timestamp: TimeInterval get() = TODO("stub")
}

data class PoseTrack(
    val id: Int,
    val frames: List<PoseFrameResult>,
)

data class PoseFrameResult(
    val frameIndex: Int,
    val timestamp: TimeInterval,
    val keypoints: List<PoseKeypoint>,
)

class VideoFrameSampler {
    companion object {
        val targetSamplesPerSecond: Int = 10

        fun compositionFrameDuration(minFrameDuration: CMTime, nominalFrameRate: Float): CMTime = TODO("stub")
    }
}
