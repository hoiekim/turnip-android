package com.hoiekim.turnip.processing

import com.hoiekim.turnip.foundation.CGSize
import com.hoiekim.turnip.foundation.TimeInterval
import com.hoiekim.turnip.livepose.PoseFrameStore
import com.hoiekim.turnip.pose.PoseFrameResult
import com.hoiekim.turnip.pose.PoseTrack
import com.hoiekim.turnip.trickdetection.NormalizedRect
import com.hoiekim.turnip.trickdetection.TrickWindow
import com.hoiekim.turnip.trickmodel.ModelProposal
import com.hoiekim.turnip.trickmodel.WindowEmbeddings
import java.io.File
import java.net.URI

// Stubs for the cliplist part (docs/PORTING.md §7): deleted at merge, replaced by the real port.

data class ProcessedClip(
    val window: TrickWindow,
    val cropRect: NormalizedRect,
    val personID: Int? = null,
    val proposal: ModelProposal? = null,
    val proposedFrames: IntRange? = null,
    val confidence: Float? = null,
)

data class DetectedClips(
    val clips: List<ProcessedClip>,
    val poseFrames: List<PoseFrameResult>,
    val people: List<PoseTrack> = emptyList(),
    val windowEmbeddings: List<WindowEmbeddings> = emptyList(),
)

class PartialPoseFrames {
    val store: PoseFrameStore get() = TODO("stub")
}

class VideoPoseArchive(directory: File?) {
    class Fingerprint {
        companion object {
            suspend fun of(asset: URI): Fingerprint? = TODO("stub")
        }
    }

    fun keep(pose: PartialPoseFrames, assetIdentifier: String, fingerprint: Fingerprint): Unit = TODO("stub")

    fun pose(assetIdentifier: String, fingerprint: Fingerprint): PartialPoseFrames? = TODO("stub")

    companion object {
        val shared: VideoPoseArchive get() = TODO("stub")
    }
}

class ProcessingPipeline {
    fun detectClips(
        frames: List<PoseFrameResult>,
        renderedPixelSize: CGSize,
        duration: TimeInterval? = null,
    ): List<ProcessedClip> = TODO("stub")
}
