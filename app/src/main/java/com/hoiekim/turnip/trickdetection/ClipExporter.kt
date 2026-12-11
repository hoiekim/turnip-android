package com.hoiekim.turnip.trickdetection

import android.content.Context
import android.graphics.Matrix
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.annotation.OptIn
import androidx.core.net.toUri
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import androidx.media3.common.util.Size
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.MatrixTransformation
import androidx.media3.effect.Presentation
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import com.hoiekim.turnip.clipeditor.ClipEditorViewModel
import com.hoiekim.turnip.clipeditor.CropAdjustment
import com.hoiekim.turnip.clipeditor.FollowCrop
import com.hoiekim.turnip.foundation.AppEnvironment
import com.hoiekim.turnip.foundation.CGAffineTransform
import com.hoiekim.turnip.foundation.CGFloat
import com.hoiekim.turnip.foundation.CGPoint
import com.hoiekim.turnip.foundation.CGRect
import com.hoiekim.turnip.foundation.CGSize
import com.hoiekim.turnip.foundation.CMTime
import com.hoiekim.turnip.foundation.CMTimeRange
import com.hoiekim.turnip.foundation.TimeInterval
import com.hoiekim.turnip.foundation.uuidString
import com.hoiekim.turnip.media.VideoTrackGeometry
import com.hoiekim.turnip.pose.VideoFrameSampler
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor

/**
 * One detected clip to export: its time window in the source video and the static crop rect for it (docs/DESIGN.md's
 * pipeline steps 5-6 feeding step 7).
 *
 * [cropRect] is normalized in *display* orientation — the decoded frames' normalized space, matching the pose
 * keypoints it is computed from (`VideoFrameSampler` uprights frames by the track's rotation when sampling, so
 * keypoints are measured upright). Pass `SampledFrame.renderSize` (not the encoded size) when denormalizing it.
 *
 * [followCrop], when set, moves the crop with the athlete along it (`docs/DESIGN.md` step 6, "Follow crop in the
 * editor"), with [cropRect] setting only the crop's size, the marker's; without one the clip is cut to [cropRect] as
 * it is.
 */
data class ClipSpec(
    val window: TrickWindow,
    val cropRect: NormalizedRect,
    val followCrop: FollowCrop? = null,
)

/** A successfully exported clip. */
data class ExportedClip(
    val fileURL: File,
)

/**
 * Failures a clip export can hit, typed so callers can tell a bad window (skip the clip) from an export failure
 * (retryable) without parsing strings.
 *
 * Every case carries its human-readable copy as the exception's message: the adapters that carry these errors to the
 * user (`exportOneClip` in `ClipListViewModel`) flatten them with `message`, iOS's `localizedDescription`.
 */
sealed class ClipExportError(message: String) : Exception(message) {
    data object NoVideoTrack : ClipExportError("This video has no video track to export.")

    data class InvalidTimeRange(val window: TrickWindow) :
        ClipExportError("This clip's time window is outside the video, so it couldn't be exported.")

    data class InvalidCropRect(val window: TrickWindow) :
        ClipExportError("This clip's crop area is invalid, so it couldn't be exported.")

    data class ExportFailed(val reason: String) : ClipExportError("Couldn't export this clip. ($reason)")

    /**
     * Kept for parity with iOS's cases; a cancelled export here rethrows the coroutine's own cancellation instead, so
     * structured concurrency sees it.
     */
    data object Cancelled : ClipExportError("The export was cancelled.")
}

/**
 * One stretch of a moving crop: across [timeRange] the layer transform slides linearly from [start] to [end], which
 * is what AVFoundation's `setTransformRamp` draws and what [ClipVideoComposition.transform] reproduces per frame.
 */
data class ClipTransformRamp(
    val timeRange: CMTimeRange,
    val start: CGAffineTransform,
    val end: CGAffineTransform,
)

/**
 * The render geometry for one exported clip, computed from pure inputs — no Media3 or codec required, so it is
 * unit-testable on the JVM.
 */
