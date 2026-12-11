package com.hoiekim.turnip.clipeditor

import com.hoiekim.turnip.foundation.CGFloat
import com.hoiekim.turnip.foundation.CGPoint
import com.hoiekim.turnip.foundation.CGRect
import com.hoiekim.turnip.foundation.CGSize
import kotlin.math.max
import kotlin.math.min

/**
 * The clip editor's crop-stage geometry (`docs/UIUX.md` § "Clip Detail / Editor"): the crop marker is one rectangle
 * of the clip's shape on screen, and the video is laid out under it so the clip's crop rect lands exactly on the
 * marker — the video moves and scales per clip and per framing; the marker changes only when its corner handles
 * reshape it ([resizedMarker]). Shared by the editor's own stage and by `ClipExpansionContainer`'s flying card, which
 * must place the same player at the same spot. Pure functions, so the placement is unit-testable without a view.
 */
object ClipEditorStage {
    /** How far the marker stays in from the stage's side edges. */
    const val horizontalInset: CGFloat = 24.0

    /** How far the marker stays in from the stage's top and bottom edges. */
    const val verticalInset: CGFloat = 12.0

    /**
     * The shapes the marker's corner handles reach, width over height: from twice as tall as wide to twice as wide
     * as tall: past 9:16 and 16:9, the shapes a clip is usually shared at, and short of a sliver. The output's size
     * doesn't depend on it: export renders at no more than a 4K frame whatever the shape
     * (`ClipExportTransform.outputScale`).
     */
    val aspectRatioRange: ClosedFloatingPointRange<CGFloat> = 0.5..2.0

    /** The smallest a corner drag can draw the marker, on either side, in points. */
    const val minimumMarkerSide: CGFloat = 64.0

    /** A corner of the crop marker, each with a handle that reshapes it. */
    enum class Corner {
        topLeading,
        topTrailing,
        bottomLeading,
        bottomTrailing,
        ;

        /** Where this corner sits on `rect`. */
        fun point(rect: CGRect): CGPoint = when (this) {
            topLeading -> CGPoint(rect.minX, rect.minY)
            topTrailing -> CGPoint(rect.maxX, rect.minY)
            bottomLeading -> CGPoint(rect.minX, rect.maxY)
            bottomTrailing -> CGPoint(rect.maxX, rect.maxY)
        }

        /** The corner across from this one, which stays put while this one is dragged. */
        val opposite: Corner
            get() = when (this) {
                topLeading -> bottomTrailing
                topTrailing -> bottomLeading
                bottomLeading -> topTrailing
                bottomTrailing -> topLeading
            }
    }

    /**
     * `rect` shortened about its center, along its longer side, to the nearest shape in [aspectRatioRange];
     * unchanged when it is already in range.
     */
    fun clampedShape(rect: CGRect): CGRect {
        if (!(rect.width > 0 && rect.height > 0)) return rect
        val width = min(rect.width, rect.height * aspectRatioRange.endInclusive)
        val height = min(rect.height, width / aspectRatioRange.start)
        return CGRect(rect.midX - width / 2, rect.midY - height / 2, width, height)
    }

    /**
     * `marker` with `corner` dragged by `translation` and the corner across from it held still: kept inside `stage`
     * less the marker's insets, at least [minimumMarkerSide] on each side, and within [aspectRatioRange], which pulls
     * the dragged corner back toward the held one along the side that runs over.
     */
    fun resizedMarker(marker: CGRect, corner: Corner, translation: CGSize, stage: CGRect): CGRect {
        val available = stage.insetBy(horizontalInset, verticalInset)
        val anchor = corner.opposite.point(marker)
        val start = corner.point(marker)
        // +1 where the dragged corner lies right of / below the held one.
        val towardX: CGFloat = if (start.x >= anchor.x) 1.0 else -1.0
        val towardY: CGFloat = if (start.y >= anchor.y) 1.0 else -1.0
        val dragged = CGPoint(
            min(max(start.x + translation.width, available.minX), available.maxX),
            min(max(start.y + translation.height, available.minY), available.maxY),
        )
        var width = max((dragged.x - anchor.x) * towardX, minimumMarkerSide)
        var height = max((dragged.y - anchor.y) * towardY, minimumMarkerSide)
        width = min(width, height * aspectRatioRange.endInclusive)
        height = min(height, width / aspectRatioRange.start)
        return CGRect(
            if (towardX > 0) anchor.x else anchor.x - width,
            if (towardY > 0) anchor.y else anchor.y - height,
            width,
            height,
        )
    }

