package com.hoiekim.turnip.clipeditor

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.hoiekim.turnip.media.AVURLAsset
import com.hoiekim.turnip.media.VideoFrameTimes
import com.hoiekim.turnip.pose.TestVideoWriter
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** `FollowCropTests`' case that reads a real movie's samples. */
@RunWith(AndroidJUnit4::class)
class FollowCropDeviceTests {
    @Test
    fun testFrameTimesAreReadOffTheTrack() = runBlocking {
        val file = TestVideoWriter.writeTestVideo(frameCount = 90, width = 64, height = 36, fps = 30)
        try {
            val loaded = VideoFrameTimes.load(AVURLAsset(file), range = 0.0..2.0)

            assertNotNull(loaded)
            val times = loaded!!
            assertTrue(times.times.size >= 60)
            for ((index, time) in times.times.take(60).withIndex()) {
                assertEquals(index.toDouble() / 30, time, 1e-6)
            }
            val across = times.frames(1.01..1.09)
            assertNotNull(across)
            assertEquals("the two frames inside and the first after", 3, across!!.size)
            assertEquals(33.0 / 30, across[2], 1e-6)
        } finally {
            file.delete()
        }
    }
}
