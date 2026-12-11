package com.hoiekim.turnip.processing

import com.hoiekim.turnip.trickdetection.NormalizedRect
import com.hoiekim.turnip.trickdetection.TrickWindow

// Stubs for the trickdetection part (docs/PORTING.md §7): the members it uses of Turnip/Processing/
// ProcessingPipeline.swift's `ProcessedClip`, mirrored by PORTING.md's naming rules. Deleted when the processing
// port merges.

data class ProcessedClip(
    val window: TrickWindow,
    val cropRect: NormalizedRect,
)
