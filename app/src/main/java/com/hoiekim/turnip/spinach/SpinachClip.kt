package com.hoiekim.turnip.spinach

import com.hoiekim.turnip.foundation.CGSize
import com.hoiekim.turnip.foundation.TimeInterval
import com.hoiekim.turnip.home.ResolutionProgress
import com.hoiekim.turnip.media.AVURLAsset
import com.hoiekim.turnip.trickdetection.TrickWindow
import java.util.UUID
import kotlin.math.max
import kotlin.math.min

/**
 * One resolved source video handed from the Gallery into the Spinach patch editor.
 */
data class SpinachSourceClip(
    val id: UUID = UUID.randomUUID(),
    val assetIdentifier: String,
    val asset: AVURLAsset,
    val sourceDuration: TimeInterval,
    val displaySize: CGSize,
    val hasAudio: Boolean,
)

/**
 * An active Spinach editing session launched from the Gallery with two or more resolved videos.
 */
data class SpinachSession(
    val id: UUID = UUID.randomUUID(),
    val sources: List<SpinachSourceClip>,
)

/**
 * Progress reported while preparing multiple selected gallery videos for a Spinach session.
 */
data class SpinachResolutionProgress(
    val currentIndex: Int,
    val totalCount: Int,
    val phase: ResolutionProgress? = null,
) {
    val statusTitle: String
        get() = when (phase) {
            is ResolutionProgress.Downloading -> "Downloading clip ${currentIndex + 1} of $totalCount…"
            ResolutionProgress.Exporting, null -> "Preparing clip ${currentIndex + 1} of $totalCount…"
        }

    val downloadProgress: Double?
        get() = (phase as? ResolutionProgress.Downloading)?.value
}

/**
 * Which clip range the Spinach trim bar currently controls.
 */
enum class SpinachRangeScope {
    /** Adjusts only the currently selected clip's start and end range. */
    single,

    /** Adjusts one shared absolute start/end window applied to every clip, clamped to each clip's length. */
    all,
}

/**
 * Pure, Media3-free representation of one clip inside the Spinach sequence, with its editable
 * `[startTime, endTime]` trim window.
 */
