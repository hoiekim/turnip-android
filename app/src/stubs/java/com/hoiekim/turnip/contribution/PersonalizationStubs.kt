package com.hoiekim.turnip.contribution

import com.hoiekim.turnip.trickdetection.TrickWindow

// Stubs for the personalization part (docs/PORTING.md §7): only the members it uses, mirroring the Swift
// declarations. Deleted at merge and replaced by the real port; everything with logic is TODO("stub").

/** Turnip/Contribution/FarmClient.swift */
enum class LabelOrigin(val rawValue: String) {
    typed("typed"),
    vocabulary("vocabulary"),
    model("model"),
}

/** Turnip/Contribution/FarmClient.swift */
data class ClipName(val name: String, val origin: LabelOrigin)

/** Turnip/Contribution/TrickVocabulary.swift */
data class TrickSynonym(val name: String, val sameAs: String)

/** Turnip/Contribution/TrickVocabulary.swift */
data class TrickVocabulary(
    val taxonomyVersion: Int,
    val entries: List<Entry>,
    val personalSpellings: Set<String> = emptySet(),
) {
    data class Entry(val canonical: String, val aliases: List<String>)

    fun merging(synonyms: List<TrickSynonym>): TrickVocabulary = TODO("stub")

    fun canonicalName(name: String): String? = TODO("stub")
}

/** Turnip/Contribution/TrickVocabulary.swift (`@MainActor final class VocabularyStore: ObservableObject`). */
class VocabularyStore private constructor() {
    val current: TrickVocabulary get() = TODO("stub")

    companion object {
        val shared: VocabularyStore get() = TODO("stub")
    }
}

/**
 * Turnip/Contribution/ContributionPose.swift. `canonicalFrames(of:frameCount:)` returns Swift's `(start:, end:)`
 * tuple; personalization only destructures it.
 */
data class ContributionPose(val sampleRate: Float, val slots: List<List<Float>?>) {
    data class CanonicalFrames(val start: Int, val end: Int)

    companion object {
        const val canonicalRate: Float = 10f

        fun canonicalFrames(window: TrickWindow, frameCount: Int): CanonicalFrames = TODO("stub")
    }
}
