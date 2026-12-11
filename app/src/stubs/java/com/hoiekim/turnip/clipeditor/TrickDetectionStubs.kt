package com.hoiekim.turnip.clipeditor

import com.hoiekim.turnip.foundation.CGFloat
import com.hoiekim.turnip.foundation.CGPoint
import com.hoiekim.turnip.foundation.CGRect
import com.hoiekim.turnip.foundation.CGSize
import com.hoiekim.turnip.foundation.TimeInterval
import com.hoiekim.turnip.trickdetection.CropRectCalculator

// Stubs for the trickdetection part (docs/PORTING.md §7): the members it uses of Turnip/ClipEditor/FollowCrop.swift,
// ClipEditorSource.swift, ClipEditorStage.swift and ClipEditorViewModel.swift, mirrored by PORTING.md's naming
// rules. Literal constants and stored properties are declarations; every computed member is TODO("stub"). Deleted
// when the clipeditor port merges.

data class FollowFraming(
    val center: CGPoint,
    val scale: CGFloat,
    val rotationRadians: Double,
)

data class FollowKeyframe(
    val time: TimeInterval,
    val center: CGPoint,
    val scale: CGFloat = 1.0,
    val rotationRadians: Double = 0.0,
    val autoCenter: CGPoint? = null,
    val autoScale: CGFloat? = null,
    val autoRotationRadians: Double? = null,
)

data class FollowCrop(
    val keyframes: List<FollowKeyframe>,
    val resting: FollowFraming,
    val isAutoFollow: Boolean,
    val aspectRatio: CGFloat = defaultAspectRatio,
) {
    val path: FollowPath get() = TODO("stub")

    companion object {
        val defaultAspectRatio: CGFloat = CropRectCalculator().targetAspectRatio.toDouble()
    }
}

class FollowPath {
    val movingSpan: ClosedFloatingPointRange<TimeInterval>? get() = TODO("stub")

    fun framing(time: TimeInterval): FollowFraming = TODO("stub")

    fun center(time: TimeInterval): CGPoint = TODO("stub")
}

data class CropAdjustment(
    val scale: CGFloat,
    val rotationRadians: Double,
    val offset: CGSize,
) {
    companion object {
        val identity: CropAdjustment = CropAdjustment(scale = 1.0, rotationRadians = 0.0, offset = CGSize.zero)
    }
}

object ClipEditorStage {
    val aspectRatioRange: ClosedFloatingPointRange<CGFloat> = 0.5..2.0
}

class ClipEditorViewModel {
    companion object {
        fun markerBox(cropRect: CGRect, aspectRatio: CGFloat): CGRect = TODO("stub")
    }
}
