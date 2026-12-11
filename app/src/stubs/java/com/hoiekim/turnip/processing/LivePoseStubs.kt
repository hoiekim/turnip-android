package com.hoiekim.turnip.processing

import com.hoiekim.turnip.foundation.CGSize
import com.hoiekim.turnip.foundation.TimeInterval
import com.hoiekim.turnip.livepose.PoseFrameStore
import com.hoiekim.turnip.pose.MultiPoseFrame
import com.hoiekim.turnip.pose.PoseKeypoint
import com.hoiekim.turnip.pose.VideoFrameSampler
import com.hoiekim.turnip.settings.PersonMode
import com.hoiekim.turnip.trickmodel.TrickProposer

// Stubs for the processing part's types, mirroring Turnip/Processing/*.swift (docs/PORTING.md §7). Deleted at merge.

class ProcessingPipeline(val sampleRate: Int = VideoFrameSampler.targetSamplesPerSecond) {
    suspend fun loadProposer(): TrickProposer? = TODO("stub")

    fun detect(
        frames: List<MultiPoseFrame>,
        mode: PersonMode,
        renderedPixelSize: CGSize,
        duration: TimeInterval? = null,
        proposer: TrickProposer? = null,
    ): DetectedClips = TODO("stub")
}

class DetectedClips private constructor()

data class PartialPoseFrames(
    val store: PoseFrameStore,
    val interval: TimeInterval,
    val renderedPixelSize: CGSize,
)

fun PersonMode.skeletons(frame: MultiPoseFrame): List<List<PoseKeypoint>> = TODO("stub")