data class ClipExportTransform(
    /** Output frame size in pixels. */
    val renderSize: CGSize,
    /**
     * Maps the source video track's encoded coordinates onto the composition's render space: for the whole clip when
     * [ramps] is empty, and at time zero when it isn't.
     */
    val layerTransform: CGAffineTransform,
    /**
     * A moving crop's transform over time, in composition time and in order, the first starting at zero. Empty for a
     * static crop.
     */
    val ramps: List<ClipTransformRamp> = emptyList(),
) {
    /**
     * The composition applying this transform over [duration] from the start: the iOS `AVMutableVideoComposition`'s
     * counterpart, shared by [ClipExporter] (over the trimmed clip) and the clip list's live preview player (over the
     * untrimmed source; the player's own loop range bounds what actually loops, this only shapes the frame). Its
     * frame grid comes from `VideoFrameSampler.compositionFrameDuration`: the track's exact `minFrameDuration` when
     * it is usable, otherwise the nominal rate's grid. The derivation rejects a rate that rounds below 1 fps, a rate
     * past `Int.MAX_VALUE`, and the nominal average when an exact spacing exists: it throws `PoseError.VideoLoadFailed`
     * when neither timing value yields a valid grid, and callers map that onto their own error type.
     *
     * iOS passes the `AVAssetTrack` the layer instruction applies to; Media3 applies [ClipVideoComposition]'s effects
     * to the one video track of whatever it plays or transforms, so there is no track to name here.
     */
    fun makeVideoComposition(duration: CMTime, frameRate: Float, minFrameDuration: CMTime): ClipVideoComposition {
        val frameDuration = VideoFrameSampler.compositionFrameDuration(
            minFrameDuration = minFrameDuration,
            nominalFrameRate = frameRate,
        )
        return ClipVideoComposition(
            renderSize = renderSize,
            frameDuration = frameDuration,
            timeRange = CMTimeRange(CMTime.zero, duration),
            // A moving crop's first ramp starts at zero, and a fixed transform set at the same time would compete
            // with it.
            fixedTransform = if (ramps.isEmpty()) layerTransform else null,
            ramps = ramps,
        )
    }

    companion object {
        /**
         * Builds the crop transform for [cropRect].
         *
         * [cropRect] is normalized in the *displayed* (upright) frame's space — the same space as the pose keypoints
         * it is computed from, since the frame sampler uprights frames when decoding. It is denormalized against the
         * displayed size ([VideoTrackGeometry]), not the encoded size: on a 90°-rotated track those differ by a
         * transpose, and denormalizing a display-normalized rect in the encoded size silently crops the wrong region.
         * The layer transform therefore uprights the encoded frame into origin-based displayed space and then
         * translates the crop's displayed top-left corner to the origin, in a top-left-origin render space with no
         * Y-flip (the GL effect converts to its own bottom-left space at the very end). The crop is never scaled:
         * the output frame is exactly the crop rect's size, rounded up to even H.264 dimensions, per the design doc's
         * "crop, not scale-and-letterbox".
         *
         * `null` when the source dimensions are unknown or the crop rect is degenerate — in either case there is no
         * frame to render into.
         *
         * [cropAdjustment] turns, zooms and moves the *video* around [cropRect]'s center while the crop rect's
         * on-screen marker stays fixed — one moment of a follow crop, as the card's poster draws it — and the render
         * has to reproduce that exactly: the render frame stays [cropRect]'s own size, only the source content
         * landing inside it changes. At [CropAdjustment.identity] this reduces to the un-adjusted crop translation.
         */
        fun make(
            cropRect: NormalizedRect,
            naturalSize: CGSize,
            preferredTransform: CGAffineTransform,
            cropAdjustment: CropAdjustment = CropAdjustment.identity,
        ): ClipExportTransform? {
            // The crop is already in displayed space (`VideoTrackGeometry`), so after the upright transform its
            // top-left subtracts directly — no second trip through preferredTransform.
            val geometry = VideoTrackGeometry(naturalSize = naturalSize, preferredTransform = preferredTransform)
            val crop = geometry.displayedCropRect(cropRect) ?: return null
            return make(crop, geometry, cropAdjustment)
        }

        /** `make(cropRect, …)` for a crop already in displayed pixels. */
        private fun make(
            crop: CGRect,
            geometry: VideoTrackGeometry,
            cropAdjustment: CropAdjustment,
        ): ClipExportTransform? {
            if (!(crop.width > 0 && crop.height > 0)) return null
            // Maps upright displayed-space points into the crop's render space, anchored on the crop rect's own
            // center so the preview's marker rectangle and this export transform agree: un-anchor, apply the
            // adjustment's scale/rotation about the origin (they commute — both are uniform/linear), then re-anchor
            // and land the crop's top-left at the render origin. At identity (scale 1, no rotation, no offset) this
            // is exactly `translate(-crop.minX, -crop.minY)`, the un-adjusted crop translation.
            val anchor = CGPoint(crop.midX, crop.midY)
            val cropTransform = CGAffineTransform.translation(-anchor.x, -anchor.y)
                .concatenating(CGAffineTransform.rotation(cropAdjustment.rotationRadians))
                .concatenating(CGAffineTransform.scale(cropAdjustment.scale, cropAdjustment.scale))
                .concatenating(
                    CGAffineTransform.translation(
                        anchor.x + cropAdjustment.offset.width - crop.minX,
                        anchor.y + cropAdjustment.offset.height - crop.minY,
                    ),
                )
            val layerTransform = geometry.uprightTransform.concatenating(cropTransform)

            // H.264 requires integral, even width and height, and the crop math above is float — round here. The
            // layer transform already pins the crop's displayed top-left to the render origin, so widening the frame
            // only pads the right/bottom edges; the translation stays consistent with the rounded size.
            val renderSize = CGSize(crop.width.roundedToEvenDimensions(), crop.height.roundedToEvenDimensions())

            return ClipExportTransform(renderSize = renderSize, layerTransform = layerTransform)
        }

        /**
         * The transform for a follow crop over [span], a range of source time that composition time zero sits at the
         * start of — the trimmed clip's range for an export, `0..duration` for a player over the untrimmed source.
         *
         * At every moment the crop is a box of the marker's size ([cropRect]'s marker box at the follow crop's own
         * shape, `FollowCrop.aspectRatio`) centered on the follow crop's center then, zoomed and turned about that
         * center by the zoom and turn then — the order the editor's preview draws. The output is that box, enlarged
         * whole where the crop zooms out past it, so its widest framing draws the source at its own size
         * ([detailScale]), and scaled down whole only where that is larger than a 4K frame of its orientation
         * ([outputScale]). The box is not capped at the source frame: a framing zoomed out past the box's own size,
         * as Reset follow's whole frame on a reshaped or hand-added clip is, draws the source at its native size only
         * in a box that large. Wherever the crop moves, it is sampled on every frame of the composition's grid,
         * [frameDuration] apart from composition time zero, one ramp per frame. A ramp's matrix is interpolated
         * linearly between its two ends, which shears the picture partway through a ramp whose turn or zoom changes,
         * so each frame on the grid has to land on a ramp's start, drawn exactly: [frameDuration] must be the
         * composition's own ([makeVideoComposition]). Where the crop holds, one ramp covers the hold.
         *
         * `null` when the source dimensions are unknown or the crop rect is degenerate.
         */
        fun make(
            followCrop: FollowCrop,
            cropRect: NormalizedRect,
            span: ClosedFloatingPointRange<TimeInterval>,
            frameDuration: CMTime,
            naturalSize: CGSize,
            preferredTransform: CGAffineTransform,
        ): ClipExportTransform? {
            val geometry = VideoTrackGeometry(naturalSize = naturalSize, preferredTransform = preferredTransform)
            val crop = geometry.displayedCropRect(cropRect) ?: return null
            val box = ClipEditorViewModel.markerBox(crop, followCrop.aspectRatio).size
            if (!(box.width > 0 && box.height > 0)) return null
            val detail = detailScale(followCrop)
            val fit = detail * outputScale(CGSize(box.width * detail, box.height * detail))
            val toOutput = CGAffineTransform.scale(fit, fit)
            val renderSize = CGSize(evenDimension(box.width * fit), evenDimension(box.height * fit))
            val path = followCrop.path
            val stops = mutableListOf<Pair<CMTime, CGAffineTransform>>()
            for (time in sampleTimes(span, path.movingSpan, frameDuration)) {
                val framing = path.framing(span.start + time.seconds)
                val rect = CGRect(
                    x = framing.center.x - box.width / 2,
                    y = framing.center.y - box.height / 2,
                    width = box.width,
                    height = box.height,
                )
                val adjustment = CropAdjustment(
                    scale = framing.scale,
                    rotationRadians = framing.rotationRadians,
                    offset = CGSize.zero,
                )
                val transform = make(rect, geometry, adjustment) ?: return null
                stops.add(time to transform.layerTransform.concatenating(toOutput))
            }
            val first = stops.firstOrNull() ?: return null
            val ramps = stops.zipWithNext { earlier, later ->
                ClipTransformRamp(
                    timeRange = CMTimeRange.fromStartEnd(earlier.first, later.first),
                    start = earlier.second,
                    end = later.second,
                )
            }
            return ClipExportTransform(renderSize = renderSize, layerTransform = first.second, ramps = ramps)
        }

        /**
         * How much larger than its box a follow crop renders: 1 unless a framing zooms out past the box, and then
         * enough for the widest one to draw the source at its own size. Auto follow leaves air around the athlete
         * ([CropMargin.follow]) and frames no tighter than its floor, often wider than the clip's crop rect on a trick
         * done in place, and a box-sized output would throw those pixels away. The zoom between two keyframes stays
         * between theirs (`MonotoneCubic` never overshoots), so the keyframes' own zooms bound it.
         */
        fun detailScale(followCrop: FollowCrop): CGFloat {
            val scales = if (followCrop.keyframes.isEmpty()) {
                listOf(followCrop.resting.scale)
            } else {
                followCrop.keyframes.map { it.scale }
            }
            val widest = scales.minOrNull() ?: return 1.0
            if (!(widest > 0 && widest < 1)) return 1.0
            return 1 / widest
        }

        /**
         * The largest frame a follow crop renders at: 4K, which the camera itself records, held landscape for a box
         * at least as wide as tall and portrait otherwise.
         */
        val largestOutput = CGSize(width = 3840.0, height = 2160.0)

        /**
         * How much a follow crop's [box] is scaled down to render: 1 when it fits inside [largestOutput] in its own
         * orientation, else the largest scale that fits it there. The box grows around the crop rect to the clip's
         * shape, so a reshaped clip, or one added by hand on the whole of a landscape take, can run past the source
         * frame, and on a 4K take past what the encoder takes.
         */
        fun outputScale(box: CGSize): CGFloat {
            if (!(box.width > 0 && box.height > 0)) return 1.0
            val ceiling = if (box.width >= box.height) {
                largestOutput
            } else {
                CGSize(width = largestOutput.height, height = largestOutput.width)
            }
            return minOf(1.0, ceiling.width / box.width, ceiling.height / box.height)
        }

        /**
         * [value] rounded up to an even pixel count, read as the whole number it is within floating-point error of: a
         * side scaled to exactly [largestOutput]'s can come out a hair over it, which rounding up would turn into two
         * pixels past the ceiling.
         */
        private fun evenDimension(value: CGFloat): CGFloat {
            val whole = value.roundedAwayFromZero()
            return (if (abs(value - whole) < 1e-6) whole else value).roundedToEvenDimensions()
        }

        /**
         * Where a follow crop is sampled, in composition time: zero, the span's end, and every frame of the
         * composition's grid — whole multiples of [frameDuration], exact rather than rounded — from the last frame
         * before the crop starts moving to the first after it stops.
         */
        fun sampleTimes(
            span: ClosedFloatingPointRange<TimeInterval>,
            moving: ClosedFloatingPointRange<TimeInterval>?,
            frameDuration: CMTime,
        ): List<CMTime> {
            // Rounded to the timescale by hand, halves away from zero, as iOS does rather than through
            // `CMTime(seconds:preferredTimescale:)`, which truncates there.
            val end = CMTime(((span.endInclusive - span.start) * 600).roundedAwayFromZero().toLong(), 600)
            val times = mutableListOf(CMTime.zero)
            val frame = frameDuration.seconds
            if (moving != null && frameDuration.isNumeric && frame > 0) {
                val firstIndex = floor((moving.start - span.start) / frame).toLong()
                val lastIndex = ceil((moving.endInclusive - span.start) / frame).toLong()
                for (index in maxOf(firstIndex, 1L)..maxOf(lastIndex, 1L)) {
                    val time = frameDuration * index.coerceIn(Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong()).toInt()
                    if (time < end) times.add(time)
                }
            }
            if (end > times.last()) times.add(end)
            return times
        }
    }
}

