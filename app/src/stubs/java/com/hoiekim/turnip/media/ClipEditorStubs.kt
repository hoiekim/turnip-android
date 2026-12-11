package com.hoiekim.turnip.media

import com.hoiekim.turnip.foundation.CGAffineTransform
import com.hoiekim.turnip.foundation.CGRect
import com.hoiekim.turnip.foundation.CGSize
import com.hoiekim.turnip.foundation.TimeInterval
import com.hoiekim.turnip.trickdetection.NormalizedRect
import com.hoiekim.turnip.trickdetection.TrickWindow

// Stubs for the clip editor port (docs/PORTING.md §7): the media declarations it uses, mirrored from the Swift
// sources, with TODO bodies. An `AVAsset` is the video's URI as a string (a `content://` or `file://` URI, as
// `MediaAsset.contentUri`). Deleted when media's real port is merged.

/** `VideoTrackGeometry.swift`'s `VideoTrackGeometry`. */
data class VideoTrackGeometry(val naturalSize: CGSize, val preferredTransform: CGAffineTransform) {
    val displayedSize: CGSize get() = TODO("stub")

    fun displayedCropRect(cropRect: NormalizedRect): CGRect? = TODO("stub")
}

/** `VideoFrameTimes.swift`'s `VideoFrameTimes`. */
data class VideoFrameTimes(val range: ClosedFloatingPointRange<Double>, val times: List<TimeInterval>) {
    fun frames(span: ClosedFloatingPointRange<Double>): List<TimeInterval>? = TODO("stub")

    companion object {
        suspend fun load(asset: String, range: ClosedFloatingPointRange<Double>): VideoFrameTimes? = TODO("stub")

        fun nominalFrames(span: ClosedFloatingPointRange<Double>, frameRate: Double): List<TimeInterval> =
            TODO("stub")
    }
}

/** `RollTrack.swift`'s `RollTrack`. */
object RollTrack {
    suspend fun tilts(asset: String, window: TrickWindow): List<Double>? = TODO("stub")
}

/** `VideoAutoplayPolicy.swift`'s `mayAutoplayVideoLoops`. */
fun mayAutoplayVideoLoops(isVideoAutoplayEnabled: Boolean, isReduceMotionEnabled: Boolean): Boolean = TODO("stub")
