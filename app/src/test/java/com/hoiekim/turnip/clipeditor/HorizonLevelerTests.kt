package com.hoiekim.turnip.clipeditor

import com.hoiekim.turnip.trickdetection.TrickWindow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Synthetic horizons for the leveling tests: a blue sky over dark ground, the boundary through the frame's center
 * tilted by `tilt` in the screen convention — y down, positive clockwise, so the right end of a positive-tilt horizon
 * sits lower on screen. Each side shades with its distance from the horizon, and the detector reads this scene within
 * an eighth of a degree for tilts of a few degrees either way (the range a handheld clip's roll lives in).
 *
 * The movie writer, `write`, needs a device's encoder, so it is in androidTest's `HorizonVideoFixture` with its own
 * copy of `pixel`; this one draws the image the JVM tests read.
 */
object HorizonVideoFixture {
    /**
     * The tilt the fixtures use: clearly off level, clearly one-sided, so a sign error can't pass as a rounding one —
     * and inside the range the detector reads reliably.
     */
    const val tilt = 5.0 * PI / 180

    /** The pixel at (`x`, `y`), y down from the top, as BGRA bytes in that order. */
    fun pixel(x: Int, y: Int, width: Int, height: Int, tilt: Double): IntArray {
        // Signed distance from the horizon, positive below it.
        val dx = x.toDouble() - width.toDouble() / 2
        val dy = y.toDouble() - height.toDouble() / 2
        val distance = -dx * sin(tilt) + dy * cos(tilt)
        val depth = min(1.0, abs(distance) / max(height, 1).toDouble())
        if (distance < 0) {
            return intArrayOf(230, (170 + 30 * depth).toInt(), (120 + 60 * depth).toInt(), 255)
        }
        return intArrayOf((50 - 20 * depth).toInt(), (110 - 30 * depth).toInt(), (90 - 30 * depth).toInt(), 255)
    }

    /** A `width`x`height` image of the tilted horizon, upright, row by row from the top as `0xAARRGGBB`. */
    fun image(width: Int, height: Int, tilt: Double): IntArray {
        val data = IntArray(width * height)
        for (y in 0 until height) {
            for (x in 0 until width) {
                val bgra = pixel(x = x, y = y, width = width, height = height, tilt = tilt)
                data[y * width + x] = (bgra[3] shl 24) or (bgra[2] shl 16) or (bgra[1] shl 8) or bgra[0]
            }
        }
        return data
    }
}

/**
 * The three over-a-clip cases (`testLevelingRotationOverAClipCancelsItsTilt`,
 * `testLevelingRotationMeasuresASidewaysStoredTrackUpright`, `testLevelingRotationIsNilWhenNoFrameDecodes`) decode a
 * movie, so they are in androidTest's `HorizonLevelerDeviceTests`.
 */
class HorizonLevelerTests {
    private val tilt = HorizonVideoFixture.tilt

    // Pure pieces

    @Test
    fun testSampleTimesSitInsideTheWindow() {
        val times = HorizonLeveler.sampleTimes(TrickWindow(startTime = 2.0, endTime = 4.0), count = 4)

        assertEquals(listOf(2.25, 2.75, 3.25, 3.75), times)
    }

    @Test
    fun testSampleTimesAreEmptyForAnEmptyWindow() {
        assertTrue(HorizonLeveler.sampleTimes(TrickWindow(startTime = 2.0, endTime = 2.0)).isEmpty())
        assertTrue(HorizonLeveler.sampleTimes(TrickWindow(startTime = 2.0, endTime = 4.0), count = 0).isEmpty())
    }

    @Test
    fun testLevelingRotationCancelsTheMeanTilt() {
        // Tilts drifting from 0.1 to 0.3 over the window average 0.2: the leveling turn is the opposite 0.2.
        val rotation = unwrap(HorizonLeveler.levelingRotation(tilts = listOf(0.1, 0.2, 0.3)))

        assertEquals(-0.2, rotation, 0.0001)
    }

    @Test
    fun testLevelingRotationIsNilWithNoTilts() {
        assertNull(HorizonLeveler.levelingRotation(tilts = emptyList()))
    }

    // The detector

    /**
     * The sign test: a horizon whose right end sits lower on screen (clockwise, positive in the screen convention)
     * must read as a positive tilt.
     */
    @Test
    fun testHorizonTiltReadsAClockwiseHorizonAsPositive() {
        val image = HorizonVideoFixture.image(width = 640, height = 360, tilt = tilt)

        val measured = unwrap(
            HorizonLeveler.horizonTilt(image, width = 640, height = 360),
            "the detector found no horizon",
        )

        assertEquals(tilt, measured, 0.03)
    }

    @Test
    fun testHorizonTiltReadsACounterclockwiseHorizonAsNegative() {
        val image = HorizonVideoFixture.image(width = 640, height = 360, tilt = -tilt)

        val measured = unwrap(
            HorizonLeveler.horizonTilt(image, width = 640, height = 360),
            "the detector found no horizon",
        )

        assertEquals(-tilt, measured, 0.03)
    }
}