/**
 * Smallest even integer no smaller than this, and at least 2 — H.264 requires even frame dimensions, and a
 * sub-two-pixel frame has nothing to encode. Rounding up rather than to nearest keeps the widening one-directional,
 * which is what lets the pinned crop origin pad the right/bottom edges instead of clipping them.
 */
private fun CGFloat.roundedToEvenDimensions(): CGFloat = maxOf(2.0, ceil(this / 2) * 2)

/**
 * The composition one clip renders through: the output size, the frame grid, and the layer transform over time —
 * iOS's `AVMutableVideoComposition` with its single instruction and layer instruction, kept as plain values so the
 * ramps it carries are checkable on the JVM. [videoEffects] turns it into the Media3 effects a `Transformer` export
 * or an `ExoPlayer` preview applies.
 *
 * Media3 does not resample to [frameDuration]'s grid the way an `AVVideoComposition` does: each source frame keeps
 * its own presentation time and takes [transform] at that time. On a constant-rate take those times are the grid,
 * so a frame lands on a stop as on iOS; between stops (a variable-rate take) the matrix is interpolated across one
 * frame's ramp, which is as close as iOS's own nearest-grid-frame resampling.
 */
data class ClipVideoComposition(
    val renderSize: CGSize,
    val frameDuration: CMTime,
    /** The one instruction's range: the whole composition from zero. */
    val timeRange: CMTimeRange,
    /** The transform set at zero for a static crop (`setTransform(_:at: .zero)`); `null` when [ramps] draw it. */
    val fixedTransform: CGAffineTransform?,
    val ramps: List<ClipTransformRamp>,
) {
    /**
     * The ramp in effect at [time], as `AVVideoCompositionLayerInstruction.getTransformRamp(for:)` reports it: the
     * ramp whose half-open range holds [time]; for a static crop, or past the last ramp, a hold from where it begins
     * with the same transform at both ends. `null` before time zero.
     */
    fun getTransformRamp(time: CMTime): ClipTransformRamp? {
        if (time < CMTime.zero) return null
        fixedTransform?.let {
            return ClipTransformRamp(CMTimeRange(CMTime.zero, CMTime.positiveInfinity), it, it)
        }
        if (ramps.isEmpty()) return null
        // The last ramp starting at or before `time`; binary search, since export looks one up every frame.
        var low = 0
        var high = ramps.size - 1
        if (time < ramps[0].timeRange.start) return null
        while (low < high) {
            val middle = (low + high + 1) / 2
            if (ramps[middle].timeRange.start <= time) low = middle else high = middle - 1
        }
        val ramp = ramps[low]
        if (ramp.timeRange.containsTime(time)) return ramp
        return ClipTransformRamp(CMTimeRange(ramp.timeRange.end, CMTime.positiveInfinity), ramp.end, ramp.end)
    }

    /** The layer transform at [time]: the ramp's ends interpolated linearly, entry by entry, as a ramp is drawn. */
    fun transform(time: CMTime): CGAffineTransform {
        val ramp = getTransformRamp(time)
            ?: return fixedTransform ?: ramps.firstOrNull()?.start ?: CGAffineTransform.identity
        if (ramp.start == ramp.end) return ramp.start
        val duration = ramp.timeRange.duration.seconds
        val progress = if (duration > 0) ((time - ramp.timeRange.start).seconds / duration).coerceIn(0.0, 1.0) else 0.0
        return interpolated(ramp.start, ramp.end, progress)
    }

    /**
     * The transform Media3 applies at [time], in its own terms: from the upright decoded frame's normalized device
     * coordinates (x right, y up, -1...1) to the output frame's. Media3 hands an effect frames its decoder has already
     * turned upright by the track's rotation, so the encoded-to-render [transform] is first taken back through
     * [geometry]'s upright transform; the displayed size then scales device coordinates to pixels and back.
     */
    fun deviceTransform(time: CMTime, geometry: VideoTrackGeometry): CGAffineTransform {
        val displayed = geometry.displayedSize
        val displayedToRender = geometry.uprightTransform.inverted().concatenating(transform(time))
        val fromDevice = CGAffineTransform(
            a = displayed.width / 2,
            b = 0.0,
            c = 0.0,
            d = -displayed.height / 2,
            tx = displayed.width / 2,
            ty = displayed.height / 2,
        )
        val toDevice = CGAffineTransform(
            a = 2 / renderSize.width,
            b = 0.0,
            c = 0.0,
            d = -2 / renderSize.height,
            tx = -1.0,
            ty = 1.0,
        )
        return fromDevice.concatenating(displayedToRender).concatenating(toDevice)
    }

    /**
     * The Media3 effects drawing this composition over a source track of [geometry]: the per-frame crop transform,
     * which also sets the output size, then a `Presentation` pinning the encoder to exactly [renderSize].
     */
    @OptIn(UnstableApi::class)
    fun videoEffects(geometry: VideoTrackGeometry): List<Effect> = listOf(
        ClipCropTransformation(this, geometry),
        Presentation.createForWidthAndHeight(
            renderSize.width.toInt(),
            renderSize.height.toInt(),
            Presentation.LAYOUT_STRETCH_TO_FIT,
        ),
    )

    private fun interpolated(start: CGAffineTransform, end: CGAffineTransform, progress: Double): CGAffineTransform {
        fun lerp(from: Double, to: Double) = from + (to - from) * progress
        return CGAffineTransform(
            a = lerp(start.a, end.a),
            b = lerp(start.b, end.b),
            c = lerp(start.c, end.c),
            d = lerp(start.d, end.d),
            tx = lerp(start.tx, end.tx),
            ty = lerp(start.ty, end.ty),
        )
    }
}

