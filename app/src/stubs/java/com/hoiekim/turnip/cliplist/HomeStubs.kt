package com.hoiekim.turnip.cliplist

import com.hoiekim.turnip.trickdetection.NormalizedRect
import com.hoiekim.turnip.trickdetection.TrickWindow
import java.util.UUID

// Stub for the home part (docs/PORTING.md §7): replaced by the real port of Turnip/ClipList/ClipListItem.swift.
data class ClipListItem(val id: UUID = UUID.randomUUID(), val window: TrickWindow, val cropRect: NormalizedRect)
