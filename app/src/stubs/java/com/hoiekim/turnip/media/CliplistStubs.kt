package com.hoiekim.turnip.media

import com.hoiekim.turnip.foundation.CGAffineTransform
import com.hoiekim.turnip.foundation.CGRect
import com.hoiekim.turnip.foundation.CGSize
import com.hoiekim.turnip.trickdetection.NormalizedRect

// Stubs for the cliplist part (docs/PORTING.md §7): deleted at merge, replaced by the real port.

data class VideoTrackGeometry(val naturalSize: CGSize, val preferredTransform: CGAffineTransform) {
    val displayedSize: CGSize get() = TODO("stub")

    fun displayedCropRect(cropRect: NormalizedRect): CGRect? = TODO("stub")
}

fun mayAutoplayVideoLoops(isVideoAutoplayEnabled: Boolean, isReduceMotionEnabled: Boolean): Boolean = TODO("stub")