/**
 * [ClipVideoComposition] as a Media3 matrix effect: each frame's matrix comes from its presentation time, which
 * Transformer counts from the clipped item's start — composition time zero — and a player from the source's start.
 */
@OptIn(UnstableApi::class)
private class ClipCropTransformation(
    private val composition: ClipVideoComposition,
    private val geometry: VideoTrackGeometry,
) : MatrixTransformation {
    override fun configure(inputWidth: Int, inputHeight: Int): Size =
        Size(composition.renderSize.width.toInt(), composition.renderSize.height.toInt())

    override fun getMatrix(presentationTimeUs: Long): Matrix = Matrix().apply {
        setValues(composition.deviceTransform(CMTime.fromMicroseconds(presentationTimeUs), geometry).toValues())
    }
}

/**
 * Where one clip's ranges land in the composition: the video range cut from the trim window, with the audio range
 * subordinate to it (intersected with the video range and inserted at its offset from the video range's start). A
 * small class rather than a pair so the three members stay named and documented together.
 */
data class ClipInsertRanges(
    /** The video track's range in the composition. */
    val video: CMTimeRange,
    /** The audio track's range, already intersected with the video range. */
    val audio: CMTimeRange,
    /** Offset of the audio range's start from the video range's start. */
    val audioOffset: CMTime,
)

