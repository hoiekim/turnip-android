package com.hoiekim.turnip.trickdetection

import com.hoiekim.turnip.clipeditor.CropAdjustment
import com.hoiekim.turnip.clipeditor.FollowCrop
import com.hoiekim.turnip.foundation.CGAffineTransform
import com.hoiekim.turnip.foundation.CGSize
import com.hoiekim.turnip.foundation.CMTime
import com.hoiekim.turnip.foundation.CMTimeRange
import com.hoiekim.turnip.foundation.TimeInterval
import kotlinx.serialization.Serializable
import java.io.File
import java.net.URI
import java.time.Instant

// Stubs for the cliplist part (docs/PORTING.md §7): deleted at merge, replaced by the real port.

@Serializable
data class TrickWindow(val startTime: TimeInterval, val endTime: TimeInterval)

@Serializable
data class NormalizedRect(val minX: Float, val maxX: Float, val minY: Float, val maxY: Float)

object ClipDurationFormatter {
    fun string(duration: TimeInterval): String = TODO("stub")

    fun accessibilityString(duration: TimeInterval): String = TODO("stub")
}

data class ClipSpec(val window: TrickWindow, val cropRect: NormalizedRect, val followCrop: FollowCrop? = null)

data class ExportedClip(val fileURL: File)

class ClipExporter {
    suspend fun export(
        spec: ClipSpec,
        asset: URI,
        directory: File,
        fileName: String? = null,
        progress: ((Double) -> Unit)? = null,
    ): ExportedClip = TODO("stub")
}

data class ClipTransformRamp(val timeRange: CMTimeRange, val start: CGAffineTransform, val end: CGAffineTransform)

data class ClipExportTransform(
    val renderSize: CGSize,
    val layerTransform: CGAffineTransform,
    val ramps: List<ClipTransformRamp> = emptyList(),
) {
    companion object {
        fun make(
            cropRect: NormalizedRect,
            naturalSize: CGSize,
            preferredTransform: CGAffineTransform,
            cropAdjustment: CropAdjustment = CropAdjustment.identity,
        ): ClipExportTransform? = TODO("stub")

        fun make(
            followCrop: FollowCrop,
            cropRect: NormalizedRect,
            span: ClosedFloatingPointRange<TimeInterval>,
            frameDuration: CMTime,
            naturalSize: CGSize,
            preferredTransform: CGAffineTransform,
        ): ClipExportTransform? = TODO("stub")
    }
}

sealed class ClipPhotosSaveError(message: String) : Exception(message) {
    data class MissingInputFile(val value: File) : ClipPhotosSaveError("stub")
}

class ClipPhotosSaver {
    suspend fun saveVideo(fileURL: File, albumTitle: String? = null, creationDate: Instant? = null): String =
        TODO("stub")
}

data class MotionSample(val startTime: TimeInterval, val endTime: TimeInterval, val speed: Float?)

data class DetectedWindow(val window: TrickWindow, val confidence: Float)

class TrickWindowDetector {
    val minimumSpeed: Float get() = TODO("stub")

    fun detectWindows(samples: List<MotionSample>): List<TrickWindow> = TODO("stub")

    fun detect(samples: List<MotionSample>): List<DetectedWindow> = TODO("stub")

    fun confidence(peakSpeed: Float): Float = TODO("stub")
}
