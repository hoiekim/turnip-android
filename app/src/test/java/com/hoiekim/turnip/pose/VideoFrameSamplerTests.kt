package com.hoiekim.turnip.pose

import com.hoiekim.turnip.foundation.CMTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

/**
 * The sampler's pure parts. The cases that decode a real file (every third frame off the main thread, timestamps,
 * targeted sampling, the track rotation, cancellation, an audio-only file) need a codec and live in the androidTest
 * `VideoFrameSamplerTests`.
 */
class VideoFrameSamplerTests {
    @Test
    fun testWantedTimesSplitIntoSpansAtLongGaps() {
        assertEquals(
            listOf(listOf(0.1, 0.5), listOf(1.6, 1.7), listOf(5.0)),
            VideoFrameSampler.spans(times = listOf(0.1, 0.5, 1.6, 1.7, 5.0), gap = 1.0),
        )
        assertEquals(emptyList<List<Double>>(), VideoFrameSampler.spans(times = emptyList(), gap = 1.0))
    }

    @Test
    fun testCompositionFrameDurationFallsBackAndThrows() {
        // A usable minFrameDuration wins outright.
        assertEquals(
            CMTime(1, 30),
            VideoFrameSampler.compositionFrameDuration(minFrameDuration = CMTime(1, 30), nominalFrameRate = 0f),
        )
        // Otherwise the nominal rate sets the grid.
        assertEquals(
            CMTime(1, 30),
            VideoFrameSampler.compositionFrameDuration(minFrameDuration = CMTime.invalid, nominalFrameRate = 29.97f),
        )

        // Neither usable: no writer fixture can produce this pair — a muxer-written track always carries a frame
        // duration — so this goes straight at the pure seam.
        val error = assertThrows(PoseError::class.java) {
            VideoFrameSampler.compositionFrameDuration(minFrameDuration = CMTime.invalid, nominalFrameRate = 0f)
        }
        assertEquals(PoseError.VideoLoadFailed(underlying = null), error)

        // An out-of-range rate must throw rather than wrap: 3e9 fps does not fit the Int timescale.
        val outOfRange = assertThrows(PoseError::class.java) {
            VideoFrameSampler.compositionFrameDuration(minFrameDuration = CMTime.invalid, nominalFrameRate = 3e9f)
        }
        assertEquals(PoseError.VideoLoadFailed(underlying = null), outOfRange)
    }

    // Sample stride

    @Test
    fun testStrideSamplesRoughlyTenPerSecondRegardlessOfFrameRate() {
        // ~10 samples/sec of footage regardless of source fps (docs/DESIGN.md "Performance targets"); a fixed stride
        // of 3 only matches the design doc at 30 fps.
        assertEquals(2, VideoFrameSampler.stride(nominalFrameRate = 24f))
        assertEquals(3, VideoFrameSampler.stride(nominalFrameRate = 30f))
        assertEquals(6, VideoFrameSampler.stride(nominalFrameRate = 60f))
        // High-rate recording modes (120/240 fps slo-mo): the stride scales up so the ~10 samples/sec rate holds
        // there too.
        assertEquals(12, VideoFrameSampler.stride(nominalFrameRate = 120f))
        assertEquals(24, VideoFrameSampler.stride(nominalFrameRate = 240f))
        // Non-integral real-world rates discriminate the intended rounding from a truncation mutation
        // (`(fps / 10).toInt()`): truncation agrees with every case above but gives 2/2/1/5 here, while rounding
        // gives 3/3/2/6.
        assertEquals(3, VideoFrameSampler.stride(nominalFrameRate = 29.97f))
        assertEquals(3, VideoFrameSampler.stride(nominalFrameRate = 25f))
        assertEquals(2, VideoFrameSampler.stride(nominalFrameRate = 15f))
        assertEquals(6, VideoFrameSampler.stride(nominalFrameRate = 59.94f))
    }

    @Test
    fun testStrideFallsBackWhenTheTrackDeclaresNoFrameRate() {
        // nominalFrameRate is 0 when the container doesn't declare one — assume 30 fps (stride 3) rather than
        // sampling every frame or dividing by zero.
        assertEquals(3, VideoFrameSampler.stride(nominalFrameRate = 0f))
    }

    /**
     * The no-declared-rate fallback assumes a 30 fps source, but must still honor an explicit `sampleRate` rather
     * than hardcoding the default-rate answer — otherwise a VFR/re-encoded track (the case that hits this path) would
     * ignore the configured granularity.
     */
    @Test
    fun testStrideFallbackHonorsAnExplicitSampleRate() {
        assertEquals(1, VideoFrameSampler.stride(nominalFrameRate = 0f, sampleRate = 30))
        assertEquals(2, VideoFrameSampler.stride(nominalFrameRate = 0f, sampleRate = 15))
        assertEquals(30, VideoFrameSampler.stride(nominalFrameRate = 0f, sampleRate = 1))
    }

    /**
     * The settings screen's granularity control overrides `targetSamplesPerSecond` per instance; `stride` takes the
     * same override directly so both agree without a sampler instance in hand.
     */
    @Test
    fun testStrideHonorsAnExplicitSampleRateInsteadOfTheDefault() {
        assertEquals(1, VideoFrameSampler.stride(nominalFrameRate = 30f, sampleRate = 30))
        assertEquals(30, VideoFrameSampler.stride(nominalFrameRate = 30f, sampleRate = 1))
        assertEquals(8, VideoFrameSampler.stride(nominalFrameRate = 240f, sampleRate = 30))
    }

    @Test
    fun testInstanceSampleRateDefaultsToTargetSamplesPerSecond() {
        assertEquals(VideoFrameSampler.targetSamplesPerSecond, VideoFrameSampler().sampleRate)
        assertEquals(24, VideoFrameSampler(sampleRate = 24).sampleRate)
    }
}
