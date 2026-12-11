package com.hoiekim.turnip.media

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.hoiekim.turnip.clipeditor.ClipLeveler
import com.hoiekim.turnip.clipeditor.HorizonVideoFixture
import com.hoiekim.turnip.pose.PendingStubRule
import com.hoiekim.turnip.pose.TestVideoWriter
import com.hoiekim.turnip.trickdetection.TrickWindow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.PI

/**
 * The track in a real file, and the leveler's choice of source over one; gravity to tilt is the JVM `RollTrackTests`.
 */
@RunWith(AndroidJUnit4::class)
class RollTrackTests {
    /** `HorizonVideoFixture` and `ClipLeveler` are the clipeditor part's; the leveler cases wait for them. */
    @get:Rule
    val pendingStubs = PendingStubRule()

    // The track in a file

    /**
     * Samples every tenth of a second with distinct tilts, read back over a window that starts and ends between
     * samples: the samples in force inside it, in order. A sample stays in force until the next one starts — the file
     * stores it that way, whatever duration the group was appended with — so the sample just before the window's start
     * is in, and the one just after its end is out.
     */
    @Test
    fun testTiltsReadBackTheSamplesInForceInsideTheWindow() = runTest {
        val samples = (1..9).map { it.toDouble() / 10 to it.toDouble() / 100 }
        val file = TestVideoWriter.writeTestVideo(
            frameCount = 30,
            width = 64,
            height = 64,
            fps = 30,
            rollSamples = samples,
        )
        try {
            val tilts = RollTrack.tilts(AVURLAsset(url = file), window = TrickWindow(startTime = 0.25, endTime = 0.65))

            val expected = listOf(0.02, 0.03, 0.04, 0.05, 0.06)
            assertNotNull(tilts)
            assertEquals(expected.size, tilts!!.size)
            for ((measured, wanted) in tilts.zip(expected)) {
                assertEquals(wanted, measured, 1e-9)
            }
        } finally {
            file.delete()
        }
    }

    /**
     * No track at all (an imported video) is null, so the caller can fall back; a track with nothing in the window
     * is an empty list, which is an answer of its own.
     */
    @Test
    fun testTiltsAreNilWithoutATrackAndEmptyWithoutSamplesInTheWindow() = runTest {
        val plain = TestVideoWriter.writeTestVideo(frameCount = 30, width = 64, height = 64, fps = 30)
        val early = TestVideoWriter.writeTestVideo(
            frameCount = 30,
            width = 64,
            height = 64,
            fps = 30,
            rollSamples = listOf(0.1 to 0.01, 0.2 to 0.02),
        )
        try {
            val window = TrickWindow(startTime = 0.5, endTime = 0.9)

            val withoutTrack = RollTrack.tilts(AVURLAsset(url = plain), window = window)
            val outsideWindow = RollTrack.tilts(AVURLAsset(url = early), window = window)

            assertNull(withoutTrack)
            assertEquals(emptyList<Double>(), outsideWindow)
        } finally {
            plain.delete()
            early.delete()
        }
    }

    // The leveler's choice of source

    /**
     * A take whose picture and track disagree: the track wins, since the picture's horizon is a guess and the track
     * is the phone's own gravity reading.
     */
    @Test
    fun testLevelerPrefersTheRollTrackOverThePicturesHorizon() = runTest {
        val trackTilt = -2.0 * PI / 180
        val file = HorizonVideoFixture.write(
            tilt = HorizonVideoFixture.tilt,
            width = 320,
            height = 180,
            rollSamples = (0 until 30).map { it.toDouble() / 30 to trackTilt },
        )
        try {
            val rotation = ClipLeveler.levelingRotation(
                AVURLAsset(url = file),
                window = TrickWindow(startTime = 0.0, endTime = 1.0),
            )

            assertNotNull(rotation)
            assertEquals(-trackTilt, rotation!!, 1e-6)
        } finally {
            file.delete()
        }
    }

    @Test
    fun testLevelerFallsBackToThePictureWithoutATrack() = runTest {
        val file = HorizonVideoFixture.write(tilt = HorizonVideoFixture.tilt, width = 320, height = 180)
        try {
            val rotation = ClipLeveler.levelingRotation(
                AVURLAsset(url = file),
                window = TrickWindow(startTime = 0.0, endTime = 1.0),
            )

            assertNotNull(rotation)
            assertEquals(-HorizonVideoFixture.tilt, rotation!!, 0.03)
        } finally {
            file.delete()
        }
    }
}
