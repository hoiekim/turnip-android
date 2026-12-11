package com.hoiekim.turnip.pose

import android.os.Looper
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.hoiekim.turnip.foundation.CGAffineTransform
import com.hoiekim.turnip.foundation.CGSize
import com.hoiekim.turnip.foundation.TimeInterval
import com.hoiekim.turnip.media.AVURLAsset
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.PI

/** Records what the sampler's handler observed, from whichever thread the handler runs on. */
private class FrameObservations {
    data class Entry(
        val frameIndex: Int,
        val onMainThread: Boolean,
    )

    private val recorded = mutableListOf<Entry>()

    val entries: List<Entry>
        get() = synchronized(recorded) { recorded.toList() }

    fun record(entry: Entry) {
        synchronized(recorded) { recorded.add(entry) }
    }
}

/**
 * The cases that decode a real file; the pure ones (spans, the frame grid, the stride) are the JVM
 * `VideoFrameSamplerTests`.
 *
 * Each sampling call is made from `Dispatchers.Main` on purpose, as a main-thread view model calling the sampler
 * would: that is exactly the shape in which per-frame work could end up on the UI thread.
 */
@RunWith(AndroidJUnit4::class)
class VideoFrameSamplerTests {
    private var videoFile: File? = null

    @Before
    fun setUp() {
        videoFile = runBlocking { TestVideoWriter.writeTestVideo(frameCount = 10, width = 64, height = 64, fps = 30) }
    }

    @After
    fun tearDown() {
        videoFile?.delete()
    }

    private val videoAsset: AVURLAsset
        get() = AVURLAsset(url = checkNotNull(videoFile))

    @Test
    fun testHandlerRunsOffMainThreadAndKeepsEveryThirdFrame() = runTest {
        val observations = FrameObservations()
        val sampler = VideoFrameSampler()

        withContext(Dispatchers.Main) {
            sampler.sampleFrames(videoAsset) { frame ->
                val onMain = Looper.getMainLooper().isCurrentThread
                observations.record(FrameObservations.Entry(frameIndex = frame.frameIndex, onMainThread = onMain))
            }
        }

        val entries = observations.entries
        assertEquals("sampler should keep every 3rd frame", listOf(0, 3, 6, 9), entries.map { it.frameIndex })
        for (entry in entries) {
            assertFalse(
                "frame ${entry.frameIndex}: handler ran on the main thread — per-frame inference would block the UI",
                entry.onMainThread,
            )
        }
    }

    @Test
    fun testTimestampsAdvanceAtSourceFrameRate() = runTest {
        val sampler = VideoFrameSampler()
        val timestamps = Timestamps()

        withContext(Dispatchers.Main) {
            sampler.sampleFrames(videoAsset) { frame -> timestamps.append(frame.timestamp) }
        }

        val values = timestamps.values
        assertEquals(4, values.size)
        // Frames 0, 3, 6, 9 at 30 fps.
        for ((value, expected) in values.zip(listOf(0.0, 0.1, 0.2, 0.3))) {
            assertEquals(expected, value, 0.001)
        }
    }

    /**
     * Each wanted time gets the first frame at or after it and nothing else, from readers started mid-file: 0.51 has
     * no frame of its own, so the one at 16/30 s is first after it; 2.5 is more than `spanJoinGap` past 1.0, so a
     * second reader reaches it; 4.5 is past the end of the 4 s movie.
     */
    @Test
    fun testTargetedSamplingReturnsTheFirstFrameAtOrAfterEachWantedTime() = runTest {
        val longFile = TestVideoWriter.writeTestVideo(frameCount = 120, width = 64, height = 64, fps = 30)
        try {
            val observations = FrameObservations()
            val timestamps = Timestamps()

            withContext(Dispatchers.Main) {
                VideoFrameSampler().sampleFrames(AVURLAsset(url = longFile), listOf(0.51, 1.0, 2.5, 4.5)) { frame ->
                    observations.record(FrameObservations.Entry(frameIndex = frame.frameIndex, onMainThread = false))
                    timestamps.append(frame.timestamp)
                }
            }

            assertEquals(
                "frame indices are positions on the file's grid",
                listOf(16, 30, 75),
                observations.entries.map { it.frameIndex },
            )
            val values = timestamps.values
            assertEquals(3, values.size)
            for ((value, expected) in values.zip(listOf(16.0 / 30, 1.0, 2.5))) {
                assertEquals(expected, value, 0.001)
            }
        } finally {
            longFile.delete()
        }
    }

