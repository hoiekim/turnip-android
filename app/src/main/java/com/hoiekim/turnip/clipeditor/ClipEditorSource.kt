package com.hoiekim.turnip.clipeditor

import com.hoiekim.turnip.foundation.CGFloat
import com.hoiekim.turnip.foundation.CGSize
import com.hoiekim.turnip.pose.PoseFrameResult
import com.hoiekim.turnip.trickdetection.NormalizedRect
import com.hoiekim.turnip.trickdetection.TrickWindow

/**
 * The video turned, zoomed and moved about the clip's crop rect's center while the crop rect's marker stays fixed on
 * screen — equivalent to moving the crop rect the opposite way in the source's frame. What `ClipExportTransform`
 * renders one moment of a follow crop through, and the terms Auto follow's one-keyframe fit is worked out in
 * (`ClipEditorViewModel.autoCropAdjustment`). Identity reproduces the crop rect's own framing.
 *
 * Plain [Double] fields rather than a UI angle type: this type flows into `ClipExportTransform`, which has no UI
 * dependency.
 */
data class CropAdjustment(
    val scale: CGFloat,
    val rotationRadians: Double,
    val offset: CGSize,
) {
    companion object {
        val identity = CropAdjustment(scale = 1.0, rotationRadians = 0.0, offset = CGSize.zero)
    }
}

/**
 * What the clip editor opens with (`docs/UIUX.md` § "Clip Detail / Editor").
 *
 * [poseFrames] carries *every* sampled frame, not just the window's: dragging a handle outward pulls new frames into
 * the window, and Auto follow fits whichever frames the trimmed window holds.
 *
 * [followCrop] is the clip's as `ClipListItem` carries it: a clip with no follow crop yet opens on Auto follow's.
 *
 * [otherPoses] is the rest of the take's pose, for a clip of one person: what Auto follow fills the frames their own
 * track has nothing for from ([FollowPose]). Empty for a clip with no person, whose [poseFrames] already cover every
 * frame.
 *
 * [asset] is iOS's `AVAsset`: the video's URI as a string, a `content://` URI from MediaStore
 * (`MediaAsset.contentUri`) or a `file://` URI for a file of the app's own.
 */
class ClipEditorSource(
    val window: TrickWindow,
    val cropRect: NormalizedRect,
    val followCrop: FollowCrop? = null,
    val asset: String,
    val poseFrames: List<PoseFrameResult>,
    val otherPoses: List<List<PoseFrameResult>> = emptyList(),
)

/**
 * The editor's edits, committed on back-navigation: the design doc wants no separate save step, so the view hands
 * `result` to its commit closure when the editor disappears, and the clip list applies it to its item.
 *
 * A [followCrop] the editor only ever showed as Auto follow's for the window it opened with comes back `null`, as it
 * went in.
 */
data class ClipEditorResult(
    val window: TrickWindow,
    val cropRect: NormalizedRect,
    val followCrop: FollowCrop? = null,
)
