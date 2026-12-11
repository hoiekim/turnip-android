package com.hoiekim.turnip.trickdetection

import com.hoiekim.turnip.foundation.TimeInterval

// Stubs for the personalization part (docs/PORTING.md §7): only the members it uses, mirroring the Swift
// declarations. Deleted at merge and replaced by the real port; everything with logic is TODO("stub").

/** Turnip/TrickDetection/TrickWindowDetector.swift */
data class TrickWindow(val startTime: TimeInterval, val endTime: TimeInterval)

/** Turnip/TrickDetection/CropRectCalculator.swift */
data class NormalizedRect(val minX: Float, val maxX: Float, val minY: Float, val maxY: Float)

/** Turnip/TrickDetection/ClipExporter.swift (only named, as Clip List's export closure's parameter). */
class ClipSpec private constructor()
