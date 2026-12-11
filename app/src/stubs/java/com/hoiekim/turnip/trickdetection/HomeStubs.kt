package com.hoiekim.turnip.trickdetection

import com.hoiekim.turnip.foundation.TimeInterval

// Stubs for the home part (docs/PORTING.md §7): replaced by the real port of Turnip/TrickDetection.

data class TrickWindow(val startTime: TimeInterval, val endTime: TimeInterval)

data class NormalizedRect(val minX: Float, val maxX: Float, val minY: Float, val maxY: Float)
