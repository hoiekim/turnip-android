package com.hoiekim.turnip.nameclips

import com.hoiekim.turnip.contribution.ClipName
import com.hoiekim.turnip.contribution.LabelOrigin
import com.hoiekim.turnip.contribution.TrickVocabulary
import com.hoiekim.turnip.personalization.PersonalSuggestions

/**
 * The naming step's suggestions (`docs/PERSONALIZATION_DESIGN.md` §4.2), the same on every screen that names a clip.
 * (On iOS this sits in `ClipNamingFields.swift`, beside the fields that show it.)
 */
object NamingSuggestions {
    private const val LIMIT = 8

    /**
     * Names used on this video first, then the user's own names closest to the clip, then the model's below-bar
     * names, then the names the user gave other clips most recently, then the vocabulary's matches for what is
     * typed, led by a near-miss correction; none the clip already has.
     */
    fun ordered(
        draft: String,
        given: List<ClipName>,
        suggested: PersonalSuggestions,
        vocabulary: TrickVocabulary,
    ): List<String> {
        val query = TrickVocabulary.normalized(draft)
        val personal = (suggested.used + suggested.nearest + suggested.belowBar + suggested.recent).filter {
            query.isEmpty() || TrickVocabulary.normalized(it).contains(query)
        }
        val corrected = listOfNotNull(vocabulary.suggestedCorrection(draft))
        val seen = given.map { TrickVocabulary.normalized(it.name) }.toMutableSet()
        return (personal + corrected + vocabulary.names(query))
            .filter { seen.add(TrickVocabulary.normalized(it)) }
            .take(LIMIT)
    }

    /**
     * A pick from the vocabulary is `vocabulary`. A name the vocabulary doesn't know was typed once, on this video
     * or an earlier one, so it stays `typed`, and so does one only the user's own synonyms know: the farm's
     * vocabulary doesn't have it.
     */
    fun origin(name: String, vocabulary: TrickVocabulary): LabelOrigin =
        if (vocabulary.canonicalName(name) == null || vocabulary.isPersonal(name)) {
            LabelOrigin.typed
        } else {
            LabelOrigin.vocabulary
        }
}
