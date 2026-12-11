package com.hoiekim.turnip.processing

import com.hoiekim.turnip.foundation.CGSize
import com.hoiekim.turnip.foundation.TimeInterval
import com.hoiekim.turnip.livepose.PoseFrameStore
import com.hoiekim.turnip.pose.MultiPoseFrame
import com.hoiekim.turnip.pose.PoseFrameResult
import com.hoiekim.turnip.trickdetection.NormalizedRect
import com.hoiekim.turnip.trickdetection.TrickWindow

// Stubs for the home part (docs/PORTING.md §7): replaced by the real port of Turnip/Processing.

data class ProcessedClip(val window: TrickWindow, val cropRect: NormalizedRect)

data class DetectedClips(val clips: List<ProcessedClip>, val poseFrames: List<PoseFrameResult>)

data class PartialPoseFrames(val store: PoseFrameStore, val interval: TimeInterval, val renderedPixelSize: CGSize) {
    constructor(frames: List<MultiPoseFrame>, interval: TimeInterval, renderedPixelSize: CGSize) :
        this(TODO("stub") as PoseFrameStore, interval, renderedPixelSize)
}

sealed class VideoTrashOutcome {
    data object Kept : VideoTrashOutcome()

    data class Failed(val value: String) : VideoTrashOutcome()

    data class Slide(val value: BrowseSwipe.Direction, val browse: () -> Boolean) : VideoTrashOutcome()

    data object Close : VideoTrashOutcome()
}

object BrowseSwipe {
    enum class Direction {
        previous,
        next,
    }
}
