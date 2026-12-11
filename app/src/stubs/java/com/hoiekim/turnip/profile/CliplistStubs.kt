package com.hoiekim.turnip.profile

import com.hoiekim.turnip.contribution.ClipName
import com.hoiekim.turnip.foundation.TimeInterval
import com.hoiekim.turnip.personalization.ClipEmbedding
import com.hoiekim.turnip.pose.PoseFrameResult
import com.hoiekim.turnip.trickdetection.TrickWindow
import com.hoiekim.turnip.trickmodel.ModelProposal
import com.hoiekim.turnip.trickmodel.WindowEmbeddings
import java.time.Instant
import java.util.UUID

// Stubs for the cliplist part (docs/PORTING.md §7): deleted at merge, replaced by the real port.

data class DismissedWindow(val sourceAssetID: String, val poseID: String, val startFrame: Int, val endFrame: Int)

data class LibrarySave(
    val sourceAssetID: String,
    val sourceDuration: TimeInterval,
    val clips: List<Clip>,
    val dismissedWindows: List<DismissedWindow> = emptyList(),
    val runs: Map<String, WindowEmbeddings> = emptyMap(),
    val sourceRecordedAt: Instant? = null,
) {
    data class Clip(
        val id: UUID,
        val window: TrickWindow,
        val exportAssetID: String,
        val names: List<ClipName>,
        val isMe: Boolean,
        val isAutoDetected: Boolean,
        val proposal: ModelProposal?,
        val poseID: String? = null,
        val embedding: ClipEmbedding? = null,
    )
}

class LibraryClip

class EarnedAchievement

object ProfileAccessibility {
    fun earnedAnnouncement(earned: List<EarnedAchievement>): String = TODO("stub")
}

class ClipLibrary {
    val recentNames: List<String> get() = TODO("stub")

    companion object {
        val shared: ClipLibrary get() = TODO("stub")
    }
}

fun recordInClipLibrary(save: LibrarySave): List<EarnedAchievement> = TODO("stub")

suspend fun storeSourcePose(frames: List<PoseFrameResult>, duration: TimeInterval): String? = TODO("stub")
