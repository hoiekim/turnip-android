package com.hoiekim.turnip.trickdetection

import com.hoiekim.turnip.foundation.CGSize
import com.hoiekim.turnip.foundation.TimeInterval
import com.hoiekim.turnip.pose.*
import com.hoiekim.turnip.processing.*
import kotlinx.serialization.Serializable

// Stubs for the processing part (docs/PORTING.md §7): only the members it uses, mirroring
// Turnip/TrickDetection/*.swift. Everything with logic is TODO("stub").

/** Turnip/TrickDetection/TrickWindowDetector.swift */
data class TrickWindow(val startTime: TimeInterval, val endTime: TimeInterval) {
    fun clamped(duration: TimeInterval): TrickWindow? = TODO("stub")
}

/** Turnip/TrickDetection/TrickWindowDetector.swift */
data class DetectedWindow(val window: TrickWindow, val confidence: Float)

/** Turnip/TrickDetection/TrickWindowDetector.swift */
class TrickWindowDetector {
    fun detect(samples: List<MotionSample>): List<DetectedWindow> = TODO("stub")
}

/** Turnip/TrickDetection/CropRectCalculator.swift */
data class NormalizedRect(val minX: Float, val maxX: Float, val minY: Float, val maxY: Float)

/** Turnip/TrickDetection/CropRectCalculator.swift */
class CropRectCalculator {
    fun cropRect(frames: List<PoseFrameResult>, renderedPixelSize: CGSize): NormalizedRect? = TODO("stub")
}

/** Turnip/TrickDetection/MotionSignalBuilder.swift */
class MotionSample private constructor()

/** Turnip/TrickDetection/MotionSignalBuilder.swift */
object MotionSignalBuilder {
    fun buildSignal(frames: List<PoseFrameResult>, renderedPixelSize: CGSize): List<MotionSample> = TODO("stub")
}

/** Turnip/TrickDetection/MotionSignalBuilder.swift */
class StreamingMotionSignal(renderedPixelSize: CGSize) {
    fun consume(frame: PoseFrameResult): Unit = TODO("stub")

    fun finish(): List<MotionSample> = TODO("stub")
}

/** Turnip/TrickDetection/PersonTracker.swift */
class PersonTracker {
    fun tracks(frames: Sequence<MultiPoseFrame>, renderedPixelSize: CGSize): List<PoseTrack> = TODO("stub")
}

// Test helpers the detection evaluation uses (TurnipTests/TrickDetectionScore.swift). They port beside the trick
// detection tests; stubbed here until then.

/** TurnipTests/TrickDetectionScore.swift. Serializable, as the Swift one is `Decodable`: `labels.json` holds them. */
@Serializable
class LabelledTrick private constructor()

/** TurnipTests/TrickDetectionScore.swift */
class TrickDetectionScore(clips: List<ProcessedClip>, tricks: List<LabelledTrick>) {
    val summary: String get() = TODO("stub")
}

/** TurnipTests/TrickDetectionScore.swift */
class TrickDetectionTally {
    fun add(score: TrickDetectionScore): Unit = TODO("stub")

    val summary: String get() = TODO("stub")
}
