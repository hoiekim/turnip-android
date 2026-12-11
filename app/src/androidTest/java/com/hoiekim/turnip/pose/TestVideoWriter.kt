package com.hoiekim.turnip.pose

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import androidx.test.platform.app.InstrumentationRegistry
import com.hoiekim.turnip.foundation.AppDirectories
import com.hoiekim.turnip.foundation.AppEnvironment
import com.hoiekim.turnip.foundation.CGAffineTransform
import com.hoiekim.turnip.foundation.CMTime
import com.hoiekim.turnip.foundation.TimeInterval
import com.hoiekim.turnip.media.RollTrack
import com.hoiekim.turnip.media.VideoTrackGeometry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import kotlin.math.roundToInt

/**
 * Writes tiny H.264 movies so tests have something real to decode through `MediaExtractor` + `MediaCodec` (bundling
 * fixture files would be larger and opaque). Shared by the sampler tests and the pipeline regression tests.
 *
 * Encodes with the device's AVC encoder (`MediaCodec`) and muxes with `MediaMuxer` into an MP4 — AVAssetWriter's
 * roles on iOS, where the movies are QuickTime files.
 */
object TestVideoWriter {
    private const val TIMEOUT_US = 10_000L

    /** How many empty polls the drain waits through for the encoder's end of stream: five seconds. */
    private const val MAX_IDLE_POLLS = 500
    private const val BIT_RATE = 2_000_000

    /**
     * Writes a [frameCount]-frame solid-colour movie. [transform] is written as the track's orientation — e.g. a 90°
     * rotation to mimic a phone portrait recording stored as landscape-encoded frames; an MP4 carries only the
     * rotation's quarter turn ([VideoTrackGeometry.rotationDegrees]), not the transform's translation, so a bare
     * rotation and a camera-shaped one write the same file. [rollSamples], when given, become a [RollTrack] metadata
     * track like the one the in-app camera writes, one sample per (time, tilt). [frameTimes], when given, are the
     * frames' presentation times in place of [fps]'s even grid — a variable-frame-rate take.
     */
    suspend fun writeTestVideo(
        frameCount: Int,
        width: Int,
        height: Int,
        fps: Int,
        transform: CGAffineTransform = CGAffineTransform.identity,
        rollSamples: List<Pair<TimeInterval, Double>>? = null,
        frameTimes: List<CMTime>? = null,
    ): File = withContext(Dispatchers.IO) {
        ensureEnvironment()
        val file = AppDirectories.temporary.resolve("TestVideoWriter-${UUID.randomUUID()}.mp4")
        val presentationTimes = frameTimes?.map { it.microseconds }
            ?: (0 until frameCount).map { CMTime(it.toLong(), fps).microseconds }

        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
            setInteger(MediaFormat.KEY_BIT_RATE, BIT_RATE)
            setInteger(MediaFormat.KEY_FRAME_RATE, if (fps > 0) fps else 30)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        }
        val encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        val muxer = MediaMuxer(file.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        val output = EncodedOutput(encoder, muxer, withRollTrack = rollSamples != null)
        var succeeded = false
        try {
            muxer.setOrientationHint(VideoTrackGeometry.rotationDegrees(transform))
            encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            encoder.start()

            presentationTimes.forEachIndexed { frameIndex, presentationTimeUs ->
                currentCoroutineContext().ensureActive()
                val inputIndex = output.dequeueInput()
                // The capacity first: asking for the buffer after the image would invalidate the image.
                val capacity = checkNotNull(encoder.getInputBuffer(inputIndex)).capacity()
                val image = checkNotNull(encoder.getInputImage(inputIndex)) { "The encoder takes no YUV images" }
                // Vary the fill per frame so the encoder emits real (non-skipped) frames.
                fillGray(image, frameIndex * 20 % 255)
                encoder.queueInputBuffer(inputIndex, 0, capacity, presentationTimeUs, 0)
                output.drain(endOfStream = false)
            }
            val endIndex = output.dequeueInput()
            encoder.queueInputBuffer(
                endIndex,
                0,
                0,
                presentationTimes.lastOrNull() ?: 0L,
                MediaCodec.BUFFER_FLAG_END_OF_STREAM,
            )
            output.drain(endOfStream = true)

            val rollTrack = output.rollTrack
            if (rollTrack != null && rollSamples != null) {
                rollTrack.append(rollSamples, muxer)
            }
            check(output.isMuxerStarted) { "The encoder produced no frames" }
            muxer.stop()
            succeeded = true
        } finally {
            runCatching { encoder.stop() }
            encoder.release()
            runCatching { muxer.release() }
            if (!succeeded) file.delete()
        }
        file
    }

