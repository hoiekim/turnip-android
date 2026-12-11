package com.hoiekim.turnip.camera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

class CameraLevelTests {
    /**
     * Gravity as the device frame reads it with the phone rolled [rolledClockwise] degrees clockwise from upright
     * portrait, as its holder sees the screen.
     */
    private fun level(rolledClockwise: Double, inPlane: Double = 1.0): CameraLevel? {
        val radians = rolledClockwise * PI / 180
        return CameraLevel(gravityX = inPlane * sin(radians), gravityY = -inPlane * cos(radians))
    }

    @Test
    fun testAnUprightPhoneIsLevel() {
        val level = unwrap(CameraLevel(gravityX = 0.0, gravityY = -1.0))

        assertEquals(0.0, level.rollRadians, 1e-12)
        assertEquals(0, level.quarterTurns)
        assertEquals(0.0, level.tiltDegrees, 1e-9)
    }

    /** The sign says which way: clockwise positive, counterclockwise negative. */
    @Test
    fun testTheTiltIsSignedByTheWayThePhoneLeans() {
        val clockwise = unwrap(level(rolledClockwise = 7.0))
        val counterclockwise = unwrap(level(rolledClockwise = -7.0))

        assertEquals(7.0, clockwise.tiltDegrees, 1e-9)
        assertEquals(-7.0, counterclockwise.tiltDegrees, 1e-9)
        assertEquals(0, clockwise.quarterTurns)
        assertEquals(0, counterclockwise.quarterTurns)
    }

    /**
     * Held on its side or upside down, the phone is leveled against that way of holding it: the tilt is what is left
     * over, never more than 45°.
     */
    @Test
    fun testTheTiltIsMeasuredFromTheNearestWayOfHoldingThePhone() {
        val quarterTurnsAndTilts: Map<Double, Pair<Int, Double>> = mapOf(
            90.0 to (1 to 0.0), 95.0 to (1 to 5.0), 84.0 to (1 to -6.0), -90.0 to (-1 to 0.0), -97.0 to (-1 to -7.0),
            176.0 to (2 to -4.0), -176.0 to (-2 to 4.0), 40.0 to (0 to 40.0), 50.0 to (1 to -40.0),
        )
        for ((roll, expected) in quarterTurnsAndTilts) {
            val reading = unwrap(level(rolledClockwise = roll))
            assertEquals("$roll°", expected.first, reading.quarterTurns)
            assertEquals("$roll°", expected.second, reading.tiltDegrees, 1e-9)
        }
    }

    /** Pitched forward or back the roll reads the same: only the gravity left in the screen's plane shrinks. */
    @Test
    fun testPitchLeavesTheRollAlone() {
        val pitched = unwrap(level(rolledClockwise = 12.0, inPlane = 0.8))

        assertEquals(12.0, pitched.tiltDegrees, 1e-9)
    }

    /**
     * Nearer flat than upright, pitched past 45°, the roll means little, and there is no reading: the gravity left in
     * the screen's plane is under sin 45°, about 0.707.
     */
    @Test
    fun testAPhoneNearerFlatThanUprightHasNoLevel() {
        assertNull(level(rolledClockwise = 12.0, inPlane = 0.7))
        assertNotNull(level(rolledClockwise = 12.0, inPlane = 0.72))
        assertNull(CameraLevel(gravityX = 0.0, gravityY = 0.0))
        assertNull(CameraLevel(gravityX = Double.NaN, gravityY = -1.0))
    }

    /** `XCTUnwrap`: fails the test on null, else hands the value on. */
    private fun <T : Any> unwrap(value: T?): T {
        assertNotNull("unexpected nil", value)
        return value!!
    }
}
