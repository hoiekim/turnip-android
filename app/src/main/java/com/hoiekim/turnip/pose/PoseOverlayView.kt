package com.hoiekim.turnip.pose

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import com.hoiekim.turnip.foundation.CGFloat
import com.hoiekim.turnip.foundation.CGPoint
import com.hoiekim.turnip.foundation.CGSize

/**
 * One frame's 17 keypoints drawn over the video, so the pose the model scored can be checked against what the frame
 * actually shows. Joints above [PoseKeypoint.confidenceThreshold] draw filled, with the COCO skeleton between them;
 * the rest draw hollow, so a low-confidence guess is visible as a guess rather than hidden.
 *
 * Keypoints are frame-normalized in display orientation (the sampler's render space), so the canvas must have the
 * displayed video's aspect ratio for a plain multiply to land on the right pixel — `ProcessingView` lays it out in
 * the aspect-fit rect of the displayed size.
 */
@Composable
fun PoseOverlayView(keypoints: List<PoseKeypoint>, modifier: Modifier = Modifier) {
    // A `Canvas` takes no pointer input, so touches fall through to the video as with `allowsHitTesting(false)`.
    Canvas(modifier = modifier.clearAndSetSemantics {}) {
        val canvasSize = CGSize(size.width.toDouble(), size.height.toDouble())
        val byName = mutableMapOf<String, PoseKeypoint>()
        for (keypoint in keypoints) {
            byName.putIfAbsent(keypoint.name, keypoint)
        }
        for (edge in PoseOverlayView.edges) {
            val first = byName[edge.first] ?: continue
            val second = byName[edge.second] ?: continue
            if (!first.isUsable || !second.isUsable) continue
            drawLine(
                color = PoseOverlayView.usableColor,
                start = PoseOverlayView.point(first, canvasSize).offset,
                end = PoseOverlayView.point(second, canvasSize).offset,
                strokeWidth = 2.dp.toPx(),
            )
        }
        val radius = PoseOverlayView.jointRadius.toFloat().dp.toPx()
        for (keypoint in keypoints) {
            val center = PoseOverlayView.point(keypoint, canvasSize).offset
            if (keypoint.isUsable) {
                drawCircle(color = PoseOverlayView.usableColor, radius = radius, center = center)
            } else {
                drawCircle(
                    color = PoseOverlayView.guessColor,
                    radius = radius,
                    center = center,
                    style = Stroke(width = 1.5f.dp.toPx()),
                )
            }
        }
    }
}

/** [PoseOverlayView]'s static math, beside the composable as the Swift view's `static` members. */
object PoseOverlayView {
    /** COCO-17 limb pairs, by [PoseKeypoint.names]. */
    val edges: List<Pair<String, String>> = listOf(
        "left_shoulder" to "right_shoulder", "left_hip" to "right_hip",
        "left_shoulder" to "left_hip", "right_shoulder" to "right_hip",
        "left_shoulder" to "left_elbow", "left_elbow" to "left_wrist",
        "right_shoulder" to "right_elbow", "right_elbow" to "right_wrist",
        "left_hip" to "left_knee", "left_knee" to "left_ankle",
        "right_hip" to "right_knee", "right_knee" to "right_ankle",
        "nose" to "left_eye", "nose" to "right_eye",
        "left_eye" to "left_ear", "right_eye" to "right_ear",
    )

    internal const val jointRadius: CGFloat = 4.0

    /** SwiftUI's `.green` as the always-dark app renders it (iOS dark-mode system green). */
    internal val usableColor = Color(0xFF30D158)

    /** SwiftUI's `.red` as the always-dark app renders it (iOS dark-mode system red). */
    internal val guessColor = Color(0xFFFF453A)

    /**
     * Frame-normalized keypoint → canvas point. Not clamped: a joint the model put in the letterbox pad reports
     * outside [0, 1] (see [PoseKeypoint]), and drawing it off-canvas is the honest rendering of that.
     */
    fun point(keypoint: PoseKeypoint, size: CGSize): CGPoint =
        CGPoint(x = keypoint.x.toDouble() * size.width, y = keypoint.y.toDouble() * size.height)
}

private val PoseKeypoint.isUsable: Boolean
    get() = confidence > PoseKeypoint.confidenceThreshold

private val CGPoint.offset: Offset
    get() = Offset(x.toFloat(), y.toFloat())
