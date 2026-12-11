package com.hoiekim.turnip.personalization

import com.hoiekim.turnip.profile.LibrarySave
import com.hoiekim.turnip.trickmodel.WindowEmbeddings

// Stubs for the profile part (docs/PORTING.md §7): deleted at merge, replaced by the real port.

class ClipEmbedding

class PersonalLayer {
    fun record(save: LibrarySave): Unit = TODO("stub")

    companion object {
        val shared: PersonalLayer get() = TODO("stub")
    }
}

/** TurnipTests/PersonalKeepLayerTests.swift's `KeepFixture`, a test helper of the personalization tests. */
object KeepFixture {
    fun run(scores: List<Float>, axes: List<Int>, version: String = "v1", personID: Int? = null): WindowEmbeddings =
        TODO("stub")
}