/**
 * Exports detected clips: trims the source video to each trick window, crops to its rect, keeps the source's audio
 * over the same range, and writes an `.mp4` per clip (docs/DESIGN.md's pipeline step 7) — with Media3 `Transformer`,
 * iOS's `AVAssetExportSession`.
 *
 * iOS makes this an actor to keep the non-`Sendable` export session confined; here each [export] owns its own
 * `Transformer`, driven on the main looper as Media3 requires, while decoding and encoding run on Media3's own
 * threads and never block it. The exporter is UI-independent: it takes clip specs and returns files, and the clip
 * list's Save Clips or a test calls it the same way. Writing the files to the gallery is [ClipPhotosSaver]'s job, and
 * the caller owns the output directory (and cleaning it up).
 *
 * [asset] arguments are the source's URI as a string — a `content://` URI from the media library (`MediaAsset`'s) or a
 * `file://` URI or plain path for a file the app holds — iOS's `AVAsset`.
 */
class ClipExporter(private val context: Context = AppEnvironment.appContext) {
    /** Per-clip progress: 0.0-1.0 fraction of this clip's export completed. */
    typealias ProgressHandler = (Double) -> Unit

    /**
     * Exports one clip. Throws [ClipExportError], or the underlying I/O error from reading the source; a stale file
     * at the output path is removed before the export starts (a failed or cancelled attempt leaves its partial file
     * behind, and a retry the error type advertises as retryable must not trip over it), while the output file is
     * left in place on failure for debugging and the caller decides whether to delete it afterwards. Cancelling the
     * calling coroutine cancels the export and rethrows the cancellation.
     *
     * [fileName] must be a single path component (no slashes): it is appended to [directory], so a `../` would escape
     * the caller's output directory.
     */
    suspend fun export(
        spec: ClipSpec,
        asset: String,
        directory: File,
        fileName: String? = null,
        progress: ProgressHandler? = null,
    ): ExportedClip {
        val source = withContext(Dispatchers.IO) { SourceTracks.load(context, asset) }
        val videoTrack = source.video ?: throw ClipExportError.NoVideoTrack
        val duration = source.duration.seconds
        val range = trimmedRange(spec.window, duration) ?: throw ClipExportError.InvalidTimeRange(spec.window)
        val naturalSize = videoTrack.naturalSize
        val preferredTransform = videoTrack.preferredTransform
        val staticTransform = ClipExportTransform.make(
            cropRect = spec.cropRect,
            naturalSize = naturalSize,
            preferredTransform = preferredTransform,
        ) ?: throw ClipExportError.InvalidCropRect(spec.window)

        val timeRange = CMTimeRange.fromStartEnd(CMTime.of(range.start, 600), CMTime.of(range.endInclusive, 600))
        // The ranges are computed here, where spec.window is in hand, so an empty video range reports
        // InvalidTimeRange (a deterministic bad window), not the retryable ExportFailed.
        val ranges = insertRanges(
            trim = timeRange,
            videoTrack = videoTrack.timeRange,
            audioTrack = source.audioTimeRange,
        ) ?: throw ClipExportError.InvalidTimeRange(spec.window)
        val frameRate = exportFrameRate(videoTrack.nominalFrameRate, videoTrack.minFrameDuration)
        val transform = renderTransform(
            spec = spec,
            staticTransform = staticTransform,
            videoRange = ranges.video,
            frameRate = frameRate,
            minFrameDuration = videoTrack.minFrameDuration,
            naturalSize = naturalSize,
            preferredTransform = preferredTransform,
        )
        val composition = try {
            transform.makeVideoComposition(ranges.video.duration, frameRate, videoTrack.minFrameDuration)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // The grid derivation's throw stays typed: an export that cannot lay out a frame grid is a failed
            // export, not an untyped crash.
            throw ClipExportError.ExportFailed(reason = "could not determine a valid frame duration")
        }
        val geometry = VideoTrackGeometry(naturalSize = naturalSize, preferredTransform = preferredTransform)
        val item = editedMediaItem(asset, ranges, composition.videoEffects(geometry), hasAudio = source.hasAudio)

        val output = File(directory, "${fileName ?: UUID.randomUUID().uuidString}.mp4")
        withContext(Dispatchers.IO) { removeExistingFile(output) }
        runExport(item, output, progress)
        return ExportedClip(fileURL = output)
    }

