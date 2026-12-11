package com.hoiekim.turnip.trickdetection

import com.hoiekim.turnip.foundation.CGRect
import com.hoiekim.turnip.foundation.CGSize
import com.hoiekim.turnip.foundation.TimeInterval
import kotlinx.serialization.Serializable

// Stubs for the pose part (docs/PORTING.md §7): TrickDetection's declarations that pose and media use.

/** Stub of `CropRectCalculator.swift`'s `NormalizedRect`. */
@Serializable
data class NormalizedRect(val minX: Float, val maxX: Float, val minY: Float, val maxY: Float) {
    fun denormalized(pixelSize: CGSize): CGRect = TODO("stub")
}

/** Stub of `TrickWindowDetector.swift`'s `TrickWindow`. */
@Serializable
data class TrickWindow(val startTime: TimeInterval, val endTime: TimeInterval)

/** Stub of `MotionSignalBuilder.swift`'s `extension Array where Element == Double { var median }`. */
val List<Double>.median: Double get() = TODO("stub")
