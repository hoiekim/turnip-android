package com.hoiekim.turnip.cliplist

import androidx.media3.common.Player
import androidx.test.platform.app.InstrumentationRegistry
import com.hoiekim.turnip.pose.TestVideoWriter
import com.hoiekim.turnip.trickdetection.NormalizedRect
import com.hoiekim.turnip.trickdetection.TrickWindow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The device half of `ClipCardPlaybackTests.swift`: a real [ExoPlayerLoop] over a real video. The scheduling cases
 * run on the JVM over fake loops (`ClipCardPlaybackTests` there).
 */
class ClipCardPlaybackTests {
    private val cropRect = NormalizedRect(minX = 0f, maxX = 1f, minY = 0f, maxY = 1f)

    /**
     * A real loop's first pass starts on the frame the card's poster shows, not on the window's first: the card swaps
     * its poster for the video once the loop has a frame, and a loop that began elsewhere cut to another picture as a
     * page pushed from its tile settled.
     */
    @Test
    fun aRealLoopStartsOnThePostersFrame() = runTest {
        val url = TestVideoWriter.writeTestVideo(frameCount = 60, width = 64, height = 48, fps = 30)
        try {
            val window = TrickWindow(startTime = 0.2, endTime = 1.4)
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            // ExoPlayer is used on the thread whose looper it was built on: the main one.
            withContext(Dispatchers.Main) {
                val loop = ExoPlayerLoop(
                    asset = url.toURI(),
                    geometry = ClipCardPlaybackGeometry(window = window, cropRect = cropRect),
                    videoComposition = null,
                    pool = ExoPlayerPool({ context }),
                )
                try {
                    loop.cue()

                    assertEquals("the loop loaded nothing", 1, loop.player.mediaItemCount)
                    assertEquals(Player.STATE_READY, loop.player.playbackState)
                    // The clipped item's position runs from the window's start.
                    val sourceTime = window.startTime + loop.player.currentPosition / 1000.0
                    assertEquals(ClipThumbnailLoader.posterTime(window), sourceTime, 1.0 / 30)
                } finally {
                    loop.stop()
                }
            }
        } finally {
            url.delete()
        }
    }
}
