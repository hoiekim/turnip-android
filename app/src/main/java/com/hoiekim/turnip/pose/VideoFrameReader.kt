package com.hoiekim.turnip.pose

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import com.hoiekim.turnip.media.AVAssetTrack

/**
 * `AVAssetReader` with an `AVAssetReaderVideoCompositionOutput`, for `VideoFrameSampler`: decodes one video track
 * with `MediaExtractor` + a `MediaCodec` decoder (hardware where the device has one) into `ByteBuffer`/`Image`
 * output, and hands frames over one at a time, in presentation order, from [nextFrame] — `copyNextSampleBuffer`'s
 * shape, so the sampler's loops read as on iOS.
 *
 * Reads frames presented in `[startUs, endUs)`: decoding starts at the sync frame before [startUs] and drops what
 * comes before it, and the first frame at or past [endUs] ends the read. A failure ends it too and is kept in
 * [error] — `AVAssetReader.status == .failed`.
 *
 * Blocking; used from an IO dispatcher. Not thread-safe.
 */
internal class VideoFrameReader private constructor(
    private val track: AVAssetTrack,
    private val extractor: MediaExtractor,
    private val codec: MediaCodec,
    private val startUs: Long,
    private val endUs: Long?,
) {
    /** Why the read stopped early, when it failed. */
    var error: Throwable? = null
        private set

    private val info = MediaCodec.BufferInfo()
    private var outputFormat: MediaFormat? = null
    private var isInputDone = false
    private var isOutputDone = false
    private var isReleased = false

    /** The output buffer the last [Frame] reads, until it is copied or the next frame is asked for. */
    private var heldOutput = NO_BUFFER

    /** One decoded frame: valid until [uprightPixelBuffer] or the next [nextFrame]. */
    inner class Frame internal constructor(val presentationTimeUs: Long, private val outputIndex: Int) {
        /**
         * The frame uprighted by the track's rotation into a buffer of its own — the iOS composition's render through
         * the `preferredTransform` — and the decoder's buffer handed back. `null` when the frame can't be read.
         */
        fun uprightPixelBuffer(): PixelBuffer? {
            if (heldOutput != outputIndex) return null
            return try {
                copyUpright(outputIndex)
            } catch (e: IllegalStateException) {
                fail(e)
                null
            } catch (e: IllegalArgumentException) {
                fail(e)
                null
            } finally {
                releaseHeld()
            }
        }
    }

    /** The next frame in the range, or `null` at its end or on a failure ([error]). */
    fun nextFrame(): Frame? {
        releaseHeld()
        if (isOutputDone || isReleased || error != null) return null
        try {
            var idleTries = 0
            while (true) {
                feedInput()
                val index = codec.dequeueOutputBuffer(info, TIMEOUT_US)
                when {
                    index == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                        idleTries += 1
                        if (idleTries > MAX_IDLE_TRIES) {
                            fail(IllegalStateException("The video decoder stopped producing frames"))
                            return null
                        }
                    }
                    index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> outputFormat = codec.outputFormat
                    index < 0 -> Unit
                    else -> {
                        idleTries = 0
                        frame(index)?.let { return it }
                        if (isOutputDone) return null
                    }
                }
            }
        } catch (e: IllegalStateException) {
            // MediaCodec.CodecException is an IllegalStateException.
            fail(e)
            return null
        } catch (e: IllegalArgumentException) {
            fail(e)
            return null
        }
    }

    /** Stops the read and frees the decoder and the extractor. Idempotent. */
    fun cancelReading() {
        if (isReleased) return
        isReleased = true
        try {
            codec.stop()
        } catch (_: IllegalStateException) {
            // Already failed or stopped.
        }
        codec.release()
        extractor.release()
    }

    /** The decoded buffer at [index] as a frame in the range, or `null` (and the buffer back) when it isn't one. */
    private fun frame(index: Int): Frame? {
        val isEnd = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
        val presentationTimeUs = info.presentationTimeUs
        val isFrame = info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0
        if (isEnd) isOutputDone = true
        val pastEnd = endUs != null && presentationTimeUs >= endUs
        if (pastEnd) isOutputDone = true
        if (!isFrame || pastEnd || presentationTimeUs < startUs) {
            codec.releaseOutputBuffer(index, false)
            return null
        }
        heldOutput = index
        return Frame(presentationTimeUs, index)
    }

    /** Queues every compressed sample the decoder has room for, then end of stream once the track runs out. */
    private fun feedInput() {
        while (!isInputDone) {
            val index = codec.dequeueInputBuffer(0)
            if (index < 0) return
            val buffer = codec.getInputBuffer(index) ?: return
            val size = extractor.readSampleData(buffer, 0)
            if (size < 0) {
                codec.queueInputBuffer(index, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                isInputDone = true
            } else {
                codec.queueInputBuffer(index, 0, size, extractor.sampleTime, 0)
                extractor.advance()
            }
        }
    }

    private fun copyUpright(index: Int): PixelBuffer? {
        val format = outputFormat ?: codec.outputFormat
        val image = codec.getOutputImage(index)
        if (image != null) {
            return image.use {
                val (matrix, isFullRange) = yCbCrEncoding(format, it.height)
                val wrapped = PixelBuffer.wrapping(it, matrix, isFullRange)
                val crop = it.cropRect
                val valid = crop != null && !crop.isEmpty && crop.left >= 0 && crop.top >= 0 &&
                    crop.right <= it.width && crop.bottom <= it.height
                if (valid) {
                    wrapped.rotatedCopy(track.rotationDegrees, crop.left, crop.top, crop.width(), crop.height())
                } else {
                    wrapped.rotatedCopy(track.rotationDegrees)
                }
            }
        }
        return copyUprightFromBuffer(index, format)
    }

    /**
     * The frame from a decoder that hands over no `Image`: its raw buffer, in the two layouts such decoders use
     * (planar I420 and semi-planar NV12), with the stride, slice height and crop the output format reports.
     */
    private fun copyUprightFromBuffer(index: Int, format: MediaFormat): PixelBuffer? {
        val buffer = codec.getOutputBuffer(index)?.slice() ?: return null
        fun integer(key: String, fallback: Int): Int = if (format.containsKey(key)) format.getInteger(key) else fallback
        val width = integer(MediaFormat.KEY_WIDTH, 0)
        val height = integer(MediaFormat.KEY_HEIGHT, 0)
        if (width <= 0 || height <= 0) return null
        val stride = maxOf(integer(MediaFormat.KEY_STRIDE, width), width)
        val sliceHeight = maxOf(integer(MediaFormat.KEY_SLICE_HEIGHT, height), height)
        val chromaStart = stride * sliceHeight
        val (matrix, isFullRange) = yCbCrEncoding(format, height)
        val pixelFormat = if (isFullRange) PixelFormat.yCbCr420FullRange else PixelFormat.yCbCr420VideoRange
        val luma = PixelBuffer.Plane(buffer, 0, stride, 1)
        val planes = when (integer(MediaFormat.KEY_COLOR_FORMAT, 0)) {
            MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Planar -> {
                val chromaStride = stride / 2
                listOf(
                    luma,
                    PixelBuffer.Plane(buffer, chromaStart, chromaStride, 1),
                    PixelBuffer.Plane(buffer, chromaStart + chromaStride * (sliceHeight / 2), chromaStride, 1),
                )
            }
            MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420SemiPlanar -> listOf(
                luma,
                PixelBuffer.Plane(buffer, chromaStart, stride, 2),
                PixelBuffer.Plane(buffer, chromaStart + 1, stride, 2),
            )
            else -> return null
        }
        val wrapped = PixelBuffer(width, height, pixelFormat, planes, matrix)
        val left = integer(KEY_CROP_LEFT, 0)
        val top = integer(KEY_CROP_TOP, 0)
        val right = integer(KEY_CROP_RIGHT, width - 1)
        val bottom = integer(KEY_CROP_BOTTOM, height - 1)
        val valid = left in 0..right && top in 0..bottom && right < width && bottom < height
        return if (valid) {
            wrapped.rotatedCopy(track.rotationDegrees, left, top, right - left + 1, bottom - top + 1)
        } else {
            wrapped.rotatedCopy(track.rotationDegrees)
        }
    }

    private fun releaseHeld() {
        if (heldOutput == NO_BUFFER) return
        val index = heldOutput
        heldOutput = NO_BUFFER
        if (isReleased) return
        try {
            codec.releaseOutputBuffer(index, false)
        } catch (e: IllegalStateException) {
            fail(e)
        }
    }

    private fun fail(cause: Throwable) {
        if (error == null) error = cause
        isOutputDone = true
    }

    companion object {
        private const val NO_BUFFER = -1
        private const val TIMEOUT_US = 10_000L

        /** Ten seconds without a frame or a format change: a decoder that has stopped, not one that is slow. */
        private const val MAX_IDLE_TRIES = 1_000
        private const val KEY_CROP_LEFT = "crop-left"
        private const val KEY_CROP_TOP = "crop-top"
        private const val KEY_CROP_RIGHT = "crop-right"
        private const val KEY_CROP_BOTTOM = "crop-bottom"

        /**
         * A started reader over [track], for frames presented in `[startUs, endUs)` (from the start, to the end, when
         * null). Throws [PoseError.VideoLoadFailed] when the track can't be opened or no decoder takes it.
         */
        fun start(track: AVAssetTrack, startUs: Long? = null, endUs: Long? = null): VideoFrameReader {
            var extractor: MediaExtractor? = null
            var codec: MediaCodec? = null
            try {
                extractor = track.asset.makeExtractor()
                extractor.selectTrack(track.trackIndex)
                extractor.seekTo(maxOf(startUs ?: 0L, 0L), MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
                val format = extractor.getTrackFormat(track.trackIndex)
                format.setInteger(
                    MediaFormat.KEY_COLOR_FORMAT,
                    MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible,
                )
                codec = MediaCodec.createDecoderByType(track.mimeType)
                codec.configure(format, null, null, 0)
                codec.start()
                return VideoFrameReader(track, extractor, codec, startUs ?: Long.MIN_VALUE, endUs)
            } catch (e: Exception) {
                codec?.release()
                extractor?.release()
                throw PoseError.VideoLoadFailed(e)
            }
        }
    }
}
