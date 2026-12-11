package com.hoiekim.turnip.personalization

// Stub for the contribution part (docs/PORTING.md §7): Turnip/Personalization/NamePrototypes.swift's
// `PersonalSuggestions`, which TrickSynonymTests exercises.
data class PersonalSuggestions(
    val used: List<String>,
    val nearest: List<String> = emptyList(),
    val belowBar: List<String> = emptyList(),
    val recent: List<String> = emptyList(),
) {
    fun withRecent(names: List<String>): PersonalSuggestions = TODO("stub")
}
