package com.hoiekim.turnip.trickmodel

import com.hoiekim.turnip.contribution.ContributionPose
import com.hoiekim.turnip.foundation.TimeInterval
import com.hoiekim.turnip.pose.PoseFrameResult
import kotlinx.serialization.Serializable

// Stubs for the profile part (docs/PORTING.md §7): deleted at merge, replaced by the real port.

@Serializable
data class ModelProposal(
    val modelVersion: String,
    val suggestedNames: List<String>,
    val belowBarNames: List<String> = emptyList(),
    val suggestionsWithheld: Boolean,
)

class WindowEmbeddings

/** Used by `SourcePoseStoreTests`' `PoseDecodingTests`. */
class TrickModelInput(pose: ContributionPose) {
    companion object {
        /** `init?(frames:duration:)`. */
        fun frames(frames: List<PoseFrameResult>, duration: TimeInterval?): TrickModelInput? = TODO("stub")
    }
}
