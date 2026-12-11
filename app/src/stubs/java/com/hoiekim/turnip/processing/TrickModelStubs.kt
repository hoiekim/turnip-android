package com.hoiekim.turnip.processing

import com.hoiekim.turnip.foundation.*
import com.hoiekim.turnip.pose.*
import com.hoiekim.turnip.settings.*
import com.hoiekim.turnip.trickdetection.*
import com.hoiekim.turnip.trickmodel.*

// Stubs for the trickmodel part (docs/PORTING.md §7): Processing/ProcessingPipeline.swift.

class ProcessedClip {
    val window: TrickWindow get() = TODO("stub")
    val personID: Int? get() = TODO("stub")
    val proposal: ModelProposal? get() = TODO("stub")
    val proposedFrames: IntRange? get() = TODO("stub")
}

class DetectedClips {
    val clips: List<ProcessedClip> get() = TODO("stub")
    val people: List<PoseTrack> get() = TODO("stub")
    val windowEmbeddings: List<WindowEmbeddings> get() = TODO("stub")
}

class ProcessingPipeline(val proposalRules: TrickProposalRules = TrickProposalRules()) {
    fun detect(
        frames: List<MultiPoseFrame>,
        mode: PersonMode,
        renderedPixelSize: CGSize,
        duration: TimeInterval? = null,
        proposer: TrickProposer? = null,
    ): DetectedClips = TODO("stub")
}
