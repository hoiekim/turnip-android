package com.hoiekim.turnip.clipeditor

import com.hoiekim.turnip.foundation.CGFloat
import com.hoiekim.turnip.foundation.CGPoint

/**
 * A crop whose keyframes and resting framing all hold one zoom and one turn. A keyframe given an `autoCenter` is Auto
 * follow's in all three, so it starts hollow.
 */
fun FollowCrop.Companion.uniform(
    scale: CGFloat = 1.0,
    rotationRadians: Double = 0.0,
    keyframes: List<FollowKeyframe>,
    restingCenter: CGPoint,
    isAutoFollow: Boolean,
): FollowCrop = FollowCrop(
    keyframes = keyframes.map { keyframe ->
        val held = keyframe.copy(scale = scale, rotationRadians = rotationRadians)
        if (held.autoCenter != null) held.copy(autoScale = scale, autoRotationRadians = rotationRadians) else held
    },
    resting = FollowFraming(center = restingCenter, scale = scale, rotationRadians = rotationRadians),
    isAutoFollow = isAutoFollow,
)
