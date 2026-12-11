package com.hoiekim.turnip.personalization

import com.hoiekim.turnip.contribution.ClipName
import com.hoiekim.turnip.trickdetection.TrickWindow
import com.hoiekim.turnip.trickmodel.ModelProposal
import com.hoiekim.turnip.trickmodel.WindowEmbeddings

// Stubs for the cliplist part (docs/PORTING.md §7): deleted at merge, replaced by the real port.

data class ClipEmbedding(val modelVersion: String, val vector: List<Float>, val centralNames: List<String>)

data class PersonalSuggestions(
    val used: List<String>,
    val nearest: List<String> = emptyList(),
    val belowBar: List<String> = emptyList(),
    val recent: List<String> = emptyList(),
) {
    fun withRecent(names: List<String>): PersonalSuggestions = TODO("stub")
}

class PersonalLayer {
    fun suggestions(
        embedding: ClipEmbedding?,
        proposal: ModelProposal?,
        used: List<String>,
        given: List<ClipName>,
    ): PersonalSuggestions = TODO("stub")

    companion object {
        val shared: PersonalLayer get() = TODO("stub")
    }
}

fun WindowEmbeddings.clipEmbedding(window: TrickWindow): ClipEmbedding? = TODO("stub")
