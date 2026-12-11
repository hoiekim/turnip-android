package com.hoiekim.turnip.trickdetection

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.hoiekim.turnip.clipeditor.ClipEditorStage
import com.hoiekim.turnip.clipeditor.FollowCrop
import com.hoiekim.turnip.clipeditor.FollowFraming
import com.hoiekim.turnip.clipeditor.FollowKeyframe
import com.hoiekim.turnip.foundation.CGAffineTransform
import com.hoiekim.turnip.foundation.CGPoint
import com.hoiekim.turnip.foundation.CGRect
import com.hoiekim.turnip.foundation.CGSize
import com.hoiekim.turnip.foundation.CMTime
import com.hoiekim.turnip.foundation.uuidString
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID
import kotlin.time.Duration.Companion.minutes

/**
 * The exporter cases that need a real movie: a real export through Media3 `Transformer`, and a real variable-frame-rate
 * movie's timing as the platform reads it. The rest of iOS's `ClipExporterTests` runs on the JVM, in the unit test
 * source set's class of the same name.
 */
@RunWith(AndroidJUnit4::class)
class ClipExporterTests {
    private val context: Context = ApplicationProvider.getApplicationContext()

    /**
     * Writes a synthetic test movie: the pose part's `TestVideoWriter.writeTestVideo(...)`, which isn't in this tree
     * yet. Every call here goes through this one function so that wiring it to the real helper when the parts merge is
     * a one-line change.
     */
    @Suppress("UNUSED_PARAMETER")
    private suspend fun writeTestVideo(
        frameCount: Int,
        width: Int,
        height: Int,
        fps: Int,
        frameTimes: List<CMTime>? = null,
    ): File = TODO("TestVideoWriter.writeTestVideo(...) from the pose part")

    /** A file's URI as the exporter takes its source. */
    private fun assetUri(file: File): String = Uri.fromFile(file).toString()

    /** The size a movie displays at: its encoded size turned upright by its rotation. */
    private fun displayedSize(file: File): CGSize {
        val track = SourceTracks.load(context, assetUri(file)).video
        assertNotNull("no video track in ${file.name}", track)
        val upright = CGRect(CGPoint.zero, track!!.naturalSize).applying(track.preferredTransform)
        return CGSize(upright.width, upright.height)
    }

    /** A real export of a full-frame clip at each end of the shapes the editor allows writes a movie of that shape. */
    @Test
    fun testAnExportAtEitherExtremeShapeWritesThatShape() = runTest(timeout = 2.minutes) {
        val url = writeTestVideo(frameCount = 30, width = 64, height = 36, fps = 30)
        val directory = File(context.cacheDir, UUID.randomUUID().uuidString)
        directory.mkdirs()
        try {
            val expected = listOf(
                ClipEditorStage.aspectRatioRange.start to CGSize(width = 64.0, height = 128.0),
                ClipEditorStage.aspectRatioRange.endInclusive to CGSize(width = 72.0, height = 36.0),
            )
            for ((index, pair) in expected.withIndex()) {
                val (ratio, size) = pair
                val crop = FollowCrop(
                    keyframes = listOf(
                        FollowKeyframe(time = 0.1, center = CGPoint(24.0, 18.0), scale = 1.5),
                        FollowKeyframe(time = 0.8, center = CGPoint(40.0, 18.0), scale = 1.5),
                    ),
                    resting = FollowFraming(center = CGPoint(32.0, 18.0), scale = 1.0, rotationRadians = 0.0),
                    isAutoFollow = false,
                    aspectRatio = ratio,
                )
                val spec = ClipSpec(
                    window = TrickWindow(startTime = 0.0, endTime = 1.0),
                    cropRect = NormalizedRect(minX = 0f, maxX = 1f, minY = 0f, maxY = 1f),
                    followCrop = crop,
                )

                val exported = ClipExporter(context).export(
                    spec = spec,
                    asset = assetUri(url),
                    directory = directory,
                    fileName = "shape-$index.mov",
                )

                // Media3 may write a portrait frame on its side with a rotation, so the shape is read as displayed.
                assertEquals("$ratio", size, displayedSize(exported.fileURL))
            }
        } finally {
            url.delete()
            directory.deleteRecursively()
        }
    }

