package com.hoiekim.turnip.cliplist

import com.hoiekim.turnip.contribution.ClipName
import com.hoiekim.turnip.contribution.LabelOrigin
import com.hoiekim.turnip.foundation.TimeInterval
import com.hoiekim.turnip.personalization.ClipEmbedding
import com.hoiekim.turnip.personalization.PersonalSuggestions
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

// Stubs for the personalization part (docs/PORTING.md §7): only the members it uses, mirroring the Swift
// declarations. Deleted at merge and replaced by the real port; everything with logic is TODO("stub").

/** Turnip/ClipList/ClipListItem.swift */
data class ClipListItem(
    val id: UUID = UUID.randomUUID(),
    val window: TrickWindow,
    val cropRect: NormalizedRect,
    val personID: Int? = null,
    val names: List<ClipName> = emptyList(),
    val proposal: ModelProposal? = null,
)

/**
 * Turnip/ClipList/ClipListViewModel.swift: the parameters the personalization tests pass, the asset as its URI
 * (`AVURLAsset`'s URL), files for `URL`s, and the closures' Swift signatures.
 */
class ClipListViewModel(
    items: List<ClipListItem>,
    people: List<PoseTrack> = emptyList(),
    windowEmbeddings: List<WindowEmbeddings> = emptyList(),
    asset: URI,
    assetIdentifier: String,
    duration: TimeInterval,
    exportClip: suspend (ClipSpec, URI, File, (Double) -> Unit) -> File = TODO("stub"),
    saveToPhotos: suspend (File, String?) -> String = TODO("stub"),
    recordSaved: RecordSavedClips = TODO("stub"),
    storePose: suspend (List<PoseFrameResult>, TimeInterval) -> String? = TODO("stub"),
    rankNames: RankClipNames = TODO("stub"),
    recentNames: () -> List<String> = TODO("stub"),
    makeDirectory: () -> File = TODO("stub"),
    settingsProvider: () -> TurnipSettings = TODO("stub"),
    announce: (String) -> Unit = TODO("stub"),
    announceAfterScreenChange: (String) -> Unit = TODO("stub"),
) {
    val clipsToName: List<ClipListItem> get() = TODO("stub")

    fun embedding(item: ClipListItem): ClipEmbedding? = TODO("stub")

    fun suggestions(item: ClipListItem): PersonalSuggestions = TODO("stub")

    fun addName(name: String, origin: LabelOrigin, id: UUID): Unit = TODO("stub")

    suspend fun save(): Boolean = TODO("stub")
}

/** Turnip/ClipList/ClipListViewModel.swift */
typealias RecordSavedClips = (LibrarySave) -> List<EarnedAchievement>

/** Turnip/ClipList/ClipListViewModel.swift */
typealias RankClipNames = (
    embedding: ClipEmbedding?,
    proposal: ModelProposal?,
    used: List<String>,
    given: List<ClipName>,
) -> PersonalSuggestions
