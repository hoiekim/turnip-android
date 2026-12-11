package com.hoiekim.turnip.pose

import com.hoiekim.turnip.foundation.CGSize
import com.hoiekim.turnip.foundation.CMTime
import com.hoiekim.turnip.foundation.CMTimeRange
import com.hoiekim.turnip.foundation.TimeInterval
import com.hoiekim.turnip.media.AVAssetTrack
import com.hoiekim.turnip.media.AVURLAsset
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.IOException
import kotlin.math.max

/**
 * One decoded frame handed to `VideoFrameSampler.sampleFrames`' handler.
 *
 * The sampler's loop awaits each handler invocation before decoding the next frame, and [pixelBuffer] is a copy of
 * the decoder's output, so the handler may keep it.
 */
data class SampledFrame(
    val frameIndex: Int,
    val timestamp: TimeInterval,
    /**
     * The frame, upright (display orientation) and [renderSize] in size. In the decoder's own family of formats
     * (planar YCbCr 4:2:0 for camera footage) rather than converted to BGRA: its one consumer,
     * `MoveNetMultiPoseModel.runInference`, renders it through `PixelRenderer`, which reads any [PixelFormat].
     */
    val pixelBuffer: PixelBuffer,
    /**
     * The grid the frame was rendered onto, in display orientation. The sampler applies the track's rotation, so on a
     * portrait phone clip this is the transpose of the track's `naturalSize`. Keypoints measured against the pixel
     * buffer live in this space; mapping them back to source-frame coordinates needs this size plus the track's
     * `preferredTransform`.
     */
    val renderSize: CGSize,
)

/**
 * Decodes video frames via `MediaExtractor` + `MediaCodec` (not `MediaMetadataRetriever`, which reseeks per frame
 * and is both slower and less frame-accurate during fast motion), keeping ~[sampleRate] frames per second of footage
 * per docs/DESIGN.md's pipeline step 2.
 *
 * Every frame is uprighted by the track's rotation (`VideoTrackGeometry`), the iOS composition's render through the
 * `preferredTransform`. One frame is emitted per source sample, so `frameIndex` counts source samples in
 * presentation order. Unlike the iOS composition, which reports each frame at the first position of its output grid
 * at or after the sample's own time (`compositionFrameDuration`), Android has no composition grid: `timestamp` is
 * the sample's own presentation time, which is what that grid approximates — so the "up to one frame duration late"
 * a consumer dividing displacement by Δt has to tolerate on iOS is zero here.
 *
 * A value with no mutable state, so `ProcessingPipeline` can carry it into its off-main run.
 */
