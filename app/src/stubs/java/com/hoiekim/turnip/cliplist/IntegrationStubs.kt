package com.hoiekim.turnip.cliplist

import com.hoiekim.turnip.clipeditor.ClipEditorResult
import com.hoiekim.turnip.contribution.ClipName
import com.hoiekim.turnip.contribution.LabelOrigin
import com.hoiekim.turnip.designsystem.AccessibilityAnnouncing
import com.hoiekim.turnip.foundation.CMTime
import com.hoiekim.turnip.foundation.TimeInterval
import com.hoiekim.turnip.pose.PoseFrameResult
import com.hoiekim.turnip.pose.PoseTrack
import com.hoiekim.turnip.profile.EarnedAchievement
import com.hoiekim.turnip.profile.LibrarySave
import com.hoiekim.turnip.settings.TurnipSettings
import com.hoiekim.turnip.trickdetection.ClipSpec
import com.hoiekim.turnip.trickdetection.NormalizedRect
import com.hoiekim.turnip.trickdetection.TrickWindow
import com.hoiekim.turnip.trickmodel.ModelProposal
import com.hoiekim.turnip.trickmodel.WindowEmbeddings
import java.io.File
import java.net.URI
import java.util.UUID


// Stubs for the profile part (docs/PORTING.md §7): deleted at merge, replaced by the real port. The Name Clips tests
// in ClipLibraryTests and DismissedWindowTests drive `ClipListViewModel`; its `AVAsset` is a `java.net.URI`.

data class ClipListItem(
    val id: UUID = UUID.randomUUID(),
    val window: TrickWindow,
    val cropRect: NormalizedRect,
    val personID: Int? = null,
    val names: List<ClipName> = emptyList(),
    val isMe: Boolean = true,
    val isAutoDetected: Boolean = false,
    val proposal: ModelProposal? = null,
    val proposedFrames: IntRange? = null,
) {
    val durationLabel: String get() = TODO("stub")
}

typealias ExportOneClip =
    suspend (spec: ClipSpec, asset: URI, directory: File, progress: (Double) -> Unit) -> File

typealias SaveOneClipToPhotos = suspend (fileURL: File, albumTitle: String?) -> String

typealias RecordSavedClips = (LibrarySave) -> List<EarnedAchievement>

typealias StoreSourcePose = suspend (frames: List<PoseFrameResult>, duration: TimeInterval) -> String?

sealed class ClipSaveError : Exception() {
    data class PhotosSaveFailed(val reason: String) : ClipSaveError()
}

@Suppress("UNUSED_PARAMETER")
class ClipListViewModel(
    items: List<ClipListItem>,
    poseFrames: List<PoseFrameResult> = emptyList(),
    people: List<PoseTrack> = emptyList(),
    windowEmbeddings: List<WindowEmbeddings> = emptyList(),
    asset: URI,
    assetIdentifier: String,
    duration: TimeInterval,
    exportClip: ExportOneClip,
    saveToPhotos: SaveOneClipToPhotos,
    recordSaved: RecordSavedClips,
    storePose: StoreSourcePose,
    makeDirectory: () -> File,
    settingsProvider: () -> TurnipSettings,
    announce: AccessibilityAnnouncing,
    announceAfterScreenChange: AccessibilityAnnouncing,
) {
    val clipsToName: List<ClipListItem> get() = TODO("stub")

    var saveFailureMessage: String?
        get() = TODO("stub")
        set(value) = TODO("stub")

    suspend fun save(): Boolean = TODO("stub")

    /** `addName(_:origin:to:)`. */
    fun addName(name: String, origin: LabelOrigin, id: UUID): Unit = TODO("stub")

    /** `applyEditorResult(_:to:)`. */
    fun applyEditorResult(result: ClipEditorResult, id: UUID): Unit = TODO("stub")

    fun delete(id: UUID): Unit = TODO("stub")
}



// Stubs for the pose part (docs/PORTING.md §7): ClipList declarations pose and media use.

/** Stub of `ClipListItem.swift`'s `ClipListItem` (only the type is used, by `SelectedVideo.draftClips`). */

/** Stub of `ClipThumbnailLoader.swift`'s `actor ClipThumbnailLoader`. */
class ClipThumbnailLoader {
    companion object {
        val fallbackSeekTolerance: CMTime get() = TODO("stub")
    }
}
