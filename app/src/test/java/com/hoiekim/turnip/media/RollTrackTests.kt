package com.hoiekim.turnip.media

import com.hoiekim.turnip.clipeditor.HorizonLeveler
import com.hoiekim.turnip.pose.PendingStubRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Gravity to tilt. The cases that write and read the track in a real file (and the leveler's choice of source over
 * one) need a muxer and live in the androidTest `RollTrackTests`.
 */
class RollTrackTests {
    /** `HorizonLeveler` is the clipeditor part's; the sign test's leveling half waits for it. */
    @get:Rule
    val pendingStubs = PendingStubRule()

    /** A roll clearly off level and clearly one-sided, so a sign error can't pass as rounding. */
    private val roll = 7.0 * PI / 180

    /** Swift's `SIMD3<Double>` gravity vector. */
    private data class Gravity(
        val x: Double,
        val y: Double,
        val z: Double,
    )

    /**
     * Gravity in the device frame for a phone turned `degreesClockwise` from upright portrait, as the holder sees it:
     * at 0 it points down the phone (0, -1), at 180 up it.
     */
    private fun gravity(degreesClockwise: Double): Gravity {
        val radians = degreesClockwise * PI / 180
        return Gravity(sin(radians), -cos(radians), 0.0)
    }

    private fun tilt(gravity: Gravity, rotation: Int, front: Boolean = false): Double? = RollTrack.tilt(
        gravityX = gravity.x,
        gravityY = gravity.y,
        videoRotationDegrees = rotation,
        isFrontCamera = front,
    )

    private fun unwrapped(value: Double?): Double {
        assertNotNull(value)
        return value!!
    }

    // Gravity to tilt

    @Test
    fun testAnUprightPortraitPhoneIsLevelThroughEitherCamera() {
        val upright = gravity(degreesClockwise = 0.0)

        assertEquals(0.0, unwrapped(tilt(upright, rotation = 90)), 1e-9)
        assertEquals(0.0, unwrapped(tilt(upright, rotation = 90, front = true)), 1e-9)
    }

    /**
     * The sign test, pinned to the Vision fixture's convention: the back camera on a phone rolled clockwise sees the
     * world turned counterclockwise, the horizon's right end rising — a negative tilt, which
     * `levelingRotation(tilts)` turns into the clockwise rotation that levels it.
     */
    @Test
    fun testBackCameraRolledClockwiseReadsACounterclockwiseTilt() {
        val measured = unwrapped(tilt(gravity(degreesClockwise = 7.0), rotation = 90))

        assertEquals(-roll, measured, 1e-9)
        val leveling = unwrapped(HorizonLeveler.levelingRotation(tilts = listOf(measured)))
        assertEquals(roll, leveling, 1e-9)
    }

    /** The front camera looks the other way, so the same roll tilts its picture the other way. */
    @Test
    fun testFrontCameraRolledClockwiseReadsAClockwiseTilt() {
        val measured = unwrapped(tilt(gravity(degreesClockwise = 7.0), rotation = 90, front = true))

        assertEquals(roll, measured, 1e-9)
    }

    /**
     * Upside-down portrait (a 270° connection): level at rest, and the same roll reads the same tilt, since the
     * picture is upright either way.
     */
    @Test
    fun testUpsideDownPortraitReadsLikeUprightPortrait() {
        assertEquals(0.0, unwrapped(tilt(gravity(degreesClockwise = 180.0), rotation = 270)), 1e-9)
        assertEquals(-roll, unwrapped(tilt(gravity(degreesClockwise = 187.0), rotation = 270)), 1e-9)
    }

    /**
     * The back camera's native landscape (0°): upright with the phone's top to the left, which is the phone turned a
     * quarter counterclockwise from portrait.
     */
    @Test
    fun testBackCameraLandscapeTopToTheLeft() {
        assertEquals(0.0, unwrapped(tilt(gravity(degreesClockwise = -90.0), rotation = 0)), 1e-9)
        assertEquals(-roll, unwrapped(tilt(gravity(degreesClockwise = -83.0), rotation = 0)), 1e-9)
    }

    @Test
    fun testNoTiltWhenTheCameraPointsAlongGravity() {
        assertNull(tilt(Gravity(0.0, 0.0, -1.0), rotation = 90))
        assertNull(tilt(Gravity(0.1, 0.1, 0.98), rotation = 90))
        assertNull(tilt(Gravity(Double.NaN, 0.0, 0.0), rotation = 90))
    }
}
