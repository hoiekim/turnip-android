package com.hoiekim.turnip.trickdetection

import com.hoiekim.turnip.foundation.*

// Stubs for the trickmodel part (docs/PORTING.md §7): TrickDetection/TrickWindowDetector.swift, CropRectCalculator.swift.

data class TrickWindow(val startTime: TimeInterval, val endTime: TimeInterval)

data class NormalizedRect(val minX: Float, val maxX: Float, val minY: Float, val maxY: Float)
