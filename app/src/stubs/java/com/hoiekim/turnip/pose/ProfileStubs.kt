package com.hoiekim.turnip.pose

import com.hoiekim.turnip.foundation.TimeInterval

// Stubs for the profile part (docs/PORTING.md §7): deleted at merge, replaced by the real port.

data class PoseFrameResult(val frameIndex: Int, val timestamp: TimeInterval)

/** PoseFixture (a pose test helper), used by `SourcePoseStoreTests`' `PoseDecodingTests`. */
object PoseFixture {
    fun frames(hipXPositions: List<Float>, blankFrames: Set<Int> = emptySet()): List<PoseFrameResult> = TODO("stub")
}
