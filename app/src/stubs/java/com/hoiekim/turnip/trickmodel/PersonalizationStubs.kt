package com.hoiekim.turnip.trickmodel

import com.hoiekim.turnip.contribution.ContributionPose
import java.io.File

// Stubs for the personalization part (docs/PORTING.md §7): only the members it uses, mirroring the Swift
// declarations. Deleted at merge and replaced by the real port; everything with logic is TODO("stub").

/** Turnip/TrickModel/TrickProposals.swift */
data class ModelProposal(
    val modelVersion: String,
    val suggestedNames: List<String>,
    val belowBarNames: List<String> = emptyList(),
    val suggestionsWithheld: Boolean,
)

/** Turnip/TrickModel/TrickProposals.swift */
data class WindowEmbeddings(
    val personID: Int?,
    val modelVersion: String,
    val descriptor: TrickModelDescriptor,
    val rows: List<List<Float>>,
    val probabilities: List<List<Float>>,
)

/** Turnip/TrickModel/TrickProposals.swift */
class TrickProposalRules {
    fun segments(decoded: List<TrickSegment>, keep: ((TrickSegment) -> Boolean?)? = null): List<TrickSegment> =
        TODO("stub")

    companion object {
        /** Swift's `Range<Float>` `0.3..<0.7`. */
        val personalBand: OpenEndRange<Float> get() = TODO("stub")
    }
}

/** Turnip/TrickModel/TrickProposals.swift (`extension TrickModel`). */
fun TrickModel.windowEmbeddings(output: TrickModelOutput, personID: Int?): WindowEmbeddings? = TODO("stub")

/** Turnip/TrickModel/TrickSegment.swift */
data class TrickSegment(
    val startFrame: Int,
    val endFrame: Int,
    val score: Float,
    val trickNames: List<String>,
    val nameScores: List<Float>,
)

/** Turnip/TrickModel/TrickSegment.swift */
data class TrickModelDescriptor(
    val classes: List<String>,
    val windowFrames: Int,
    val windowStride: Int,
    val backgroundClass: String = "background",
    val comboSeparator: Char = '+',
) {
    fun segments(rows: List<List<Float>>): List<TrickSegment> = TODO("stub")
}

/** Turnip/TrickModel/TrickModel.swift */
sealed class TrickModelError(message: String) : Exception(message) {
    data object UnexpectedOutput : TrickModelError("unexpectedOutput")
}

/** Turnip/TrickModel/TrickModel.swift */
class TrickModelOutput private constructor()

/** Turnip/TrickModel/TrickModel.swift */
class TrickModel private constructor() {
    val version: String get() = TODO("stub")
    val hasEmbeddings: Boolean get() = TODO("stub")

    fun run(input: TrickModelInput): TrickModelOutput? = TODO("stub")

    companion object {
        suspend fun load(artifact: File, version: String): TrickModel = TODO("stub")
    }
}

/** Turnip/TrickModel/TrickModelInput.swift (`init(pose:)`). */
class TrickModelInput {
    constructor(pose: ContributionPose) {
        TODO("stub")
    }
}

/** Turnip/TrickModel/TrickModelLoader.swift */
class TrickModelLoader private constructor() {
    suspend fun model(): TrickModel? = TODO("stub")

    companion object {
        val shared: TrickModelLoader get() = TODO("stub")
    }
}
