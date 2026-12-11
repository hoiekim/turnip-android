package com.hoiekim.turnip.pose

import com.hoiekim.turnip.foundation.TimeInterval
import java.io.File

// Stubs for the profile part (docs/PORTING.md §7): deleted at merge, replaced by the real port.

data class PoseFrameResult(val frameIndex: Int, val timestamp: TimeInterval)

data class PoseTrack(val id: Int, val frames: List<PoseFrameResult>)

// Test helpers the profile tests use (TurnipTests/PoseFixture.swift, TurnipTests/TestVideoWriter.swift). They port
// beside the pose tests; stubbed here until then.

/** TurnipTests/PoseFixture.swift */
object PoseFixture {
    fun frames(hipXPositions: List<Float>, blankFrames: Set<Int> = emptySet()): List<PoseFrameResult> = TODO("stub")
}

/** TurnipTests/TestVideoWriter.swift */
object TestVideoWriter {
    suspend fun writeTestVideo(frameCount: Int, width: Int, height: Int, fps: Int): File = TODO("stub")
}
