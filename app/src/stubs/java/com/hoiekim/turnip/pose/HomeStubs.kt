package com.hoiekim.turnip.pose

import com.hoiekim.turnip.foundation.TimeInterval

// Stubs for the home part (docs/PORTING.md §7): replaced by the real port of Turnip/Pose/PoseKeypoint.swift and,
// for the tests, TurnipTests/PoseFixture.swift (pose's test helpers, with `MultiPoseFrame(single:)`).

class PoseKeypoint private constructor()

data class PoseFrameResult(val frameIndex: Int, val timestamp: TimeInterval, val keypoints: List<PoseKeypoint>)

class MultiPoseFrame private constructor() {
    companion object
}

object PoseFixture {
    fun frames(hipXPositions: List<Float>, blankFrames: Set<Int> = emptySet()): List<PoseFrameResult> = TODO("stub")
}

fun MultiPoseFrame.Companion.single(frame: PoseFrameResult): MultiPoseFrame = TODO("stub")
