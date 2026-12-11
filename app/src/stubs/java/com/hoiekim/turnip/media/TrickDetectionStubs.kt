package com.hoiekim.turnip.media

import com.hoiekim.turnip.foundation.CGAffineTransform
import com.hoiekim.turnip.foundation.CGRect
import com.hoiekim.turnip.foundation.CGSize
import com.hoiekim.turnip.trickdetection.NormalizedRect

// Stubs for the trickdetection part (docs/PORTING.md §7): the members it uses of Turnip/Media/VideoTrackGeometry.swift,
// mirrored by PORTING.md's naming rules; every computed member is TODO("stub"). Deleted when the media port merges.

data class VideoTrackGeometry(
    val naturalSize: CGSize,
    val preferredTransform: CGAffineTransform,
) {
    val displayedSize: CGSize get() = TODO("stub")

    val uprightTransform: CGAffineTransform get() = TODO("stub")

    fun displayedCropRect(cropRect: NormalizedRect): CGRect? = TODO("stub")
}