data class SpinachClip(
    val id: UUID = UUID.randomUUID(),
    val assetIdentifier: String,
    val sourceDuration: TimeInterval,
    val window: TrickWindow = TrickWindow(0.0, sourceDuration),
    val displaySize: CGSize = CGSize(1080.0, 1920.0),
    val hasAudio: Boolean = true,
) {
    /** Effective minimum trimmed duration for this clip, never exceeding [sourceDuration]. */
    val effectiveMinimumDuration: TimeInterval
        get() = min(minimumDuration, safeDuration)

    /** Trimmed duration contributed to the stitched output. */
    val trimmedDuration: TimeInterval
        get() = max(0.0, window.endTime - window.startTime)

    private val safeDuration: TimeInterval
        get() = if (sourceDuration.isFinite() && sourceDuration > 0.0) sourceDuration else minimumDuration

    /** Clamps a new start time while holding [window].endTime fixed. */
    fun trimmingStart(newStart: TimeInterval): TrickWindow {
        val safeStart = if (newStart.isFinite()) newStart else 0.0
        val maxStart = max(0.0, window.endTime - effectiveMinimumDuration)
        return TrickWindow(
            startTime = min(max(safeStart, 0.0), maxStart),
            endTime = window.endTime,
        )
    }

    /** Clamps a new end time while holding [window].startTime fixed. */
    fun trimmingEnd(newEnd: TimeInterval): TrickWindow {
        val safeEnd = if (newEnd.isFinite()) newEnd else safeDuration
        val minEnd = min(safeDuration, window.startTime + effectiveMinimumDuration)
        return TrickWindow(
            startTime = window.startTime,
            endTime = min(max(safeEnd, minEnd), safeDuration),
        )
    }

    companion object {
        /** Shortest allowed trimmed range for a clip (unless the source video itself is shorter). */
        const val minimumDuration: TimeInterval = 0.2

        /** Creates a [SpinachClip] with its initial duration and optional window safely clamped. */
        fun create(
            id: UUID = UUID.randomUUID(),
            assetIdentifier: String,
            sourceDuration: TimeInterval,
            window: TrickWindow? = null,
            displaySize: CGSize = CGSize(1080.0, 1920.0),
            hasAudio: Boolean = true,
        ): SpinachClip {
            val safeDuration = if (sourceDuration.isFinite() && sourceDuration > 0.0) {
                sourceDuration
            } else {
                minimumDuration
            }
            val clamped = if (window != null) {
                clampedWindow(window.startTime, window.endTime, safeDuration)
            } else {
                TrickWindow(0.0, safeDuration)
            }
            return SpinachClip(
                id = id,
                assetIdentifier = assetIdentifier,
                sourceDuration = safeDuration,
                window = clamped,
                displaySize = displaySize,
                hasAudio = hasAudio,
            )
        }

        /**
         * Clamps an arbitrary requested `[requestedStart, requestedEnd]` window into `[0, duration]` while
         * guaranteeing at least `min(minimumDuration, duration)` length.
         */
        fun clampedWindow(
            requestedStart: TimeInterval,
            requestedEnd: TimeInterval,
            duration: TimeInterval,
            minimumDuration: TimeInterval = SpinachClip.minimumDuration,
        ): TrickWindow {
            val safeDuration = if (duration.isFinite() && duration > 0.0) duration else 0.0
            if (safeDuration <= 0.0) return TrickWindow(0.0, 0.0)
            val minLength = min(max(0.0, minimumDuration), safeDuration)
            val finiteEnd = if (requestedEnd.isFinite()) requestedEnd else safeDuration
            val finiteStart = if (requestedStart.isFinite()) requestedStart else 0.0
            val clampedEnd = min(max(finiteEnd, minLength), safeDuration)
            val maxStart = max(0.0, clampedEnd - minLength)
            val clampedStart = min(max(finiteStart, 0.0), maxStart)
            return TrickWindow(clampedStart, clampedEnd)
        }

        /** Cumulative start offset of each clip in the sequential stitched montage. */
        fun segmentOffsets(clips: List<SpinachClip>): List<TimeInterval> {
            var cursor = 0.0
            return clips.map { clip ->
                val start = cursor
                cursor += clip.trimmedDuration
                start
            }
        }

        /** Total duration of the stitched montage across all clips. */
        fun totalDuration(clips: List<SpinachClip>): TimeInterval = clips.sumOf { it.trimmedDuration }

        /** Longest source duration among [clips], used as the master timeline upper bound in All Clips mode. */
        fun maxSourceDuration(clips: List<SpinachClip>): TimeInterval =
            clips.maxOfOrNull { it.sourceDuration } ?: 0.0

        /** Shortest source duration among [clips], used to tell whether the shared window clamps shorter clips. */
        fun minSourceDuration(clips: List<SpinachClip>): TimeInterval =
            clips.minOfOrNull { it.sourceDuration } ?: 0.0

        /** Maps a playback timestamp in the stitched composition back to clip index and source timestamp. */
        fun sourcePosition(
            compositionTime: TimeInterval,
            clips: List<SpinachClip>,
        ): Pair<Int, TimeInterval>? {
            if (clips.isEmpty()) return null
            val clampedTime = max(0.0, if (compositionTime.isFinite()) compositionTime else 0.0)
            var cursor = 0.0
            for (index in clips.indices) {
                val clip = clips[index]
                val nextCursor = cursor + clip.trimmedDuration
                if (clampedTime < nextCursor || index == clips.lastIndex) {
                    val localOffset = min(max(0.0, clampedTime - cursor), clip.trimmedDuration)
                    return index to (clip.window.startTime + localOffset)
                }
                cursor = nextCursor
            }
            return null
        }
    }
}
