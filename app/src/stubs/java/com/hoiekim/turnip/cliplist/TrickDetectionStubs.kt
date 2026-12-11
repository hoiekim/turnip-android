package com.hoiekim.turnip.cliplist

import com.hoiekim.turnip.trickdetection.NormalizedRect
import com.hoiekim.turnip.trickdetection.TrickWindow

// Stubs for the trickdetection part (docs/PORTING.md §7): the members it uses of Turnip/ClipList/ClipListItem.swift,
// mirrored by PORTING.md's naming rules; every computed member is TODO("stub"). Deleted when the cliplist port
// merges.

data class ClipListItem(
    val window: TrickWindow,
    val cropRect: NormalizedRect,
) {
    val durationLabel: String get() = TODO("stub")
}
