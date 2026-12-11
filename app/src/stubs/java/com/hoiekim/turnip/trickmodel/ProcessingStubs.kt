package com.hoiekim.turnip.trickmodel

import com.hoiekim.turnip.foundation.TimeInterval
import com.hoiekim.turnip.personalization.*
import com.hoiekim.turnip.pose.*
import com.hoiekim.turnip.trickdetection.*
import kotlin.random.Random

// Stubs for the processing part (docs/PORTING.md §7): only the members it uses, mirroring Turnip/TrickModel/*.swift.
// Everything with logic is TODO("stub"). Swift's `using generator: inout RandomNumberGenerator` is a kotlin Random.

/** Turnip/TrickModel/TrickModel.swift */
class TrickModel private constructor()

/** Turnip/TrickModel/TrickModelLoader.swift */
class TrickModelLoader private constructor() {
    suspend fun model(): TrickModel? = TODO("stub")

    companion object {
        val shared: TrickModelLoader get() = TODO("stub")
    }
}

/** Turnip/TrickModel/TrickProposals.swift */
class ModelProposal private constructor()

/** Turnip/TrickModel/TrickProposals.swift */
class WindowEmbeddings private constructor()

/** Turnip/TrickModel/TrickProposals.swift */
data class TrickProposalRules(
    val scoreThreshold: Float = 0.5f,
    val suppressionOverlap: Float = 0.5f,
    val mergeGapFrames: Int = 5,
    val prefillThreshold: Float = 0.5f,
    val blindSampleRate: Double = 0.1,
)

/** Turnip/TrickModel/TrickProposals.swift. `frames` is Swift's half-open `Range<Int>`. */
data class ProposedClip(
    val window: TrickWindow,
    val frames: IntRange,
    val proposal: ModelProposal,
    val confidence: Float,
)

/** Turnip/TrickModel/TrickProposals.swift */
data class TrickModelProposals(val clips: List<ProposedClip>, val embeddings: WindowEmbeddings?)

/** Turnip/TrickModel/TrickProposals.swift */
data class TrickProposer(val model: TrickModel, val keepLayer: PersonalKeepLayer?) {
    fun proposals(
        frames: List<PoseFrameResult>,
        duration: TimeInterval?,
        personID: Int?,
        rules: TrickProposalRules,
        generator: Random,
    ): TrickModelProposals = TODO("stub")
}
