package com.hoiekim.turnip.clipeditor

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.hoiekim.turnip.foundation.CGAffineTransform
import com.hoiekim.turnip.foundation.CGSize
import com.hoiekim.turnip.trickdetection.NormalizedRect
import com.hoiekim.turnip.trickdetection.TrickWindow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * `ClipEditorTests`' cases that play or decode a real movie, on ExoPlayer and the device's decoders. The view model
 * lives on the main thread, as in the app, so each test runs there.
 */
@RunWith(AndroidJUnit4::class)
class ClipEditorDeviceTests {
    /** A full-frame source over `asset`, without pose analysis. */
    private fun source(asset: String, window: TrickWindow): ClipEditorSource = ClipEditorSource(
        window = window,
        cropRect = NormalizedRect(minX = 0f, maxX = 1f, minY = 0f, maxY = 1f),
        asset = asset,
        poseFrames = emptyList(),
    )

    /** The follow crop's zoom and turn at the playhead. */
    private fun framingAtPlayhead(viewModel: ClipEditorViewModel): FollowFraming? =
        viewModel.followCrop?.path?.framing(viewModel.currentTime)

    /**
     * A view model over a one-second clip whose horizon tilts `HorizonVideoFixture.tilt` clockwise, with media info
     * loaded so Auto rotate has a window to sample.
     */
    private fun makeHorizonViewModel(file: File): ClipEditorViewModel {
        val viewModel = ClipEditorViewModel(source = source(file.path, TrickWindow(startTime = 0.0, endTime = 1.0)))
        viewModel.setMediaInfo(
            duration = 1.0,
            naturalSize = CGSize(320.0, 180.0),
            preferredTransform = CGAffineTransform.identity,
        )
        return viewModel
    }

    // Preview loop

    /**
     * A detected window's trailing buffer routinely ends at the asset's end. Playing the item out pauses the player on
     * its own, and the loop has to restart it — otherwise the preview stops on the clip's last frame instead of
     * looping.
     *
     * The system's auto-play gate is held open: test devices commonly run with animations off, which the app reads
     * as the user's Remove animations and parks the preview.
     */
    @Test
    fun testPreviewKeepsLoopingWhenTheWindowEndsAtTheAssetsEnd() = runBlocking(Dispatchers.Main) {
        val file = HorizonVideoFixture.write(tilt = HorizonVideoFixture.tilt, width = 160, height = 90)
        val viewModel = ClipEditorViewModel(
            source = source(file.path, TrickWindow(startTime = 0.4, endTime = 1.0)),
            mayAutoplayLoops = { true },
        )
        try {
            viewModel.prepare()
            assertTrue(viewModel.isPlaying)
            // Four times the window: the item has played out at least once by now.
            delay(2500)

            assertTrue("the preview stopped instead of looping", viewModel.player.rate > 0)
            assertTrue("the preview is parked on the last frame", viewModel.currentTime < 1)
            assertTrue(viewModel.isPlaying)
        } finally {
            viewModel.close()
            file.delete()
        }
    }

    // Auto rotate

    @Test
    fun testTeardownCancelsADetectionInFlight() = runBlocking(Dispatchers.Main) {
        val file = HorizonVideoFixture.write(tilt = HorizonVideoFixture.tilt, width = 320, height = 180)
        val viewModel = makeHorizonViewModel(file)
        try {
            viewModel.autoRotate()
            assertTrue(viewModel.isDetectingHorizon)
            viewModel.teardown()

            assertFalse(viewModel.isDetectingHorizon)
            // A cancelled detection must not land late: give it the time it would have taken.
            delay(2000)
            assertEquals(0.0, framingAtPlayhead(viewModel)?.rotationRadians)
            assertFalse(viewModel.isShowingNoHorizonNotice)
        } finally {
            viewModel.close()
            file.delete()
        }
    }

    @Test
    fun testAutoRotateLevelsTheWindowsHorizon() = runBlocking(Dispatchers.Main) {
        // A clip whose horizon tilts clockwise on screen: the button must turn the video counterclockwise by the same
        // angle, replacing (not adding to) the rotation in place.
        val file = HorizonVideoFixture.write(tilt = HorizonVideoFixture.tilt, width = 320, height = 180)
        val viewModel = makeHorizonViewModel(file)
        try {
            viewModel.applyCropRotation(1.0)
            viewModel.applyCropScale(2.0)
            val zoom = framingAtPlayhead(viewModel)?.scale
            assertNotNull(zoom)

            viewModel.autoRotate()
            assertTrue(viewModel.isDetectingHorizon)
            val deadline = System.nanoTime() + 20_000_000_000L
            while (viewModel.isDetectingHorizon && System.nanoTime() < deadline) {
                delay(50)
            }

            assertFalse(viewModel.isDetectingHorizon)
            val framing = framingAtPlayhead(viewModel)
            assertNotNull(framing)
            assertEquals(-HorizonVideoFixture.tilt, framing!!.rotationRadians, 0.03)
            // The fit only touches the rotation.
            assertEquals(zoom!!, framing.scale, 0.0001)
            assertFalse(viewModel.isShowingNoHorizonNotice)
        } finally {
            viewModel.close()
            file.delete()
        }
    }

    // Load failure

    /**
     * `/dev/null` isn't a video, so the track loads fail: [ClipEditorViewModel.prepare] must surface `failedToLoad`
     * instead of returning silently and leaving the screen on the loading placeholder forever. The JVM suite runs
     * this over a fake that answers as `DeviceEditorMedia` does; this one reads the real file.
     */
    @Test
    fun testPrepareSurfacesLoadFailure() = runBlocking(Dispatchers.Main) {
        val viewModel = ClipEditorViewModel(source = source("/dev/null", TrickWindow(startTime = 2.0, endTime = 5.0)))
        try {
            assertFalse(viewModel.failedToLoad)

            viewModel.prepare()

            assertTrue(viewModel.failedToLoad)
            assertNull(viewModel.duration)
        } finally {
            viewModel.close()
        }
    }
}