    /** Wanted times closer together than the capture's frames share a frame, handed over once. */
    @Test
    fun testTargetedSamplingHandsAFrameOverOnceForEveryTimeItIsFirstFor() = runTest {
        val timestamps = Timestamps()

        withContext(Dispatchers.Main) {
            VideoFrameSampler().sampleFrames(videoAsset, listOf(0.1, 0.11, 0.12)) { frame ->
                timestamps.append(frame.timestamp)
            }
        }

        val values = timestamps.values
        assertEquals(2, values.size)
        for ((value, expected) in values.zip(listOf(0.1, 4.0 / 30))) {
            assertEquals(expected, value, 0.001)
        }
    }

    @Test
    fun testAppliesPreferredTransform() = runTest {
        // A 64x48 landscape-encoded video carrying the 90° rotation a phone writes for a portrait recording —
        // [0, 1, -1, 0, tx: 48, 0], the rotation plus the translation that keeps the rotated content at the origin —
        // must decode as 48x64 with the content filling the frame.
        assertPreferredTransformApplies(
            transform = CGAffineTransform(a = 0.0, b = 1.0, c = -1.0, d = 0.0, tx = 48.0, ty = 0.0),
        )
    }

    /**
     * The origin-rotating sibling of [testAppliesPreferredTransform]: a bare 90° rotation with no normalizing
     * translation. On iOS the two fixtures reach different branches of the composition's render transform; an MP4
     * stores only the quarter turn, so here both write the same file and pin the same rotation.
     */
    @Test
    fun testAppliesPreferredTransformWithOriginRotation() = runTest {
        assertPreferredTransformApplies(transform = CGAffineTransform.rotation(PI / 2))
    }

    /**
     * Writes a 64x48 video carrying [transform] as the track's rotation and asserts the sampler decodes 48x64 frames
     * whose every pixel is content, not background.
     */
    private suspend fun assertPreferredTransformApplies(transform: CGAffineTransform) {
        val rotatedFile = TestVideoWriter.writeTestVideo(
            frameCount = 6,
            width = 64,
            height = 48,
            fps = 30,
            transform = transform,
        )
        try {
            val sampler = VideoFrameSampler()
            val rendered = RenderedFrames()
            withContext(Dispatchers.Main) {
                sampler.sampleFrames(AVURLAsset(url = rotatedFile)) { frame ->
                    rendered.append(
                        RenderedFrame(
                            frameIndex = frame.frameIndex,
                            size = CGSize(frame.pixelBuffer.width.toDouble(), frame.pixelBuffer.height.toDouble()),
                            renderSize = frame.renderSize,
                            darkestChannelValue = darkestChannelValue(frame.pixelBuffer),
                        ),
                    )
                }
            }

            val observed = rendered.values
            assertFalse("expected the sampler to decode frames from the rotated video", observed.isEmpty())
            for (frame in observed) {
                assertEquals(
                    "decoded frame is ${frame.size} — the track's rotation was not applied",
                    CGSize(48.0, 64.0),
                    frame.size,
                )
                // The coordinate space the keypoints are measured in is recorded on the frame, so a consumer can map
                // them back to source-frame coordinates.
                assertEquals(
                    "decoded frame's recorded renderSize is ${frame.renderSize} — the render grid was not recorded",
                    CGSize(48.0, 64.0),
                    frame.renderSize,
                )
            }

            // Dimensions alone prove little: renderSize is computed from the rotated bounding box whether or not the
            // pixels are turned. `writeTestVideo` fills frame N with `N * 20 % 255`, so every kept frame past the first
            // is a solid mid-gray — any part of the frame the rotated content misses would read near black.
            val litFrames = observed.filter { it.frameIndex > 0 }
            assertFalse("expected a kept frame past frame 0 to check rendered content", litFrames.isEmpty())
            for (frame in litFrames) {
                val message = "frame ${frame.frameIndex}: near-black region, frame not filled"
                assertTrue(message, frame.darkestChannelValue > 30)
            }
        } finally {
            rotatedFile.delete()
        }
    }

