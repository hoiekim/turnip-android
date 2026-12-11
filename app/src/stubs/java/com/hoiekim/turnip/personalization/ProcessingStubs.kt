package com.hoiekim.turnip.personalization

// Stubs for the processing part (docs/PORTING.md §7): only the members it uses, mirroring
// Turnip/Personalization/*.swift. Everything with logic is TODO("stub").

/** Turnip/Personalization/KeepLayer.swift */
class PersonalKeepLayer private constructor()

/** Turnip/Personalization/PersonalLayer.swift (main-thread state on iOS: `@MainActor final class`). */
class PersonalLayer private constructor() {
    val keepLayer: PersonalKeepLayer? get() = TODO("stub")

    companion object {
        val shared: PersonalLayer get() = TODO("stub")
    }
}
