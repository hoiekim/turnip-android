package com.hoiekim.turnip.trickdetection

import com.hoiekim.turnip.foundation.TimeInterval
import kotlinx.serialization.Serializable

// Stubs for the profile part (docs/PORTING.md §7): deleted at merge, replaced by the real port.

@Serializable
data class TrickWindow(val startTime: TimeInterval, val endTime: TimeInterval)

data class NormalizedRect(val minX: Float, val maxX: Float, val minY: Float, val maxY: Float)

data class ClipSpec(val window: TrickWindow)
