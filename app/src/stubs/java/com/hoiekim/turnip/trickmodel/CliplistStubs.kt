package com.hoiekim.turnip.trickmodel

import com.hoiekim.turnip.contribution.ClipName
import kotlinx.serialization.Serializable

// Stubs for the cliplist part (docs/PORTING.md §7): deleted at merge, replaced by the real port.

@Serializable
data class ModelProposal(
    val modelVersion: String,
    val suggestedNames: List<String>,
    val belowBarNames: List<String> = emptyList(),
    val suggestionsWithheld: Boolean,
) {
    val prefilledNames: List<ClipName> get() = TODO("stub")
}

@Serializable
data class TrickModelDescriptor(
    val classes: List<String>,
    val windowFrames: Int,
    val windowStride: Int,
    val backgroundClass: String = "background",
    val comboSeparator: Char = '+',
)

@Serializable
data class WindowEmbeddings(
    val personID: Int?,
    val modelVersion: String,
    val descriptor: TrickModelDescriptor,
    val rows: List<List<Float>>,
    val probabilities: List<List<Float>>,
)
