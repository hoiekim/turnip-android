package com.hoiekim.turnip.cliplist

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import androidx.core.graphics.createBitmap
import com.hoiekim.turnip.clipeditor.ClipEditorViewModel
import com.hoiekim.turnip.clipeditor.CropAdjustment
import com.hoiekim.turnip.clipeditor.FollowCrop
import com.hoiekim.turnip.foundation.CGAffineTransform
import com.hoiekim.turnip.foundation.CGSize
import com.hoiekim.turnip.foundation.CMTime
import com.hoiekim.turnip.foundation.TimeInterval
import com.hoiekim.turnip.media.VideoTrackGeometry
import com.hoiekim.turnip.trickdetection.ClipExportTransform
import com.hoiekim.turnip.trickdetection.NormalizedRect
import com.hoiekim.turnip.trickdetection.TrickWindow
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.net.URI
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Builds the card thumbnails for `docs/UIUX.md` § "Clip List": the source frame at each trick window's midpoint,
 * cropped to where the clip's follow crop has the crop then, zoomed and turned about it, exactly as `ClipExporter`
 * renders it.
 *
 * One decode at a time, as the iOS actor runs them, and every decode off the main thread ([reader] decodes on
 * `Dispatchers.IO`): the review bar for this repo treats main-thread decoding as a regression.
 */
class ClipThumbnailLoader(private val reader: ClipAssetReader = MediaClipAssetReader()) {
    /** The actor's isolation: one thumbnail at a time, in the order asked. */
    private val isolation = Mutex()

    /**
     * Loads the thumbnail for [item] from [asset] — cropped to where [followCrop] has the crop at the thumbnail's own
     * moment, zoomed and turned about it, or without one to the clip's crop rect as it is.
     *
     * The frame comes upright and the track is described as upright ([ClipAssetReader]), so
     * `ClipExportTransform.make` composes an identity `preferredTransform` into `layerTransform`, the same as the
     * export path. `null` when the frame can't be decoded or the crop rect is degenerate; the card falls back to its
     * placeholder tile.
     *
     * Cooperative cancellation: cancellation is checked once, before the decode starts, so a cancelled caller bails
     * before the expensive seek+decode. After that the decode runs to completion — deliberately: the decode blocks
     * and is not cancellable, so a later checkpoint cannot save the expensive work, it can only discard a result
     * another card may be waiting on (cards share one in-flight decode per id through the view model's dedup).
     */
    suspend fun thumbnail(item: ClipListItem, followCrop: FollowCrop? = null, asset: URI): Bitmap? =
        isolation.withLock {
            // Fail fast on assets with no video track: seeking a frame that can't exist is wasted work, and the
            // placeholder tile is the honest fallback.
            val track = reader.videoTrack(asset) ?: return@withLock null
            if (!currentCoroutineContext().isActive) return@withLock null
            val naturalSize = track.naturalSize
            val preferredTransform = track.preferredTransform
            // The window as the card's loop plays it, clamped to the file the way `ClipCardPlayback` clamps it: a
            // camera take's last window can run past the end.
            val window = reader.duration(asset)
                ?.takeIf { it.isFinite() && it > 0 }
                ?.let { ClipEditorViewModel.clamped(item.window, it) }
                ?: item.window
            val midpoint = posterTime(window)
            // The bound applies to the raw frame; Android's frames are already upright and its track's transform is
            // the identity, so this is `defaultMaxPixelSize` as it is.
            val maxPixelSize = encodedMaxPixelSize(preferredTransform)
            val time = CMTime.of(midpoint, 600).seconds
            // Exact seek: a tolerance lets the decoder return the nearest keyframe, which can sit outside the trick
            // window — but the crop rect was derived from the athlete's pose *inside* the window. Some exact seeks
            // fail to decode where a frame a tenth of a second away decodes: a poster a frame or two off, still
            // inside the window, beats an empty tile — and the contribution sheet, which has no loop to cover the
            // gap, draws only this.
            val image = reader.frame(asset, time, 0.0, maxPixelSize)
                ?: reader.frame(asset, time, fallbackSeekTolerance.seconds, maxPixelSize)
                ?: return@withLock null
            var cropRect = item.cropRect
            var cropAdjustment = CropAdjustment.identity
            if (followCrop != null) {
                val rect = followRect(followCrop, midpoint, item.cropRect, naturalSize, preferredTransform)
                if (rect != null) {
                    val framing = followCrop.path.framing(midpoint)
                    cropRect = rect
                    cropAdjustment = CropAdjustment(framing.scale, framing.rotationRadians, CGSize.zero)
                }
            }
            adjustedThumbnail(
                image = image,
                naturalSize = naturalSize,
                preferredTransform = preferredTransform,
                cropRect = cropRect,
                cropAdjustment = cropAdjustment,
                maxPixelSize = defaultMaxPixelSize,
            )
        }