data class VideoFrameSampler(
    /** Samples per second of footage this instance targets, independent of the source frame rate. */
    val sampleRate: Int = targetSamplesPerSecond,
) {
    /**
     * Decodes [asset] and invokes [handler] once per kept frame, sequentially, off the main thread: the loop runs on
     * [Dispatchers.IO], whatever dispatcher the caller is on, and calls the handler there — a caller on the main
     * thread hops back to it explicitly for any UI-bound writes, so per-frame inference never runs on the UI thread.
     *
     * Takes the [AVURLAsset] itself, not a path: for gallery videos its content URI is what carries read access to
     * the file. `SelectedVideo` hands it straight through.
     *
     * Cancelling the calling coroutine stops the decode before the next frame: decoding a multi-minute clip
     * outlives the screen that asked for it unless the loop itself gives up.
     */
    suspend fun sampleFrames(asset: AVURLAsset, handler: suspend (SampledFrame) -> Unit) {
        withContext(Dispatchers.IO) {
            val source = CompositionSource.make(asset)

            // Sample ~`sampleRate` frames/sec of footage regardless of source fps: a fixed stride of 3 matches the
            // shipped default (10/sec) only at 30 fps, and at 240 fps slo-mo it would run 8x the intended
            // inferences per second of footage.
            val sampleStride = stride(nominalFrameRate = source.nominalFrameRate, sampleRate = sampleRate)

            val reader = source.startReading()
            try {
                var frameIndex = 0
                while (true) {
                    val sample = reader.nextFrame() ?: break
                    currentCoroutineContext().ensureActive()
                    val index = frameIndex
                    frameIndex += 1
                    if (index % sampleStride != 0) continue
                    val pixelBuffer = sample.uprightPixelBuffer() ?: continue
                    val timestamp = sample.presentationTimeUs / MICROSECONDS_PER_SECOND
                    handler(
                        SampledFrame(
                            frameIndex = index,
                            timestamp = timestamp,
                            pixelBuffer = pixelBuffer,
                            renderSize = source.renderSize,
                        ),
                    )
                }
                reader.error?.let { throw PoseError.VideoLoadFailed(it) }
            } finally {
                reader.cancelReading()
            }
        }
    }

    /**
     * Decodes only around [times] (file seconds, ascending) and invokes [handler] once per wanted time with the first
     * frame at or after it; a frame that is first for several, as when the capture is slower than the sample rate, is
     * handed over once. A time at or past the end of the asset has no frame and is skipped. Processing's backfill
     * (`PoseBackfill`) reads the gaps in a take's live pose frames with this instead of decoding the whole take.
     *
     * `frameIndex` is the frame's position on the track's frame grid ([compositionFrameDuration]), since a reader
     * started mid-file never sees the frames before it. Times within [spanJoinGap] of each other share one reader: a
     * reader started mid-file decodes forward from the sync frame before its start, so one reader per time would pay
     * that for every sample of a stretch sampled at the halved thermal rate, which is a gap every 0.2 s.
     */
    suspend fun sampleFrames(asset: AVURLAsset, times: List<TimeInterval>, handler: suspend (SampledFrame) -> Unit) {
        withContext(Dispatchers.IO) {
            val source = CompositionSource.make(asset)
            val inAsset = times.filter { it >= 0 && it < source.duration.seconds }
            for (span in spans(times = inAsset, gap = spanJoinGap)) {
                val reader = source.startReading(source.readRange(span))
                try {
                    var pending = span
                    while (true) {
                        val wanted = pending.firstOrNull() ?: break
                        val sample = reader.nextFrame() ?: break
                        currentCoroutineContext().ensureActive()
                        val timestamp = sample.presentationTimeUs / MICROSECONDS_PER_SECOND
                        if (timestamp < wanted - wantedTimeTolerance) continue
                        pending = pending.dropWhile { it <= timestamp + wantedTimeTolerance }
                        val pixelBuffer = sample.uprightPixelBuffer() ?: continue
                        handler(
                            SampledFrame(
                                frameIndex = roundedHalfAwayFromZero(timestamp / source.frameDuration.seconds).toInt(),
                                timestamp = timestamp,
                                pixelBuffer = pixelBuffer,
                                renderSize = source.renderSize,
                            ),
                        )
                    }
                    reader.error?.let { throw PoseError.VideoLoadFailed(it) }
                } finally {
                    reader.cancelReading()
                }
            }
        }
    }

    companion object {
        /**
         * The shipped default samples per second of footage, independent of the source frame rate (docs/DESIGN.md
         * "Performance targets"). At 30 fps this is a stride of 3; at the 240 fps slo-mo the design doc recommends as
         * the recording mode, a fixed stride of 3 would run 80 inferences per second of footage — 8x the intended
         * sample rate, for no accuracy benefit. The settings screen's granularity control
         * (`TurnipSettings.analysisGranularity`, 1...30) overrides this per instance via `sampleRate`; this constant
         * stays the default and the fallback for every call site that doesn't read settings (tests, for one).
         */
        const val targetSamplesPerSecond = 10

        /** Wanted times no further apart than this are read by one reader rather than one each. */
        const val spanJoinGap: TimeInterval = 1.0

        /**
         * Slack for a frame whose timestamp rounds to a hair before the time it was wanted for. Far under half a frame
         * at 240 fps, so it never admits the frame before.
         */
        const val wantedTimeTolerance: TimeInterval = 1e-4

        private const val MICROSECONDS_PER_SECOND = 1_000_000.0

        /**
         * Maps a track's nominal frame rate to the decode stride that yields ~[sampleRate] samples per second of
         * footage. A pure function (rather than inline math) so the fps→stride mapping is unit-testable without a
         * video file or an instance.
         */
        fun stride(nominalFrameRate: Float, sampleRate: Int = targetSamplesPerSecond): Int {
            if (!(nominalFrameRate > 0)) {
                // The track doesn't declare a rate (nominalFrameRate == 0): assume a 30 fps baseline instead of
                // sampling every frame or dividing by zero, but still honor `sampleRate` — a hardcoded `3` here would
                // silently ignore the configured granularity for exactly the tracks (VFR, re-encoded) most likely to
                // hit this path.
                return max(1, roundedHalfAwayFromZero(30.0 / sampleRate.toDouble()).toInt())
            }
            return max(1, roundedHalfAwayFromZero(nominalFrameRate.toDouble() / sampleRate.toDouble()).toInt())
        }

        /** [times] (ascending) split wherever two neighbours are more than [gap] apart. */
        fun spans(times: List<TimeInterval>, gap: TimeInterval): List<List<TimeInterval>> {
            val spans = mutableListOf<MutableList<TimeInterval>>()
            for (time in times) {
                val previous = spans.lastOrNull()?.lastOrNull()
                if (previous != null && time - previous <= gap) {
                    spans.last().add(time)
                } else {
                    spans.add(mutableListOf(time))
                }
            }
            return spans
        }

        /**
         * The track's frame grid. [minFrameDuration] is exact and per-track; [nominalFrameRate] is the fallback and is
         * `0` whenever the rate cannot be determined. With neither there is no valid grid, and the load fails with
         * [PoseError.VideoLoadFailed], which the app can surface — on iOS a composition given a non-numeric frame
         * duration kills the process instead, which is why this check exists.
         */
        fun compositionFrameDuration(minFrameDuration: CMTime, nominalFrameRate: Float): CMTime {
            if (minFrameDuration.isNumeric && minFrameDuration.seconds > 0) {
                return minFrameDuration
            }
            val roundedFrameRate = roundedHalfAwayFromZero(nominalFrameRate.toDouble())
            // The timescale is an Int (Core Media's Int32): reject a rate past its range the same way the guard
            // rejects a rate below 1, rather than wrapping.
            if (!(roundedFrameRate >= 1 && roundedFrameRate <= Int.MAX_VALUE)) {
                throw PoseError.VideoLoadFailed(underlying = null)
            }
            return CMTime(1, roundedFrameRate.toInt())
        }

        /** The composition's output grid from the track's own timing values. */
        private suspend fun compositionFrameDuration(track: AVAssetTrack): CMTime =
            compositionFrameDuration(
                minFrameDuration = track.loadMinFrameDuration(),
                nominalFrameRate = track.loadNominalFrameRate(),
            )
    }

    /** What every reader of one call shares: the track, its upright geometry and its timing. */
    private class CompositionSource private constructor(
        val track: AVAssetTrack,
        /** The grid frames are rendered onto, in display orientation. */
        val renderSize: CGSize,
        val nominalFrameRate: Float,
        /** The track's frame grid spacing. */
        val frameDuration: CMTime,
        val duration: CMTime,
    ) {
        /**
         * From one frame before the span's first time, so a frame that rounds to just before it is not cut off, to two
         * frames past its last, enough to reach the first frame at or after it. Clamped to the asset.
         */
        fun readRange(span: List<TimeInterval>): CMTimeRange {
            val timescale = 600_000
            val first = CMTime.of(span.firstOrNull() ?: 0.0, timescale)
            val last = CMTime.of(span.lastOrNull() ?: 0.0, timescale)
            val start = CMTime.maximum(CMTime.zero, first - frameDuration)
            val end = CMTime.minimum(duration, last + frameDuration * 2)
            return CMTimeRange.fromStartEnd(start, end)
        }

        /** A started reader over [timeRange], or the whole track when null. */
        fun startReading(timeRange: CMTimeRange? = null): VideoFrameReader =
            if (timeRange == null) {
                VideoFrameReader.start(track)
            } else {
                VideoFrameReader.start(track, timeRange.start.microseconds, timeRange.end.microseconds)
            }

        companion object {
            suspend fun make(asset: AVURLAsset): CompositionSource {
                try {
                    val track = asset.loadVideoTrack() ?: throw PoseError.VideoLoadFailed(underlying = null)
                    val nominalFrameRate = track.loadNominalFrameRate()
                    // Portrait phone videos are stored as landscape-encoded frames with a 90° rotation, so frames are
                    // turned upright by it before anyone sees them.
                    val renderSize = track.geometry.displayedSize
                    val frameDuration = compositionFrameDuration(track)
                    val duration = asset.loadDuration()
                    return CompositionSource(track, renderSize, nominalFrameRate, frameDuration, duration)
                } catch (e: IOException) {
                    throw PoseError.VideoLoadFailed(e)
                } catch (e: IllegalArgumentException) {
                    throw PoseError.VideoLoadFailed(e)
                }
            }
        }
    }
}