    /**
     * The trimmed timeline: the source, clipped to the video range, with the source's audio over the same range.
     * Exported clips keep their audio: the design doc's share path hands the file to Instagram / TikTok / YouTube
     * Shorts, where a silent clip reads as broken. A source with no audio track, or none inside the range, exports
     * silent. Media3 lines the audio up with the video by their own timestamps, which is the same reconciliation
     * [insertRanges] spells out for an `AVMutableComposition`: no A/V offset, and no audio tail without picture.
     */
    @OptIn(UnstableApi::class)
    private fun editedMediaItem(
        asset: String,
        ranges: ClipInsertRanges,
        videoEffects: List<Effect>,
        hasAudio: Boolean,
    ): EditedMediaItem {
        val mediaItem = MediaItem.Builder()
            .setUri(asset)
            .setClippingConfiguration(
                MediaItem.ClippingConfiguration.Builder()
                    .setStartPositionUs(ranges.video.start.microseconds)
                    .setEndPositionUs(ranges.video.end.microseconds)
                    .build(),
            )
            .build()
        return EditedMediaItem.Builder(mediaItem)
            .setRemoveAudio(!hasAudio || ranges.audio.duration <= CMTime.zero)
            .setEffects(Effects(emptyList(), videoEffects))
            .build()
    }

