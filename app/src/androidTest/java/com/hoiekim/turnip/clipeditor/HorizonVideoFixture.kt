package com.hoiekim.turnip.clipeditor

import android.media.Image
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import androidx.test.platform.app.InstrumentationRegistry
import com.hoiekim.turnip.foundation.CGAffineTransform
import com.hoiekim.turnip.foundation.CGPoint
import com.hoiekim.turnip.foundation.CGRect
import com.hoiekim.turnip.foundation.TimeInterval
import com.hoiekim.turnip.pose.TestRollTrackWriter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Synthetic horizons for the leveling tests: a blue sky over dark ground, the boundary through the frame's center
 * tilted by `tilt` in the screen convention — y down, positive clockwise, so the right end of a positive-tilt horizon
 * sits lower on screen. Each side shades with its distance from the horizon, and the detector reads this scene within
 * an eighth of a degree for tilts of a few degrees either way (the range a handheld clip's roll lives in).
 *
 * The device half of the JVM tests' `HorizonVideoFixture` (which draws the image the detector tests read), with its
 * own copy of [pixel]: the two source sets don't share code.
 */
object HorizonVideoFixture {
    /**
     * The tilt the fixtures use: clearly off level, clearly one-sided, so a sign error can't pass as a rounding one —
     * and inside the range the detector reads reliably.
     */
    const val tilt = 5.0 * PI / 180

    /** The pixel at (`x`, `y`), y down from the top, as BGRA bytes in that order. */
    fun pixel(x: Int, y: Int, width: Int, height: Int, tilt: Double): IntArray {
        // Signed distance from the horizon, positive below it.
        val dx = x.toDouble() - width.toDouble() / 2
        val dy = y.toDouble() - height.toDouble() / 2
        val distance = -dx * sin(tilt) + dy * cos(tilt)
        val depth = min(1.0, abs(distance) / max(height, 1).toDouble())
        if (distance < 0) {
            return intArrayOf(230, (170 + 30 * depth).toInt(), (120 + 60 * depth).toInt(), 255)
        }
        return intArrayOf((50 - 20 * depth).toInt(), (110 - 30 * depth).toInt(), (90 - 30 * depth).toInt(), 255)
    }

    /**
     * Writes a one-second H.264 movie of the tilted horizon to the app's cache. `width`/`height` are the *encoded*
     * frame's; with a `transform` (a quarter turn, written as the track's orientation hint), the horizon is drawn so
     * that it shows at `tilt` once the track is uprighted through it — a portrait recording stored on its side, the way
     * phones store them.
     *
     * `rollSamples`, when given, become a [com.hoiekim.turnip.media.RollTrack] metadata track, one sample per
     * (time, tilt), like the one the in-app camera writes.
     */
    suspend fun write(
        tilt: Double,
        width: Int,
        height: Int,
        transform: CGAffineTransform = CGAffineTransform.identity,
        fps: Int = 30,
        rollSamples: List<Pair<TimeInterval, Double>>? = null,
    ): File = withContext(Dispatchers.IO) {
        val directory = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
        val file = File.createTempFile("HorizonVideoFixture-", ".mp4", directory)
        // The displayed frame: the encoded rect's corners through the transform. Encoded pixels map into it so the
        // horizon can be drawn in displayed space.
        val displayed = CGRect(0.0, 0.0, width.toDouble(), height.toDouble()).applying(transform)
        val toDisplayed = transform.concatenating(CGAffineTransform.translation(-displayed.minX, -displayed.minY))
        val displayedWidth = abs(displayed.width).roundToInt()
        val displayedHeight = abs(displayed.height).roundToInt()
        val rotation = ((Math.toDegrees(atan2(transform.b, transform.a)) / 90).roundToInt() * 90 + 360) % 360
        writeMovie(
            file,
            width = width,
            height = height,
            fps = fps,
            rotationDegrees = rotation,
            rollSamples = rollSamples,
        ) { x, y ->
            val shown = CGPoint(x.toDouble() + 0.5, y.toDouble() + 0.5).applying(toDisplayed)
            pixel(
                x = shown.x.toInt(),
                y = shown.y.toInt(),
                width = displayedWidth,
                height = displayedHeight,
                tilt = tilt,
            )
        }
        file
    }

    /**
     * Encodes `fps` frames, one second, of `width`x`height` pixels whose BGRA colors `pixel` gives for each encoded
     * (x, y), through the device's H.264 encoder into an MP4 with the orientation hint `rotationDegrees`.
     */
    private fun writeMovie(
        file: File,
        width: Int,
        height: Int,
        fps: Int,
        rotationDegrees: Int,
        rollSamples: List<Pair<TimeInterval, Double>>?,
        pixel: (Int, Int) -> IntArray,
    ) {
        val yuv = yuvFrame(width, height, pixel)
        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
            setInteger(MediaFormat.KEY_BIT_RATE, 2_000_000)
            setInteger(MediaFormat.KEY_FRAME_RATE, fps)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        }
        val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        val muxer = MediaMuxer(file.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        try {
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()
            muxer.setOrientationHint(rotationDegrees)
            val info = MediaCodec.BufferInfo()
            var track = -1
            var rollTrack: TestRollTrackWriter? = null
            var frameIndex = 0
            var inputDone = false
            var outputDone = false
            while (!outputDone) {
                if (!inputDone) {
                    val index = codec.dequeueInputBuffer(10_000)
                    if (index >= 0) {
                        val presentationUs = frameIndex * 1_000_000L / fps
                        if (frameIndex == fps) {
                            codec.queueInputBuffer(index, 0, 0, presentationUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            fillImage(checkNotNull(codec.getInputImage(index)), yuv, width, height)
                            codec.queueInputBuffer(index, 0, width * height * 3 / 2, presentationUs, 0)
                            frameIndex += 1
                        }
                    }
                }
                val output = codec.dequeueOutputBuffer(info, 10_000)
                if (output == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    track = muxer.addTrack(codec.outputFormat)
                    if (rollSamples != null) rollTrack = TestRollTrackWriter.add(muxer)
                    muxer.start()
                } else if (output >= 0) {
                    val buffer = checkNotNull(codec.getOutputBuffer(output))
                    val isConfig = info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
                    if (!isConfig && info.size > 0 && track >= 0) {
                        buffer.position(info.offset)
                        buffer.limit(info.offset + info.size)
                        muxer.writeSampleData(track, buffer, info)
                    }
                    codec.releaseOutputBuffer(output, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                }
            }
            if (rollSamples != null) checkNotNull(rollTrack).append(rollSamples, muxer)
            codec.stop()
            muxer.stop()
        } finally {
            codec.release()
            muxer.release()
        }
    }

    /** One frame's Y, U and V planes, full-size luma and 2x2-subsampled chroma, BT.601 limited range. */
    private class YuvFrame(val y: ByteArray, val u: ByteArray, val v: ByteArray)

    private fun yuvFrame(width: Int, height: Int, pixel: (Int, Int) -> IntArray): YuvFrame {
        val luma = ByteArray(width * height)
        val chromaWidth = (width + 1) / 2
        val chromaHeight = (height + 1) / 2
        val u = ByteArray(chromaWidth * chromaHeight)
        val v = ByteArray(chromaWidth * chromaHeight)
        for (y in 0 until height) {
            for (x in 0 until width) {
                val bgra = pixel(x, y)
                val blue = bgra[0]
                val green = bgra[1]
                val red = bgra[2]
                luma[y * width + x] = (((66 * red + 129 * green + 25 * blue + 128) shr 8) + 16).toByte()
                if (x % 2 == 0 && y % 2 == 0) {
                    val index = (y / 2) * chromaWidth + x / 2
                    u[index] = (((-38 * red - 74 * green + 112 * blue + 128) shr 8) + 128).toByte()
                    v[index] = (((112 * red - 94 * green - 18 * blue + 128) shr 8) + 128).toByte()
                }
            }
        }
        return YuvFrame(luma, u, v)
    }

    /** Copies `frame` into the encoder's input image, whatever its planes' strides. */
    private fun fillImage(image: Image, frame: YuvFrame, width: Int, height: Int) {
        val chromaWidth = (width + 1) / 2
        val chromaHeight = (height + 1) / 2
        copyPlane(image.planes[0], frame.y, width, height)
        copyPlane(image.planes[1], frame.u, chromaWidth, chromaHeight)
        copyPlane(image.planes[2], frame.v, chromaWidth, chromaHeight)
    }

    private fun copyPlane(plane: Image.Plane, source: ByteArray, width: Int, height: Int) {
        val buffer = plane.buffer
        for (row in 0 until height) {
            for (column in 0 until width) {
                buffer.put(row * plane.rowStride + column * plane.pixelStride, source[row * width + column])
            }
        }
    }
}
