package com.hoiekim.turnip.nameclips

import com.hoiekim.turnip.contribution.ClipName
import com.hoiekim.turnip.contribution.LabelOrigin
import com.hoiekim.turnip.contribution.TrickVocabulary
import com.hoiekim.turnip.personalization.PersonalSuggestions

// Stubs for the personalization part (docs/PORTING.md §7): only the members it uses, mirroring the Swift
// declarations. Deleted at merge and replaced by the real port; everything with logic is TODO("stub").

/** Turnip/NameClips/ClipNamingFields.swift */
object NamingSuggestions {
    fun ordered(
        draft: String,
        given: List<ClipName>,
        suggested: PersonalSuggestions,
        vocabulary: TrickVocabulary,
    ): List<String> = TODO("stub")

    fun origin(name: String, vocabulary: TrickVocabulary): LabelOrigin = TODO("stub")
}