    /**
     * Runs the export to its end, reporting progress along the way. `Transformer` has no progress stream, so progress
     * is polled, as iOS polls its session; cancelling the calling coroutine funnels into `Transformer.cancel()`.
     * `Transformer` must be built, started, polled and cancelled on the looper it was built on: the main one here.
     */
    @OptIn(UnstableApi::class)
    private suspend fun runExport(item: EditedMediaItem, output: File, progress: ProgressHandler?) =
        withContext(Dispatchers.Main) {
            val finished = CompletableDeferred<Unit>()
            val transformer = Transformer.Builder(context)
                .addListener(
                    object : Transformer.Listener {
                        override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                            finished.complete(Unit)
                        }

                        override fun onError(
                            composition: Composition,
                            exportResult: ExportResult,
                            exportException: ExportException,
                        ) {
                            finished.completeExceptionally(
                                ClipExportError.ExportFailed(
                                    reason = exportException.localizedMessage ?: "unknown export error",
                                ),
                            )
                        }
                    },
                )
                .build()
            transformer.start(item, output.absolutePath)
            coroutineScope {
                val poller = launch {
                    val holder = ProgressHolder()
                    while (isActive && !finished.isCompleted) {
                        if (transformer.getProgress(holder) == Transformer.PROGRESS_STATE_AVAILABLE) {
                            progress?.invoke(holder.progress / 100.0)
                        }
                        delay(PROGRESS_INTERVAL_MS)
                    }
                }
                try {
                    finished.await()
                } catch (e: CancellationException) {
                    transformer.cancel()
                    throw e
                } finally {
                    poller.cancel()
                }
            }
            // Only report 1.0 on success: a failed or cancelled export never completed, and the handler's contract is
            // the fraction of this clip's export completed.
            progress?.invoke(1.0)
        }

    companion object {
        private const val PROGRESS_INTERVAL_MS = 100L

        /**
         * Clamps a trick window to the asset's duration. `null` when nothing survives the clamp — a window entirely
         * past the end of the video, or with its start at/after its end. Pure and unit-testable: the export path never
         * trims a range it hasn't clamped here.
         */
        fun trimmedRange(window: TrickWindow, duration: TimeInterval): ClosedFloatingPointRange<TimeInterval>? {
            val start = maxOf(0.0, window.startTime)
            val end = minOf(duration, window.endTime)
            if (!(start < end)) return null
            return start..end
        }

        /**
         * Where one clip's ranges land in the composition, computed from pure inputs — no source or export needed, so
         * it is unit-testable.
         *
         * The audio range is *subordinate* to the video range, not parallel to it: it is intersected with the video
         * range and placed at its offset from the video range's start. Starting both tracks at zero turns any
         * difference between the tracks' start times into a fixed A/V offset for the whole clip (real on recordings
         * whose audio track starts during capture ramp-up), and an audio range computed independently of the video
         * range can outrun the video into a tail with no picture (real when the audio track runs past the last video
         * sample).
         *
         * `null` when the trimmed range holds no video — a deterministic property of (window, asset), so the caller
         * reports [ClipExportError.InvalidTimeRange] (skip the clip) rather than the retryable `ExportFailed`.
         */
        fun insertRanges(trim: CMTimeRange, videoTrack: CMTimeRange, audioTrack: CMTimeRange?): ClipInsertRanges? {
            val video = trim.intersection(videoTrack)
            if (!(video.duration > CMTime.zero)) return null
            var audio = CMTimeRange(CMTime.zero, CMTime.zero)
            var audioOffset = CMTime.zero
            if (audioTrack != null) {
                val range = trim.intersection(audioTrack).intersection(video)
                if (range.duration > CMTime.zero) {
                    audio = range
                    audioOffset = range.start - video.start
                }
            }
            return ClipInsertRanges(video = video, audio = audio, audioOffset = audioOffset)
        }

        /**
         * The static crop's transform, or — for a spec with a follow crop — the moving crop's, timed against the
         * composition, which starts where the trimmed video range does, and sampled on the composition's own frame
         * grid: the one [ClipExportTransform.makeVideoComposition] derives from the same [frameRate] and
         * [minFrameDuration].
         */
        fun renderTransform(
            spec: ClipSpec,
            staticTransform: ClipExportTransform,
            videoRange: CMTimeRange,
            frameRate: Float,
            minFrameDuration: CMTime,
            naturalSize: CGSize,
            preferredTransform: CGAffineTransform,
        ): ClipExportTransform {
            val followCrop = spec.followCrop ?: return staticTransform
            val frameDuration = try {
                VideoFrameSampler.compositionFrameDuration(
                    minFrameDuration = minFrameDuration,
                    nominalFrameRate = frameRate,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                throw ClipExportError.ExportFailed(reason = "could not determine a valid frame duration")
            }
            return ClipExportTransform.make(
                followCrop = followCrop,
                cropRect = spec.cropRect,
                span = videoRange.start.seconds..videoRange.end.seconds,
                frameDuration = frameDuration,
                naturalSize = naturalSize,
                preferredTransform = preferredTransform,
            ) ?: throw ClipExportError.InvalidCropRect(spec.window)
        }

        /**
         * The nominal rate the export lays its frame grid out from: the track's own, or 30 fps for a track with no
         * usable timing value at all (nominal rate 0 and no usable `minFrameDuration`), which exports on a 30 fps
         * grid. Only the export path falls back: the shared derivation (`VideoFrameSampler.compositionFrameDuration`)
         * keeps its throw contract, so the preview still drops to the uncomposed player, and sub-0.5 fps or
         * over-`Int.MAX_VALUE` rates still throw.
         */
        fun exportFrameRate(nominalFrameRate: Float, minFrameDuration: CMTime): Float {
            val hasUsableSpacing = minFrameDuration.isNumeric && minFrameDuration.seconds > 0
            return if (!hasUsableSpacing && nominalFrameRate <= 0) 30f else nominalFrameRate
        }

        /**
         * Deletes any file already at [url]. An export must not land on top of an earlier attempt's file, and both
         * failure and cancellation leave the partial file behind — without this, the retry the error type advertises
         * as retryable would trip over it. Throws [IOException] when the file is there and can't be removed.
         */
        fun removeExistingFile(url: File) {
            if (url.exists() && !url.deleteRecursively()) {
                throw IOException("Could not remove the existing file at ${url.path}")
            }
        }
    }
}

/**
 * What the export reads of a source before it builds anything: iOS loads the same values from an `AVAsset` and its
 * tracks (`duration`, `naturalSize`, `preferredTransform`, `timeRange`, `nominalFrameRate`, `minFrameDuration`).
 */
