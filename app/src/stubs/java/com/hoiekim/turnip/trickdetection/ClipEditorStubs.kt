package com.hoiekim.turnip.trickdetection

import com.hoiekim.turnip.foundation.CGPoint
import com.hoiekim.turnip.foundation.CGRect
import com.hoiekim.turnip.foundation.CGSize
import com.hoiekim.turnip.foundation.CMTime
import com.hoiekim.turnip.foundation.TimeInterval
import com.hoiekim.turnip.pose.PoseFrameResult

// Stubs for the clip editor port (docs/PORTING.md §7): the trick-detection declarations it uses, mirrored from
// the Swift sources. Constructor defaults and static constants are the Swift declarations' own; every computed
// member is TODO. Deleted when trickdetection's real port is merged.

/** `TrickWindowDetector.swift`'s `TrickWindow`. */
data class TrickWindow(val startTime: TimeInterval, val endTime: TimeInterval)

/** `CropRectCalculator.swift`'s `NormalizedRect`. */
data class NormalizedRect(val minX: Float, val maxX: Float, val minY: Float, val maxY: Float) {
    val width: Float get() = TODO("stub")
    val height: Float get() = TODO("stub")

    fun denormalized(pixelSize: CGSize): CGRect = TODO("stub")
}

/** `CropRectCalculator.swift`'s `CropMargin`. */
data class CropMargin(val sides: Float, val topWeight: Float) {
    val liftFraction: Float get() = TODO("stub")

    companion object {
        val tight = CropMargin(sides = 0f, topWeight = 1f)
        val follow = CropMargin(sides = 0.4f, topWeight = 2f)
    }
}

/** `CropRectCalculator.swift`'s `CropRectCalculator`. */
data class CropRectCalculator(
    val targetAspectRatio: Float = 9.0f / 16.0f,
    val paddingFraction: Float = 0.1f,
    val minimumExtentFraction: Float = 0.05f,
    val margin: CropMargin = CropMargin.tight,
) {
    fun with(targetAspectRatio: Float): CropRectCalculator = TODO("stub")

    fun with(margin: CropMargin): CropRectCalculator = TODO("stub")

    fun cropRect(frames: List<PoseFrameResult>, renderedPixelSize: CGSize): NormalizedRect? = TODO("stub")

    @JvmName("cropRectAround")
    fun cropRect(points: List<CGPoint>, renderedPixelSize: CGSize, slidIntoFrame: Boolean = true): NormalizedRect? =
        TODO("stub")

    companion object {
        fun locatedPoints(frames: List<PoseFrameResult>): List<CGPoint> = TODO("stub")
    }
}

/** `CropPathCalculator.swift`'s `CropKeyframe`. */
data class CropKeyframe(val time: TimeInterval, val rect: NormalizedRect)

/** `CropPathCalculator.swift`'s `CropPathAthlete`. */
data class CropPathAthlete(val time: TimeInterval, val joints: NormalizedRect, val room: NormalizedRect)

/** `CropPathCalculator.swift`'s `CropPath`. */
data class CropPath(val keyframes: List<CropKeyframe>)

/** `CropPathCalculator.swift`'s `CropPathCalculator`. */
data class CropPathCalculator(
    val rectCalculator: CropRectCalculator = CropRectCalculator(),
    val smoothingSeconds: TimeInterval = 0.4,
    val stillnessFraction: Float = 0.1f,
    val despikeSamples: Int = 5,
) {
    fun athletes(frames: List<PoseFrameResult>, renderedPixelSize: CGSize): List<CropPathAthlete?> = TODO("stub")

    fun cropPath(frames: List<PoseFrameResult>, renderedPixelSize: CGSize): CropPath? = TODO("stub")
}

/** `PersonTracker.swift`'s `PersonTracker`. */
data class PersonTracker(
    val minimumOverlap: Double = 0.15,
    val reachBase: Double = 0.5,
    val reachPerSecond: Double = 3.0,
    val maximumGap: TimeInterval = 1.0,
) {
    companion object {
        fun distanceInBodySizes(first: NormalizedRect, second: NormalizedRect, pixelSize: CGSize): Double =
            TODO("stub")
    }
}

/** `ClipDurationFormatter.swift`'s `ClipDurationFormatter`. */
object ClipDurationFormatter {
    fun string(duration: TimeInterval): String = TODO("stub")
}

/** `ClipExporter.swift`'s `ClipExportTransform`: only the static member the clip editor's tests call. */
class ClipExportTransform {
    companion object {
        fun sampleTimes(
            span: ClosedFloatingPointRange<Double>,
            moving: ClosedFloatingPointRange<Double>?,
            frameDuration: CMTime,
        ): List<CMTime> = TODO("stub")
    }
}
