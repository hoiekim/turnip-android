package com.hoiekim.turnip.cliplist

import com.hoiekim.turnip.contribution.ClipName
import com.hoiekim.turnip.trickdetection.NormalizedRect
import com.hoiekim.turnip.trickdetection.TrickWindow
import com.hoiekim.turnip.trickmodel.ModelProposal
import java.util.UUID

// Stub for the contribution part (docs/PORTING.md §7): Turnip/ClipList/ClipListItem.swift, only the members
// contribution uses (always passed by name).
data class ClipListItem(
    val id: UUID = UUID.randomUUID(),
    val window: TrickWindow,
    val cropRect: NormalizedRect,
    val personID: Int? = null,
    val names: List<ClipName> = emptyList(),
    val isMe: Boolean = true,
    val isAutoDetected: Boolean = false,
    val proposal: ModelProposal? = null,
)
