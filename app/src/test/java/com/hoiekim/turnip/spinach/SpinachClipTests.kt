package com.hoiekim.turnip.spinach

import com.hoiekim.turnip.trickdetection.TrickWindow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

class SpinachClipTests {
    @Test
    fun testClampedWindowFitsWithinShorterClip() {
        val clamped = SpinachClip.clampedWindow(
            requestedStart = 0.5,
            requestedEnd = 4.0,
            duration = 2.0,
        )
        assertEquals(0.5, clamped.startTime, 1e-6)
        assertEquals(2.0, clamped.endTime, 1e-6)
    }

    @Test
    fun testClampedWindowPreservesMinimumDurationWhenStartPastClipLength() {
        val clamped = SpinachClip.clampedWindow(
            requestedStart = 3.5,
            requestedEnd = 5.0,
            duration = 2.0,
            minimumDuration = 0.2,
        )
        assertEquals(1.8, clamped.startTime, 1e-6)
        assertEquals(2.0, clamped.endTime, 1e-6)
    }

    @Test
    fun testClampedWindowHandlesClipShorterThanMinimumDuration() {
        val clamped = SpinachClip.clampedWindow(
            requestedStart = 0.0,
            requestedEnd = 0.05,
            duration = 0.1,
            minimumDuration = 0.2,
        )
        assertEquals(0.0, clamped.startTime, 1e-6)
        assertEquals(0.1, clamped.endTime, 1e-6)
    }

    @Test
    fun testSingleClipTrimStartAndEndRespectMinimumDuration() {
        val clip = SpinachClip.create(
            assetIdentifier = "a",
            sourceDuration = 4.0,
            window = TrickWindow(1.0, 3.0),
        )
        val pushedStart = clip.trimmingStart(2.95)
        assertEquals(2.8, pushedStart.startTime, 1e-6)
        assertEquals(3.0, pushedStart.endTime, 1e-6)

        val pushedEnd = clip.trimmingEnd(1.05)
        assertEquals(1.0, pushedEnd.startTime, 1e-6)
        assertEquals(1.2, pushedEnd.endTime, 1e-6)
    }

    @Test
    fun testSegmentOffsetsAndSourcePositionMapping() {
        val clips = listOf(
            SpinachClip.create(
                assetIdentifier = "a",
                sourceDuration = 5.0,
                window = TrickWindow(1.0, 2.5),
            ),
            SpinachClip.create(
                assetIdentifier = "b",
                sourceDuration = 4.0,
                window = TrickWindow(0.5, 3.0),
            ),
        )

        assertEquals(listOf(0.0, 1.5), SpinachClip.segmentOffsets(clips))
        assertEquals(4.0, SpinachClip.totalDuration(clips), 1e-6)

        val first = SpinachClip.sourcePosition(0.75, clips)
        assertNotNull(first)
        assertEquals(0, first!!.first)
        assertEquals(1.75, first.second, 1e-6)

        val second = SpinachClip.sourcePosition(2.0, clips)
        assertNotNull(second)
        assertEquals(1, second!!.first)
        assertEquals(1.0, second.second, 1e-6)
    }
}
