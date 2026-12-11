package com.hoiekim.turnip.livepose

import com.hoiekim.turnip.foundation.CGPoint
import com.hoiekim.turnip.pose.PoseKeypoint
import com.hoiekim.turnip.pose.PoseOverlayView

/**
 * The skeleton to draw for one pose, as points already mapped into the drawing surface's coordinates: a dot per
 * confident joint and a line per limb whose two joints are both confident. Pure so the filtering and pairing can be
 * tested without a preview; the caller supplies the coordinate mapping (on the camera, CameraX's coordinate
 * transform from the analysis frame to the preview, which accounts for rotation, mirroring and the fit).
 */
data class LivePoseOverlayGeometry(
    val joints: List<CGPoint>,
    val limbs: List<Limb>,
) {
    data class Limb(val start: CGPoint, val end: CGPoint)

    /**
     * Joints at or below `PoseKeypoint.confidenceThreshold` are left out entirely rather than drawn hollow as
     * `PoseOverlayView` does: on a live preview a guess drawn over the athlete reads as a wrong detection, not as a
     * guess.
     */
    constructor(keypoints: List<PoseKeypoint>, convert: (PoseKeypoint) -> CGPoint) : this(
        joints = usable(keypoints).map(convert),
        limbs = limbs(usable(keypoints), convert),
    )

    private companion object {
        fun usable(keypoints: List<PoseKeypoint>): List<PoseKeypoint> =
            keypoints.filter { it.confidence > PoseKeypoint.confidenceThreshold }

        fun limbs(usable: List<PoseKeypoint>, convert: (PoseKeypoint) -> CGPoint): List<Limb> {
            // The first joint of a name wins, as Swift's `uniquingKeysWith: { first, _ in first }`.
            val byName = LinkedHashMap<String, PoseKeypoint>()
            for (keypoint in usable) byName.putIfAbsent(keypoint.name, keypoint)
            return PoseOverlayView.edges.mapNotNull { (firstName, secondName) ->
                val first = byName[firstName] ?: return@mapNotNull null
                val second = byName[secondName] ?: return@mapNotNull null
                Limb(start = convert(first), end = convert(second))
            }
        }
    }
}