    /**
     * The same as the JVM test's stop check on a real variable-frame-rate movie, timed as the platform reads it: frames
     * a sixtieth and a twentieth of a second apart in turn, thirty a second on average.
     */
    @Test
    fun testAVariableFrameRateTakesStopsLandOnItsFrames() = runTest(timeout = 2.minutes) {
        val times = mutableListOf<CMTime>()
        var value = 0L
        for (index in 0 until 180) {
            times.add(CMTime(value, 600))
            value += if (index % 2 == 0) 10 else 30
        }
        val url = writeTestVideo(frameCount = times.size, width = 64, height = 36, fps = 30, frameTimes = times)
        try {
            val track = SourceTracks.load(context, assetUri(url)).video
            assertNotNull(track)
            val nominal = track!!.nominalFrameRate
            val minFrameDuration = track.minFrameDuration
            val trackRange = track.timeRange
            assertTrue(
                "the fixture's shortest frame is shorter than its nominal rate's",
                minFrameDuration.seconds < 1 / nominal.toDouble() - 0.005,
            )
            val size = CGSize(width = 64.0, height = 36.0)
            val cropRect = NormalizedRect(minX = 0.3f, maxX = 0.3f + 20.25f / 64, minY = 0f, maxY = 1f)
            val still = ClipExportTransform.make(
                cropRect = cropRect,
                naturalSize = size,
                preferredTransform = CGAffineTransform.identity,
            )
            assertNotNull(still)
            val crop = FollowCrop(
                keyframes = listOf(
                    FollowKeyframe(time = 1.0, center = CGPoint(16.0, 18.0), scale = 1.0, rotationRadians = 0.0),
                    FollowKeyframe(time = 4.0, center = CGPoint(48.0, 18.0), scale = 1.5, rotationRadians = 0.4),
                ),
                resting = FollowFraming(center = CGPoint(32.0, 18.0), scale = 1.0, rotationRadians = 0.0),
                isAutoFollow = false,
            )
            val spec = ClipSpec(
                window = TrickWindow(startTime = 0.0, endTime = 5.0),
                cropRect = cropRect,
                followCrop = crop,
            )
            val frameRate = ClipExporter.exportFrameRate(
                nominalFrameRate = nominal,
                minFrameDuration = minFrameDuration,
            )

            val transform = ClipExporter.renderTransform(
                spec = spec,
                staticTransform = still!!,
                videoRange = trackRange,
                frameRate = frameRate,
                minFrameDuration = minFrameDuration,
                naturalSize = size,
                preferredTransform = CGAffineTransform.identity,
            )
            val composition = transform.makeVideoComposition(
                duration = trackRange.duration,
                frameRate = frameRate,
                minFrameDuration = minFrameDuration,
            )

            assertEquals(minFrameDuration, composition.frameDuration)
            assertEveryFrameLandsOnAStop(composition, trackRange.duration, "variable-frame-rate movie")
        } finally {
            url.delete()
        }
    }

    /**
     * Every frame the composition renders, on its own frame grid, lands exactly on one of the moving crop's stops: at
     * a ramp's end points, or inside a hold whose two ends are the same. The JVM test source set's copy, which this
     * source set can't see.
     */
    private fun assertEveryFrameLandsOnAStop(composition: ClipVideoComposition, duration: CMTime, message: String) {
        var movingFrames = 0
        var index = 0
        while (true) {
            val time = composition.frameDuration * index
            if (time >= duration) break
            val ramp = composition.getTransformRamp(time)
            assertNotNull("$message: no ramp at ${time.seconds}", ramp)
            val range = ramp!!.timeRange
            val onAnEnd = range.start == time || range.end == time
            if (ramp.start != ramp.end) {
                movingFrames += 1
                assertTrue(
                    "$message: the frame at ${time.seconds} s falls inside the ramp ${range.start.seconds}" +
                        "–${range.end.seconds} s",
                    onAnEnd,
                )
            }
            index += 1
        }
        assertTrue("$message: the crop never moved", movingFrames > 10)
    }
}
