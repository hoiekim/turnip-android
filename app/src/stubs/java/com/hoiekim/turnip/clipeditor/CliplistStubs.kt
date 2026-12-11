package com.hoiekim.turnip.clipeditor

import com.hoiekim.turnip.foundation.CGFloat
import com.hoiekim.turnip.foundation.CGPoint
import com.hoiekim.turnip.foundation.CGRect
import com.hoiekim.turnip.foundation.CGSize
import com.hoiekim.turnip.foundation.TimeInterval
import com.hoiekim.turnip.pose.PoseFrameResult
import com.hoiekim.turnip.trickdetection.NormalizedRect
import com.hoiekim.turnip.trickdetection.TrickWindow
import kotlinx.serialization.Contextual
import kotlinx.serialization.Serializable
import java.net.URI

// Stubs for the cliplist part (docs/PORTING.md §7): deleted at merge, replaced by the real port.

data class CropAdjustment(val scale: CGFloat, val rotationRadians: Double, val offset: CGSize) {
    companion object {
        val identity = CropAdjustment(1.0, 0.0, CGSize.zero)
    }
}

@Serializable
data class FollowFraming(@Contextual val center: CGPoint, val scale: CGFloat, val rotationRadians: Double)

@Serializable
data class FollowKeyframe(
    val time: TimeInterval,
    @Contextual val center: CGPoint,
    val scale: CGFloat = 1.0,
    val rotationRadians: Double = 0.0,
    @Contextual val autoCenter: CGPoint? = null,
    val autoScale: CGFloat? = null,
    val autoRotationRadians: Double? = null,
) {
    val framing: FollowFraming get() = TODO("stub")
}

@Serializable
data class FollowCrop(
    val keyframes: List<FollowKeyframe>,
    val resting: FollowFraming,
    val isAutoFollow: Boolean,
    val aspectRatio: CGFloat = defaultAspectRatio,
) {
    val path: FollowPath get() = TODO("stub")

    val isUntouchedAutoFollow: Boolean get() = TODO("stub")

    companion object {
        val defaultAspectRatio: CGFloat = 9.0 / 16.0
    }
}

class FollowPath {
    fun framing(time: TimeInterval): FollowFraming = TODO("stub")

    fun center(time: TimeInterval): CGPoint = TODO("stub")
}

/** FollowCropFixture (a clipeditor test helper). */
fun FollowCrop.Companion.uniform(
    scale: CGFloat = 1.0,
    rotationRadians: Double = 0.0,
    keyframes: List<FollowKeyframe>,
    restingCenter: CGPoint,
    isAutoFollow: Boolean,
): FollowCrop = TODO("stub")

data class ClipEditorSource(
    val window: TrickWindow,
    val cropRect: NormalizedRect,
    val followCrop: FollowCrop? = null,
    val asset: URI,
    val poseFrames: List<PoseFrameResult>,
    val otherPoses: List<List<PoseFrameResult>> = emptyList(),
)

data class ClipEditorResult(val window: TrickWindow, val cropRect: NormalizedRect, val followCrop: FollowCrop? = null)

class ClipEditorViewModel private constructor() {
    companion object {
        val minimumClipDuration: TimeInterval = 0.5

        fun clamped(window: TrickWindow, duration: TimeInterval): TrickWindow = TODO("stub")

        fun markerBox(cropRect: CGRect, aspectRatio: CGFloat): CGRect = TODO("stub")
    }
}

class AutoFollow {
    fun defaultCrop(
        poseFrames: List<PoseFrameResult>,
        window: TrickWindow,
        cropRect: CGRect,
        videoSize: CGSize,
        rotationRadians: Double = 0.0,
    ): FollowCrop = TODO("stub")
}

object FollowPose {
    fun frames(
        own: List<PoseFrameResult>,
        others: List<List<PoseFrameResult>>,
        renderedPixelSize: CGSize,
    ): List<PoseFrameResult> = TODO("stub")
}
