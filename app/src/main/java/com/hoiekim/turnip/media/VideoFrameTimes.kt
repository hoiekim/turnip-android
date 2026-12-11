package com.hoiekim.turnip.media

import android.media.MediaExtractor
import com.hoiekim.turnip.foundation.CMTime
import com.hoiekim.turnip.foundation.TimeInterval
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max

/**
 * When a video track's frames are shown: the presentation times of its samples over a range of source time. A
 * preview that moves in step with the picture has to change exactly when the picture does, and a
 * variable-frame-rate take doesn't put its frames on a nominal grid.
 *
 * Reads the samples' timing without decoding them (`MediaExtractor`'s sample times), so a few seconds of 60 fps video
 * costs a few hundred small reads.
 */
data class VideoFrameTimes(
    /** The range the times were read over. */
    val range: ClosedFloatingPointRange<TimeInterval>,
    /** Ascending. */
    val times: List<TimeInterval>,
) {
    /**
     * The frames shown from `span.start` through `span.endInclusive`, and the first one after it — the frame on which
     * whatever ends with the span is first seen. `null` when the span isn't inside the range read.
     */
    fun frames(span: ClosedFloatingPointRange<TimeInterval>): List<TimeInterval>? {
        if (!(span.start >= range.start && span.endInclusive <= range.endInclusive)) return null
        val firstAfter = times.indexOfFirst { it > span.endInclusive }
        if (firstAfter < 0) return times.filter { it >= span.start }
        return times.subList(0, firstAfter).filter { it >= span.start } + times[firstAfter]
    }

    companion object {
        /**
         * `null` when the asset has no video track or can't be read. A sample counts when it is shown at any moment
         * of the range — the one in force as it opens included — as a reader over that time range delivers them.
         */
        suspend fun load(asset: AVAsset, range: ClosedFloatingPointRange<TimeInterval>): VideoFrameTimes? {
            val track = try {
                asset.loadVideoTrack()
            } catch (_: Exception) {
                null
            } ?: return null
            return withContext(Dispatchers.IO) {
                val start = CMTime.of(max(range.start, 0.0), 600).microseconds
                val end = CMTime.of(range.endInclusive, 600).microseconds
                val extractor = try {
                    asset.makeExtractor()
                } catch (_: Exception) {
                    return@withContext null
                }
                try {
                    extractor.selectTrack(track.trackIndex)
                    extractor.seekTo(start, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
                    // Presentation order differs from file order where frames are reordered, so read on past the end
                    // until the reordering can't bring an earlier frame back, then sort.
                    val read = mutableListOf<Long>()
                    while (true) {
                        val time = extractor.sampleTime
                        if (time < 0 || time > end + REORDER_MARGIN_US) break
                        if (extractor.sampleSize > 0) read += time
                        if (!extractor.advance()) break
                    }
                    read.sort()
                    val shown = read.filterIndexed { index, time ->
                        val next = read.getOrNull(index + 1)
                        time < end && (next == null || next > start)
                    }
                    VideoFrameTimes(range = range, times = shown.map { it / MICROSECONDS_PER_SECOND })
                } catch (_: Exception) {
                    null
                } finally {
                    extractor.release()
                }
            }
        }

        /** [frames] on a regular grid of [frameRate], for before the real times are read. */
        fun nominalFrames(span: ClosedFloatingPointRange<TimeInterval>, frameRate: Double): List<TimeInterval> {
            if (!(frameRate > 0)) return emptyList()
            val first = ceil(span.start * frameRate).toInt()
            val last = floor(span.endInclusive * frameRate).toInt() + 1
            if (first > last) return emptyList()
            return (first..last).map { it.toDouble() / frameRate }
        }

        private const val MICROSECONDS_PER_SECOND = 1_000_000.0
        private const val REORDER_MARGIN_US = 500_000L
    }
}