    companion object {
        /**
         * The asset time a clip's poster shows: the midpoint of its window as clamped to the file. A card's loop
         * starts its first pass here too (`ExoPlayerLoop`, over the same clamped window), so the poster hands over
         * to the video on the same frame.
         */
        fun posterTime(window: TrickWindow): TimeInterval = (window.startTime + window.endTime) / 2

        /** How far from the window's midpoint a poster may come when the exact frame won't decode. */
        val fallbackSeekTolerance: CMTime = CMTime.of(0.1, 600)

        /**
         * A follow crop's box at [time], normalized: the marker's size around [cropRect] at the crop's own shape,
         * centered where the crop's center is then — the rect `ClipExportTransform.make(followCrop…)` renders that
         * frame through.
         */
        fun followRect(
            followCrop: FollowCrop,
            time: TimeInterval,
            cropRect: NormalizedRect,
            naturalSize: CGSize,
            preferredTransform: CGAffineTransform,
        ): NormalizedRect? {
            val geometry = VideoTrackGeometry(naturalSize, preferredTransform)
            val crop = geometry.displayedCropRect(cropRect) ?: return null
            val size = geometry.displayedSize
            val box = ClipEditorViewModel.markerBox(crop, followCrop.aspectRatio).size
            val center = followCrop.path.center(time)
            return NormalizedRect(
                minX = ((center.x - box.width / 2) / size.width).toFloat(),
                maxX = ((center.x + box.width / 2) / size.width).toFloat(),
                minY = ((center.y - box.height / 2) / size.height).toFloat(),
                maxY = ((center.y + box.height / 2) / size.height).toFloat(),
            )
        }

        /**
         * Decoded-frame bound for card thumbnails: the two-column triage grid gives ~170pt cards on a ~390pt phone,
         * at 9:16 and @3x. Unbounded, the decoder and the render canvas below hand back native-resolution frames
         * and the view model holds one per visible card resident. [adjustedThumbnail] scales its canvas to this
         * bound, so this caps both decode and render memory.
         */
        val defaultMaxPixelSize = CGSize(512.0, 912.0)

        /**
         * [defaultMaxPixelSize], transposed for a track whose `preferredTransform` swaps axes (a 90°/270° rotation:
         * `a` and `d` are both zero). The decoder this bounds returns the raw frame, so the bound has to be sized in
         * *that* frame's orientation — not the displayed one [defaultMaxPixelSize] was chosen for.
         */
        fun encodedMaxPixelSize(preferredTransform: CGAffineTransform): CGSize {
            if (preferredTransform.a != 0.0 || preferredTransform.d != 0.0) return defaultMaxPixelSize
            return CGSize(defaultMaxPixelSize.height, defaultMaxPixelSize.width)
        }

        /**
         * Renders [image] — the decoded frame, in the track's `naturalSize` orientation — through the same
         * composited crop-and-adjustment geometry `ClipExporter` uses for export, so the card thumbnail and the
         * exported clip always agree on the framing.
         *
         * `ClipExportTransform.layerTransform` targets the video composition's render space: top-left origin,
         * y-down, the same convention `preferredTransform` and `NormalizedRect` use — and an Android `Canvas`'s,
         * so no flips are needed (the iOS `CGContext` is y-up and takes two). `layerTransform`'s own render size is
         * in the source's full-resolution pixels, which would blow the per-card memory budget [defaultMaxPixelSize]
         * guards, so the canvas is additionally scaled down to fit within [maxPixelSize] — a uniform scale, so it
         * doesn't disturb the transform's rotation.
         *
         * `null` when the crop rect is degenerate, the scaled render size is non-finite, or the bitmap can't be
         * created.
         */
        fun adjustedThumbnail(
            image: Bitmap,
            naturalSize: CGSize,
            preferredTransform: CGAffineTransform,
            cropRect: NormalizedRect,
            cropAdjustment: CropAdjustment,
            maxPixelSize: CGSize,
        ): Bitmap? {
            val transform = ClipExportTransform.make(
                cropRect = cropRect,
                naturalSize = naturalSize,
                preferredTransform = preferredTransform,
                cropAdjustment = cropAdjustment,
            ) ?: return null
            if (!(transform.renderSize.width > 0 && transform.renderSize.height > 0)) return null

            val scale = min(
                1.0,
                min(maxPixelSize.width / transform.renderSize.width, maxPixelSize.height / transform.renderSize.height),
            )
            if (!(scale.isFinite() && scale > 0)) return null
            val pixelWidth = maxOf(1, (transform.renderSize.width * scale).roundToInt())
            val pixelHeight = maxOf(1, (transform.renderSize.height * scale).roundToInt())

            val bitmap = try {
                createBitmap(pixelWidth, pixelHeight, Bitmap.Config.ARGB_8888)
            } catch (_: IllegalArgumentException) {
                null
            } ?: return null
            val canvas = Canvas(bitmap)
            // Black where the crop reaches past the frame — a zoomed-out/rotated adjustment, or the 9:16 marker
            // around a hand-added clip's full-frame rect — the same thing the export's video composition renders
            // there, so the tile and the exported clip agree on the letterbox.
            canvas.drawColor(Color.BLACK)
            // Scale down to the bounded pixel size, then apply the composited crop/adjustment transform.
            canvas.scale(scale.toFloat(), scale.toFloat())
            canvas.concat(Matrix().apply { setValues(transform.layerTransform.toValues()) })
            canvas.drawBitmap(
                image,
                null,
                RectF(0f, 0f, naturalSize.width.toFloat(), naturalSize.height.toFloat()),
                Paint(Paint.FILTER_BITMAP_FLAG),
            )
            return bitmap
        }
    }
}