internal data class SourceTracks(
    /** The longest track's duration, the asset's. */
    val duration: CMTime,
    val video: SourceVideoTrack?,
    val hasAudio: Boolean,
    val audioTimeRange: CMTimeRange?,
) {
    companion object {
        /**
         * Reads [asset]'s tracks with `MediaExtractor`. The rotation comes from the track format, or from the container
         * through `MediaMetadataRetriever` where the format leaves it out. Blocking: call off the main thread.
         */
        fun load(context: Context, asset: String): SourceTracks {
            val uri = asset.toUri()
            val extractor = MediaExtractor()
            try {
                extractor.setDataSource(context, uri, null)
                var durationUs = 0L
                var video: SourceVideoTrack? = null
                var hasAudio = false
                var audioTimeRange: CMTimeRange? = null
                for (index in 0 until extractor.trackCount) {
                    val format = extractor.getTrackFormat(index)
                    val mime = format.getString(MediaFormat.KEY_MIME) ?: continue
                    val trackDurationUs = if (format.containsKey(MediaFormat.KEY_DURATION)) {
                        format.getLong(MediaFormat.KEY_DURATION)
                    } else {
                        0L
                    }
                    durationUs = maxOf(durationUs, trackDurationUs)
                    if (mime.startsWith("video/") && video == null) {
                        video = readVideoTrack(context, uri, extractor, index, format, trackDurationUs)
                    } else if (mime.startsWith("audio/") && !hasAudio) {
                        hasAudio = true
                        audioTimeRange = readTimeRange(extractor, index, trackDurationUs)
                    }
                }
                if (durationUs <= 0L) durationUs = retrieverDurationUs(context, uri)
                return SourceTracks(
                    duration = CMTime.fromMicroseconds(durationUs),
                    video = video,
                    hasAudio = hasAudio,
                    audioTimeRange = audioTimeRange,
                )
            } finally {
                extractor.release()
            }
        }

        /**
         * The video track's geometry and timing. `minFrameDuration` is the shortest gap between consecutive frames in
         * presentation order, read off every sample's timestamp — `MediaExtractor` reports none — in microseconds,
         * the platform's own resolution.
         */
        private fun readVideoTrack(
            context: Context,
            uri: Uri,
            extractor: MediaExtractor,
            index: Int,
            format: MediaFormat,
            trackDurationUs: Long,
        ): SourceVideoTrack {
            val width = format.getInteger(MediaFormat.KEY_WIDTH).toDouble()
            val height = format.getInteger(MediaFormat.KEY_HEIGHT).toDouble()
            val rotation = if (format.containsKey(MediaFormat.KEY_ROTATION)) {
                format.getInteger(MediaFormat.KEY_ROTATION)
            } else {
                retrieverRotation(context, uri)
            }
            val nominalFrameRate = if (format.containsKey(MediaFormat.KEY_FRAME_RATE)) {
                format.getNumber(MediaFormat.KEY_FRAME_RATE)?.toFloat() ?: 0f
            } else {
                0f
            }

            val times = ArrayList<Long>()
            extractor.selectTrack(index)
            try {
                extractor.seekTo(0, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
                while (true) {
                    val time = extractor.sampleTime
                    if (time < 0) break
                    times.add(time)
                    if (!extractor.advance()) break
                }
            } finally {
                extractor.unselectTrack(index)
            }
            times.sort()
            val minDeltaUs = times.zipWithNext { earlier, later -> later - earlier }.filter { it > 0 }.minOrNull()
            val startUs = times.firstOrNull() ?: 0L
            val endUs = maxOf(trackDurationUs, (times.lastOrNull() ?: 0L) + (minDeltaUs ?: 0L), startUs)

            return SourceVideoTrack(
                naturalSize = CGSize(width, height),
                preferredTransform = preferredTransform(rotation, width, height),
                timeRange = CMTimeRange.fromStartEnd(CMTime.fromMicroseconds(startUs), CMTime.fromMicroseconds(endUs)),
                nominalFrameRate = nominalFrameRate,
                minFrameDuration = minDeltaUs?.let { CMTime.fromMicroseconds(it) } ?: CMTime.invalid,
            )
        }

        /** A non-video track's range: its first sample to its duration. */
        private fun readTimeRange(extractor: MediaExtractor, index: Int, trackDurationUs: Long): CMTimeRange {
            extractor.selectTrack(index)
            val startUs = try {
                extractor.seekTo(0, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
                maxOf(0L, extractor.sampleTime)
            } finally {
                extractor.unselectTrack(index)
            }
            return CMTimeRange.fromStartEnd(
                CMTime.fromMicroseconds(startUs),
                CMTime.fromMicroseconds(maxOf(startUs, trackDurationUs)),
            )
        }

        /**
         * The transform a clockwise display rotation of [degrees] gives an encoded [width] × [height] frame, in the
         * form iOS's `preferredTransform` takes (y down, the content translated back to the origin): a portrait
         * recording's 90° is `(0, 1, -1, 0, height, 0)`.
         */
        fun preferredTransform(degrees: Int, width: Double, height: Double): CGAffineTransform =
            when (((degrees % 360) + 360) % 360) {
                90 -> CGAffineTransform(0.0, 1.0, -1.0, 0.0, height, 0.0)
                180 -> CGAffineTransform(-1.0, 0.0, 0.0, -1.0, width, height)
                270 -> CGAffineTransform(0.0, -1.0, 1.0, 0.0, 0.0, width)
                else -> CGAffineTransform.identity
            }

        private fun retrieverRotation(context: Context, uri: Uri): Int = withRetriever(context, uri) {
            extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull()
        } ?: 0

        private fun retrieverDurationUs(context: Context, uri: Uri): Long = withRetriever(context, uri) {
            extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()?.let { it * 1000 }
        } ?: 0L

        private fun <T> withRetriever(context: Context, uri: Uri, read: MediaMetadataRetriever.() -> T?): T? {
            val retriever = MediaMetadataRetriever()
            return try {
                retriever.setDataSource(context, uri)
                retriever.read()
            } catch (_: RuntimeException) {
                null
            } finally {
                retriever.release()
            }
        }
    }
}

/** A source's video track as the export reads it. */
internal data class SourceVideoTrack(
    /** The encoded frame size. */
    val naturalSize: CGSize,
    /** The rotation that uprights the encoded frame, as iOS's `preferredTransform`. */
    val preferredTransform: CGAffineTransform,
    val timeRange: CMTimeRange,
    /** Frames per second the container states; 0 when it states none. */
    val nominalFrameRate: Float,
    /** The shortest frame duration; invalid when the track has fewer than two frames. */
    val minFrameDuration: CMTime,
)