    /**
     * A corner handle's touch target: a square of `side` centered on `point`, slid back inside `stage` where it
     * would reach past an edge. Above the stage is the band a downward drag closes the editor from, and below it the
     * controls, so a handle never takes a touch from either: a marker set at the stage's insets has its top or
     * bottom handles' targets moved inward by the overlap, still `side` square and still over the corner.
     */
    fun handleTarget(point: CGPoint, side: CGFloat, stage: CGRect): CGRect {
        var x = point.x - side / 2
        var y = point.y - side / 2
        if (stage.width >= side) {
            x = min(max(x, stage.minX), stage.maxX - side)
        }
        if (stage.height >= side) {
            y = min(max(y, stage.minY), stage.maxY - side)
        }
        return CGRect(x, y, side, side)
    }

    /** Where the video is laid out on the stage, and how its displayed pixels map to points. */
    data class VideoPlacement(
        /**
         * The whole displayed frame's rect, in the stage's coordinates — routinely wider or taller than the screen,
         * since the crop rect alone has to fill the marker.
         */
        val frame: CGRect,
        /**
         * On-screen points per displayed pixel: the uniform scale that maps the crop rect onto the marker. A drag's
         * unit conversion (`ClipEditorViewModel.applyFollowGesture`).
         */
        val pointsPerDisplayedPixel: CGFloat,
    )

    /**
     * The largest rect of `aspectRatio` (width over height) centered in `stage` once the insets are taken off — the
     * crop marker's frame. It depends on the clip only through its shape, so every clip of one shape has the same
     * rect on a given device.
     */
    fun markerRect(stage: CGRect, aspectRatio: CGFloat): CGRect {
        val available = stage.insetBy(horizontalInset, verticalInset)
        if (!(available.width > 0 && available.height > 0 && aspectRatio > 0)) {
            return CGRect(CGPoint(stage.midX, stage.midY), CGSize.zero)
        }
        var size = CGSize(available.width, available.width / aspectRatio)
        if (size.height > available.height) {
            size = CGSize(available.height * aspectRatio, available.height)
        }
        return CGRect(available.midX - size.width / 2, available.midY - size.height / 2, size.width, size.height)
    }

    /**
     * Lays the displayed frame (`videoSize`, in displayed pixels) out so `cropRect` (in the same pixel space) fills
     * `marker`: one uniform scale fits the crop rect inside the marker — exactly, when the two share an aspect ratio,
     * which `CropRectCalculator` guarantees for its own rects — and the crop rect's center lands on the marker's.
     * `null` for degenerate inputs.
     */
    fun videoPlacement(videoSize: CGSize, cropRect: CGRect, marker: CGRect): VideoPlacement? {
        if (!(videoSize.width > 0 && videoSize.height > 0 &&
                cropRect.width > 0 && cropRect.height > 0 &&
                marker.width > 0 && marker.height > 0)
        ) {
            return null
        }
        val scale = min(marker.width / cropRect.width, marker.height / cropRect.height)
        val frame = CGRect(
            marker.midX - cropRect.midX * scale,
            marker.midY - cropRect.midY * scale,
            videoSize.width * scale,
            videoSize.height * scale,
        )
        return VideoPlacement(frame = frame, pointsPerDisplayedPixel = scale)
    }
}