    @Test
    fun testCancellingTheRunStopsDecodingBeforeTheNextFrame() = runTest {
        val observations = FrameObservations()
        val handshake = FrameHandshake()
        val sampler = VideoFrameSampler()
        val asset = videoAsset

        val run = async(Dispatchers.Main) {
            sampler.sampleFrames(asset) { frame ->
                observations.record(
                    FrameObservations.Entry(
                        frameIndex = frame.frameIndex,
                        onMainThread = Looper.getMainLooper().isCurrentThread,
                    ),
                )
                // Park the decode loop so the cancellation lands at a known frame rather than racing a 10-frame clip
                // that decodes in milliseconds.
                handshake.arrive()
                handshake.waitForRelease()
            }
        }

        // If the sampler fails before ever calling the handler, its completion is what unblocks the wait below —
        // otherwise the test would hang instead of failing.
        launch {
            run.join()
            handshake.arrive()
        }
        handshake.waitForArrival()
        run.cancel()
        handshake.release()

        val result = runCatching { run.await() }
        if (result.isSuccess) {
            fail("sampler ran to completion after its task was cancelled")
        } else {
            val error = result.exceptionOrNull()
            assertTrue("expected CancellationException, got $error", error is CancellationException)
        }
        assertEquals(
            "decoding continued past cancellation — an abandoned run keeps inferring on every frame",
            listOf(0),
            observations.entries.map { it.frameIndex },
        )
    }

    @Test
    fun testThrowsWhenTheAssetHasNoVideoTrack() = runTest {
        val audioFile = TestVideoWriter.writeAudioOnlyFile()
        try {
            val sampler = VideoFrameSampler()

            try {
                withContext(Dispatchers.Main) {
                    sampler.sampleFrames(AVURLAsset(url = audioFile)) { frame ->
                        fail("handler ran for frame ${frame.frameIndex} on an asset with no video track")
                    }
                }
                fail("expected sampleFrames to throw for an asset with no video track")
            } catch (error: PoseError) {
                assertTrue("expected VideoLoadFailed, got $error", error is PoseError.VideoLoadFailed)
            }
        } finally {
            audioFile.delete()
        }
    }
}

private class Timestamps {
    private val recorded = mutableListOf<TimeInterval>()

    val values: List<TimeInterval>
        get() = synchronized(recorded) { recorded.toList() }

    fun append(value: TimeInterval) {
        synchronized(recorded) { recorded.add(value) }
    }
}

private data class RenderedFrame(
    val frameIndex: Int,
    val size: CGSize,
    val renderSize: CGSize,
    val darkestChannelValue: Int,
)

private class RenderedFrames {
    private val recorded = mutableListOf<RenderedFrame>()

    val values: List<RenderedFrame>
        get() = synchronized(recorded) { recorded.toList() }

    fun append(value: RenderedFrame) {
        synchronized(recorded) { recorded.add(value) }
    }
}

/**
 * Smallest red, green or blue value anywhere in a frame, ignoring a 2px border where scaling blends the content's
 * edge. Alpha is skipped.
 */
private fun darkestChannelValue(pixelBuffer: PixelBuffer): Int {
    val inset = 2
    var darkest = 255
    for (y in inset until pixelBuffer.height - inset) {
        for (x in inset until pixelBuffer.width - inset) {
            val argb = pixelBuffer.argb(x, y)
            darkest = minOf(darkest, (argb shr 16) and 0xFF, (argb shr 8) and 0xFF, argb and 0xFF)
        }
    }
    return darkest
}

/**
 * Lets a test pause the sampler's decode loop at the first kept frame and resume it after cancelling, so the
 * assertion is about the loop's cancellation check rather than about timing.
 */
private class FrameHandshake {
    private val arrival = CompletableDeferred<Unit>()
    private val released = CompletableDeferred<Unit>()

    fun arrive() {
        arrival.complete(Unit)
    }

    suspend fun waitForArrival() {
        arrival.await()
    }

    fun release() {
        released.complete(Unit)
    }

    suspend fun waitForRelease() {
        released.await()
    }
}
