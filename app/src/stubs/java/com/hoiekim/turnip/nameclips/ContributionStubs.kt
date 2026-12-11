package com.hoiekim.turnip.nameclips

import com.hoiekim.turnip.contribution.ClipName
import com.hoiekim.turnip.contribution.LabelOrigin
import com.hoiekim.turnip.contribution.TrickVocabulary
import com.hoiekim.turnip.personalization.PersonalSuggestions

// Stub for the contribution part (docs/PORTING.md §7): Turnip/NameClips/ClipNamingFields.swift's
// `NamingSuggestions`, which TrickSynonymTests exercises.
object NamingSuggestions {
    fun ordered(
        draft: String,
        given: List<ClipName>,
        suggested: PersonalSuggestions,
        vocabulary: TrickVocabulary,
    ): List<String> = TODO("stub")

    fun origin(name: String, vocabulary: TrickVocabulary): LabelOrigin = TODO("stub")
}
