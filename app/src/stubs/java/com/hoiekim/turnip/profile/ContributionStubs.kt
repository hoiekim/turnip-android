package com.hoiekim.turnip.profile

import com.hoiekim.turnip.contribution.ClipName
import com.hoiekim.turnip.contribution.TrickVocabulary
import com.hoiekim.turnip.trickmodel.ModelProposal
import java.time.Instant
import java.util.UUID

// Stubs for the contribution part (docs/PORTING.md §7): Turnip/Profile/ClipLibrary.swift and TrickNaming.swift,
// only the members contribution uses.

data class LibraryClip(
    val id: UUID,
    val sourceAssetID: String,
    val startTime: Double,
    val endTime: Double,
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

class ClipLibrary {
    fun clip(id: UUID): LibraryClip? = TODO("stub")

    companion object {
        val shared: ClipLibrary by lazy { TODO("stub") }
    }
}

data class Trick(val key: String, val name: String)

object TrickNaming {
    fun tricks(label: String, vocabulary: TrickVocabulary): List<Trick> = TODO("stub")
}
