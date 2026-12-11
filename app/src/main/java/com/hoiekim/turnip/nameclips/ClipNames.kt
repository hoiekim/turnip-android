package com.hoiekim.turnip.nameclips

import com.hoiekim.turnip.contribution.ClipName
import com.hoiekim.turnip.contribution.LabelOrigin
import com.hoiekim.turnip.contribution.TrickVocabulary

// The naming rules a clip's names follow wherever they are given (`docs/PROFILE_DESIGN.md` §4): on Name Clips
// before the save, and on the Profile's screens after it. Swift's `mutating` extensions on `[ClipName]`, here on
// a mutable copy the caller writes back.

/**
 * Adds a trick name, trimmed. A blank name, or one already here in any case, changes nothing. Returns whether the
 * name was added.
 */
fun MutableList<ClipName>.addName(name: String, origin: LabelOrigin): Boolean {
    val trimmed = name.trim()
    if (trimmed.isEmpty()) return false
    val key = TrickVocabulary.normalized(trimmed)
    if (any { TrickVocabulary.normalized(it.name) == key }) return false
    add(ClipName(trimmed, origin))
    return true
}

/**
 * "Did you mean": puts the vocabulary's spelling in [name]'s place, as a pick, dropping another name that already
 * spells it. Returns whether [name] was here to replace.
 */
fun MutableList<ClipName>.replaceName(name: ClipName, canonical: String): Boolean {
    val position = indexOf(name)
    if (position < 0) return false
    val key = TrickVocabulary.normalized(canonical)
    removeAll { it != name && TrickVocabulary.normalized(it.name) == key }
    val slot = indexOf(name).takeIf { it >= 0 } ?: position
    this[slot] = ClipName(canonical, LabelOrigin.vocabulary)
    return true
}
