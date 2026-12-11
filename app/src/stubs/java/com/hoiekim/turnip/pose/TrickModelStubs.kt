package com.hoiekim.turnip.pose

import com.hoiekim.turnip.foundation.*
import com.hoiekim.turnip.trickdetection.*

// Stubs for the trickmodel part (docs/PORTING.md §7): Pose/PoseKeypoint.swift.

data class PoseKeypoint(val name: String, val y: Float, val x: Float, val confidence: Float) {
    companion object {
        val names: List<String> = listOf(
            "nose", "left_eye", "right_eye", "left_ear", "right_ear",
            "left_shoulder", "right_shoulder", "left_elbow", "right_elbow",
            "left_wrist", "right_wrist", "left_hip", "right_hip",
            "left_knee", "right_knee", "left_ankle", "right_ankle",
        )
    }
}

data class DetectedPerson(val score: Float, val box: NormalizedRect, val keypoints: List<PoseKeypoint>)

data class MultiPoseFrame(val primary: PoseFrameResult, val people: List<DetectedPerson>) {
    constructor(frameIndex: Int, timestamp: TimeInterval, people: List<DetectedPerson>) : this(TODO("stub"), people)

    val frameIndex: Int get() = TODO("stub")
    val timestamp: TimeInterval get() = TODO("stub")
}

data class PoseTrack(val id: Int, val frames: List<PoseFrameResult>)

data class PoseFrameResult(val frameIndex: Int, val timestamp: TimeInterval, val keypoints: List<PoseKeypoint>)
