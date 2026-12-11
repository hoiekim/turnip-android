package com.hoiekim.turnip.clipeditor

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.hoiekim.turnip.foundation.CGAffineTransform
import com.hoiekim.turnip.trickdetection.TrickWindow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

/** `HorizonLevelerTests`' over-a-clip cases: they decode a movie the device's encoder wrote. */
@RunWith(AndroidJUnit4::class)
class HorizonLevelerDeviceTests {
    private val tilt = HorizonVideoFixture.tilt

    @Test
    fun testLevelingRotationOverAClipCancelsItsTilt() = runBlocking {
        val file = HorizonVideoFixture.write(tilt = tilt, width = 320, height = 180)
        try {
            val rotation = HorizonLeveler.levelingRotation(
                file.path,
                window = TrickWindow(startTime = 0.0, endTime = 1.0),
            )

            assertNotNull(rotation)
            assertEquals(-tilt, rotation!!, 0.03)
        } finally {
            file.delete()
        }
    }

    /**
     * A portrait recording stored on its side: the horizon is level-ish only once the track is uprighted, so this fails
     * if the frames are sampled in encoded orientation.
     */
    @Test
    fun testLevelingRotationMeasuresASidewaysStoredTrackUpright() = runBlocking {
        val rotate90 = CGAffineTransform(a = 0.0, b = 1.0, c = -1.0, d = 0.0, tx = 180.0, ty = 0.0)
        val file = HorizonVideoFixture.write(tilt = tilt, width = 320, height = 180, transform = rotate90)
        try {
            val rotation = HorizonLeveler.levelingRotation(
                file.path,
                window = TrickWindow(startTime = 0.0, endTime = 1.0),
            )

            assertNotNull(rotation)
            assertEquals(-tilt, rotation!!, 0.03)
        } finally {
            file.delete()
        }
    }

    @Test
    fun testLevelingRotationIsNilWhenNoFrameDecodes() = runBlocking {
        val rotation = HorizonLeveler.levelingRotation(
            "/dev/null",
            window = TrickWindow(startTime = 0.0, endTime = 1.0),
        )

        assertNull(rotation)
    }
}
