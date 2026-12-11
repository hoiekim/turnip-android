package com.hoiekim.turnip.pose

import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import com.hoiekim.turnip.cliplist.ClipThumbnailLoader
import com.hoiekim.turnip.foundation.CGPoint
import com.hoiekim.turnip.foundation.CGSize
import com.hoiekim.turnip.foundation.TimeInterval
import com.hoiekim.turnip.media.AVAsset
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlin.math.max
import kotlin.math.roundToLong

/**
 * Reads the colour of the top a person wears from the video, where their pose puts their torso: what Clip List's
 * shirt colour filter compares clips by (`docs/UIUX.md` § "Clip List").
 *
 * Its reading is a suspend function that decodes on [Dispatchers.IO], so it runs off the main thread when the UI
 * awaits it. Every frame is read on the device, and nothing read is kept past the screen.
 */
class TorsoColorReader {
    /**
     * The colour of the top in [samples] — each channel's median over every reading point of every frame that
     * decodes (`LabColor.median`) — or `null` when no frame decodes or no point lands inside one. Returns `null`
     * once cancelled.
     *
     * Frames are decoded upright (`MediaMetadataRetriever` applies the track's rotation, as
     * `appliesPreferredTrackTransform` does), since the keypoints are normalized in display orientation, and at
     * their exact time: a frame a moment off has the person somewhere else.
     */
    suspend fun color(samples: List<TorsoSample>, asset: AVAsset): LabColor? {
        if (samples.isEmpty()) return null
        return withContext(Dispatchers.IO) {
            val retriever = try {
                asset.makeMetadataRetriever()
            } catch (_: Exception) {
                return@withContext null
            }
            try {
                val readings = mutableListOf<LabColor>()
                for (sample in samples) {
                    if (!currentCoroutineContext().isActive) return@withContext null
                    val image = image(sample.timestamp, retriever) ?: continue
                    readings += colors(image, sample.readingPoints)
                }
                if (!currentCoroutineContext().isActive) return@withContext null
                LabColor.median(readings)
            } finally {
                retriever.release()
            }
        }
    }

    companion object {
        /**
         * Bounds the decoded frame on both sides, whichever way the video is turned. Enough for a far athlete's torso
         * to span a few dozen pixels; the readings are a grid of single pixels, so a larger frame would cost decoding
         * and read no better.
         */
        val maximumSize = CGSize(480.0, 480.0)

        /**
         * The frame at [time], exactly, or within `ClipThumbnailLoader.fallbackSeekTolerance` where the exact frame
         * won't decode: the retriever is asked again a moment earlier, which lands on a frame inside the tolerance.
         */
        private suspend fun image(time: TimeInterval, retriever: MediaMetadataRetriever): PixelBuffer? {
            frame(time, retriever)?.let { return it }
            if (!currentCoroutineContext().isActive) return null
            val earlier = max(0.0, time - ClipThumbnailLoader.fallbackSeekTolerance.seconds)
            return frame(earlier, retriever)
        }

        private fun frame(time: TimeInterval, retriever: MediaMetadataRetriever): PixelBuffer? {
            val bitmap = try {
                retriever.getScaledFrameAtTime(
                    (time * MICROSECONDS_PER_SECOND).roundToLong(),
                    MediaMetadataRetriever.OPTION_CLOSEST,
                    maximumSize.width.toInt(),
                    maximumSize.height.toInt(),
                )
            } catch (_: RuntimeException) {
                null
            } ?: return null
            val argb =
                if (bitmap.config == Bitmap.Config.ARGB_8888) bitmap else bitmap.copy(Bitmap.Config.ARGB_8888, false)
            return try {
                PixelBuffer.copying(argb)
            } finally {
                if (argb !== bitmap) argb.recycle()
                bitmap.recycle()
            }
        }

        /**
         * The colour of [image] at each of [points], normalized to the image (y down from the top), in sRGB. Points
         * outside the image are skipped.
         */
        fun colors(image: PixelBuffer, points: List<CGPoint>): List<LabColor> {
            val width = image.width
            val height = image.height
            // A pixel buffer's first row in memory is the top of the picture, as a bitmap context's is.
            return points.mapNotNull { point ->
                if (!(point.x >= 0 && point.x < 1 && point.y >= 0 && point.y < 1)) return@mapNotNull null
                val argb = image.argb((point.x * width).toInt(), (point.y * height).toInt())
                LabColor.red(
                    red = ((argb shr 16) and 0xFF) / 255f,
                    green = ((argb shr 8) and 0xFF) / 255f,
                    blue = (argb and 0xFF) / 255f,
                )
            }
        }

        private const val MICROSECONDS_PER_SECOND = 1_000_000.0
    }
}
