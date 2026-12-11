package com.hoiekim.turnip.processing

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.hoiekim.turnip.media.AVURLAsset
import com.hoiekim.turnip.media.SelectedVideo
import com.hoiekim.turnip.pose.TestVideoWriter
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * `ProcessingPipeline.run()`'s error path and the progress denominator, against real files. The happy path (the
 * crop-space test) lives in the JVM `ProcessingPipelineRunTests`.
 */
@RunWith(AndroidJUnit4::class)
class ProcessingPipelineRunCoverageTests {
    /**
     * `run()` must surface a typed error for an asset with no video track, not a decoding failure from deeper in the
     * stack. The default sampler is never reached — the guard throws before the first frame — and the default
     * inference factory is never built, so this needs no model and no scripted sampler.
     */
    @Test
    fun testRunThrowsAssetHasNoVideoTrackForAudioOnlyAsset() = runTest {
        val audioURL = TestVideoWriter.writeAudioOnlyFile()
        try {
            val pipeline = ProcessingPipeline()
            val video = SelectedVideo(assetIdentifier = "test", asset = AVURLAsset(audioURL), duration = 1.0)

            val error = runCatching { pipeline.run(video) {} }.exceptionOrNull()

            assertNotNull("expected run to throw for an asset with no video track", error)
            assertTrue("expected assetHasNoVideoTrack, got $error", error is ProcessingError.AssetHasNoVideoTrack)
        } finally {
            audioURL.delete()
        }
    }

    /**
     * The progress denominator is an estimate, not a count of decoded frames: 30 frames at 30 fps with the
     * pipeline's stride of 3 keeps frames 0, 3, …, 27 — ten, not thirty. This pins `estimatedSampledFrames` against a
     * real track; the pure `sampledFrameCount` rounding already has its own tests.
     */
    @Test
    fun testEstimatedSampledFramesMatchesTheSamplerKeptCount() = runTest {
        val videoURL = TestVideoWriter.writeTestVideo(frameCount = 30, width = 64, height = 64, fps = 30)
        try {
            val asset = AVURLAsset(videoURL)
            val track = MediaVideoAssetLoader().loadVideoTrack(asset)
                ?: throw AssertionError("the fixture video has no video track")

            val estimated = ProcessingPipeline.estimatedSampledFrames(track)
            assertEquals("30 frames at stride 3 keep 10, not 30", 10, estimated)
        } finally {
            videoURL.delete()
        }
    }
}
