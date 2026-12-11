package com.hoiekim.turnip.contribution

import com.hoiekim.turnip.foundation.*
import com.hoiekim.turnip.pose.*

// Stubs for the trickmodel part (docs/PORTING.md §7): Contribution/ContributionPose.swift and FarmClient.swift.

data class ContributionPose(val sampleRate: Float, val slots: List<List<Float>?>) {
    val canonicalFrameCount: Int get() = TODO("stub")

    companion object {
        val canonicalRate: Float = 10f
        val keypointCount: Int = 17

        /** Swift's failable `init?(frames:duration:)`. */
        fun frames(frames: List<PoseFrameResult>, duration: TimeInterval): ContributionPose? = TODO("stub")
    }
}

enum class LabelOrigin(val rawValue: String) {
    typed("typed"),
    vocabulary("vocabulary"),
    model("model"),
}

data class ClipName(val name: String, val origin: LabelOrigin)
