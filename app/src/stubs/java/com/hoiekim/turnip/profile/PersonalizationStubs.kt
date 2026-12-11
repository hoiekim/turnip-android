package com.hoiekim.turnip.profile

import com.hoiekim.turnip.contribution.ClipName
import com.hoiekim.turnip.contribution.ContributionPose
import com.hoiekim.turnip.contribution.LabelOrigin
import com.hoiekim.turnip.contribution.TrickVocabulary
import com.hoiekim.turnip.foundation.TimeInterval
import com.hoiekim.turnip.personalization.ClipEmbedding
import com.hoiekim.turnip.trickdetection.TrickWindow
import com.hoiekim.turnip.trickmodel.ModelProposal
import com.hoiekim.turnip.trickmodel.WindowEmbeddings
import java.io.File
import java.time.Instant
import java.util.UUID

// Stubs for the personalization part (docs/PORTING.md §7): only the members it uses, mirroring the Swift
// declarations. Deleted at merge and replaced by the real port; everything with logic is TODO("stub").

/** Turnip/Profile/ClipLibrary.swift */
data class LibraryClip(
    val id: UUID,
    val sourceAssetID: String,
    val startTime: TimeInterval,
    val endTime: TimeInterval,
    val exportAssetID: String,
    val exportCloudID: String? = null,
    val savedOn: String? = null,
    val names: List<ClipName>,
    val isMe: Boolean,
    val isAutoDetected: Boolean,
    val proposal: ModelProposal? = null,
    val poseID: String? = null,
    val recordedAt: Instant,
    val savedAt: Instant,
    val namedAt: Instant? = null,
)

/** Turnip/Profile/ClipLibrary.swift */
data class DismissedWindow(
    val sourceAssetID: String,
    val poseID: String,
    val startFrame: Int,
    val endFrame: Int,
)

/** Turnip/Profile/ClipLibrary.swift */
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

/** Turnip/Profile/ClipLibrary.swift (`@MainActor final class ClipLibrary: ObservableObject`). */
class ClipLibrary(
    fileURL: File?,
    vocabulary: () -> TrickVocabulary,
    announce: (String) -> Unit = {},
) {
    val clips: List<LibraryClip> get() = TODO("stub")
    val dismissedWindows: List<DismissedWindow> get() = TODO("stub")
    val poseStore: SourcePoseStore get() = TODO("stub")

    fun clip(id: UUID): LibraryClip? = TODO("stub")

    fun record(save: LibrarySave, sourceRecordedAt: Instant?): List<EarnedAchievement> = TODO("stub")

    fun addName(name: String, origin: LabelOrigin, id: UUID): Unit = TODO("stub")

    fun removeName(name: ClipName, id: UUID): Unit = TODO("stub")

    fun delete(id: UUID): Unit = TODO("stub")

    fun removeDismissedWindows(): Unit = TODO("stub")

    companion object {
        val shared: ClipLibrary get() = TODO("stub")
    }
}

/** Turnip/Profile/SourcePoseStore.swift */
class SourcePoseStore private constructor() {
    fun store(pose: ContributionPose): String? = TODO("stub")

    fun pose(id: String): ContributionPose? = TODO("stub")

    fun remove(id: String): Unit = TODO("stub")
}

/** Turnip/Profile/TrickNaming.swift */
data class Trick(val key: String, val name: String)

/** Turnip/Profile/TrickNaming.swift */
object TrickNaming {
    fun tricks(label: String, vocabulary: TrickVocabulary): List<Trick> = TODO("stub")

    fun tricks(names: List<ClipName>, vocabulary: TrickVocabulary): List<Trick> = TODO("stub")
}

/** Turnip/Profile/Achievements.swift (only named, as what a library save returns). */
class EarnedAchievement private constructor()
