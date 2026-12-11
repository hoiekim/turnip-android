package com.hoiekim.turnip.pose

// Stubs for the contribution part (docs/PORTING.md §7): Turnip/Pose/PoseKeypoint.swift, only the members
// contribution uses.

data class PoseKeypoint(val name: String, val y: Float, val x: Float, val confidence: Float) {
    companion object {
        val names: List<String>
            get() = TODO("stub")
    }
}

data class PoseFrameResult(val frameIndex: Int, val timestamp: Double, val keypoints: List<PoseKeypoint>) {
    val usableKeypointCount: Int
        get() = TODO("stub")
}
