package com.hoiekim.turnip.livepose

import com.hoiekim.turnip.pose.PoseKeypoint

/**
 * Rotates frame-normalized keypoints between the two orientations the live path straddles.
 *
 * The analysis use case hands over buffers in the sensor's own orientation (rotating them physically is expensive),
 * while the recorder writes its orientation as the file's rotation hint and the file-based sampler renders through
 * it. [relativeDegrees] gives the rotation between the two, which `PoseInputPreparer.prepare` applies to the frame
 * before letterboxing, so scored keypoints already arrive in the file's display orientation. [rotated] takes them
 * from there to capture-device space for the camera preview's overlay.
 *
 * Angles follow iOS's `AVCaptureConnection.videoRotationAngle`, which CameraX's rotation degrees share: degrees
 * clockwise, a multiple of 90. An angle that is not a multiple of 90 leaves the keypoints untouched — no camera
 * reports one, and guessing a mapping would be worse than an unrotated skeleton.
 */
object LivePoseKeypointRotation {
    /** A unit-square point, the named `(x:, y:)` pair [rotatedPoint] returns. */
    data class Point(val x: Float, val y: Float)

    /** The rotation that takes the producer's frame to the consumer's. */
    fun relativeDegrees(producer: Int, consumer: Int): Int = ((consumer - producer) % 360 + 360) % 360

    fun rotated(keypoints: List<PoseKeypoint>, degrees: Int): List<PoseKeypoint> {
        val turn = (degrees % 360 + 360) % 360
        if (turn == 0) return keypoints
        return keypoints.map { keypoint ->
            val (x, y) = rotatedPoint(keypoint.x, keypoint.y, turn)
            PoseKeypoint(name = keypoint.name, y = y, x = x, confidence = keypoint.confidence)
        }
    }

    /** A unit-square point after a clockwise quarter-turn rotation of the image it sits in. */
    fun rotatedPoint(x: Float, y: Float, degrees: Int): Point = when ((degrees % 360 + 360) % 360) {
        90 -> Point(x = 1 - y, y = x)
        180 -> Point(x = 1 - x, y = 1 - y)
        270 -> Point(x = y, y = 1 - x)
        else -> Point(x = x, y = y)
    }
}