    /** Writes a short silent WAV: an asset with an audio track and no video track. */
    fun writeAudioOnlyFile(): File {
        ensureEnvironment()
        val file = AppDirectories.temporary.resolve("TestVideoWriter-audio-${UUID.randomUUID()}.wav")
        val sampleRate = 44_100
        val frameCount = 4_410
        val bytesPerFrame = 2 // 16-bit mono
        val dataBytes = frameCount * bytesPerFrame
        val header = ByteBuffer.allocate(WAV_HEADER_BYTES).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray(Charsets.US_ASCII))
            putInt(WAV_HEADER_BYTES - 8 + dataBytes)
            put("WAVE".toByteArray(Charsets.US_ASCII))
            put("fmt ".toByteArray(Charsets.US_ASCII))
            putInt(16) // PCM format chunk size
            putShort(1) // PCM
            putShort(1) // mono
            putInt(sampleRate)
            putInt(sampleRate * bytesPerFrame)
            putShort(bytesPerFrame.toShort())
            putShort(16) // bits per sample
            put("data".toByteArray(Charsets.US_ASCII))
            putInt(dataBytes)
        }
        file.writeBytes(header.array() + ByteArray(dataBytes))
        return file
    }

    private const val WAV_HEADER_BYTES = 44

    /** The app's process installs the environment; a test run that reaches here first installs it the same way. */
    private fun ensureEnvironment() {
        if (!AppEnvironment.isInstalled) {
            AppEnvironment.install(InstrumentationRegistry.getInstrumentation().targetContext)
        }
    }

    /**
     * Fills [image] with the gray a 32BGRA buffer of [value] in every byte shows: video-range luma for it, neutral
     * chroma.
     */
    private fun fillGray(image: android.media.Image, value: Int) {
        val luma = (16 + 219 * value / 255.0).roundToInt()
        image.planes.forEachIndexed { index, plane ->
            val sample = (if (index == 0) luma else 128).toByte()
            val planeWidth = if (index == 0) image.width else (image.width + 1) / 2
            val planeHeight = if (index == 0) image.height else (image.height + 1) / 2
            val buffer = plane.buffer
            for (row in 0 until planeHeight) {
                for (col in 0 until planeWidth) {
                    buffer.put(row * plane.rowStride + col * plane.pixelStride, sample)
                }
            }
        }
    }

    /**
     * The encoder's output side: starts the muxer once the encoder reports its format (adding the roll track then,
     * when asked, since every track goes in before the muxer starts) and writes each encoded frame.
     */
    private class EncodedOutput(
        private val encoder: MediaCodec,
        private val muxer: MediaMuxer,
        private val withRollTrack: Boolean,
    ) {
        private val info = MediaCodec.BufferInfo()
        private var videoTrack = -1
        var rollTrack: TestRollTrackWriter? = null
            private set
        var isMuxerStarted = false
            private set

        /** An input buffer, draining output while the encoder has none free. */
        fun dequeueInput(): Int {
            var idlePolls = 0
            while (true) {
                val index = encoder.dequeueInputBuffer(TIMEOUT_US)
                if (index >= 0) return index
                drain(endOfStream = false)
                idlePolls += 1
                check(idlePolls <= MAX_IDLE_POLLS) { "The encoder stopped taking input" }
            }
        }

        /** Writes what the encoder has ready; with [endOfStream], waits for and writes everything up to its end. */
        fun drain(endOfStream: Boolean) {
            var idlePolls = 0
            while (true) {
                val index = encoder.dequeueOutputBuffer(info, if (endOfStream) TIMEOUT_US else 0)
                when {
                    index == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                        if (!endOfStream) return
                        idlePolls += 1
                        check(idlePolls <= MAX_IDLE_POLLS) { "The encoder never finished its stream" }
                    }
                    index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        check(!isMuxerStarted) { "The encoder changed its format twice" }
                        videoTrack = muxer.addTrack(encoder.outputFormat)
                        if (withRollTrack) rollTrack = TestRollTrackWriter.add(muxer)
                        muxer.start()
                        isMuxerStarted = true
                    }
                    index >= 0 -> {
                        idlePolls = 0
                        val buffer = checkNotNull(encoder.getOutputBuffer(index))
                        // The codec config (SPS/PPS) travels in the track format the muxer already has.
                        val isConfig = info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
                        if (info.size > 0 && !isConfig) {
                            check(isMuxerStarted) { "The encoder produced a frame before its format" }
                            buffer.position(info.offset)
                            buffer.limit(info.offset + info.size)
                            muxer.writeSampleData(videoTrack, buffer, info)
                        }
                        encoder.releaseOutputBuffer(index, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
                    }
                }
            }
        }
    }
}

/**
 * A [RollTrack] metadata track on a test movie's muxer: the same format and timed samples the in-app camera's
 * recorder writes, so the reader is tested against a file shaped like a real take. Added with [add] after the video
 * track and before the muxer starts (`MediaMuxer` takes no track once started); samples are appended after the video
 * frames, before the muxer stops.
 */
class TestRollTrackWriter private constructor(
    /** The muxer's index for the track. */
    val trackIndex: Int,
) {
    /** Appends [samples] in the order given (they must be in time order). */
    fun append(samples: List<Pair<TimeInterval, Double>>, writer: MediaMuxer) {
        for ((time, tilt) in samples) {
            val group = RollTrack.timedGroup(tilt = tilt, start = CMTime.of(time, 600))
            RollTrack.write(group, writer, trackIndex)
        }
    }

    companion object {
        fun add(writer: MediaMuxer): TestRollTrackWriter =
            TestRollTrackWriter(writer.addTrack(RollTrack.makeFormatDescription()))
    }
}
