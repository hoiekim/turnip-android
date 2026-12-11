package com.hoiekim.turnip.media

import com.hoiekim.turnip.foundation.CGAffineTransform
import com.hoiekim.turnip.foundation.CGSize
import com.hoiekim.turnip.foundation.TimeInterval
import com.hoiekim.turnip.processing.*
import java.net.URI

// Stubs for the processing part (docs/PORTING.md §7): only the members it uses, mirroring Turnip/Media/*.swift.
// Everything with logic is TODO("stub").

/**
 * Turnip/Media/SelectedVideo.swift. `asset` (an `AVURLAsset` on iOS) is the readable video as a `java.net.URI`: a
 * `content://` URI for a gallery video, a `file://` URI for a draft's take — constructible in plain JVM tests, which
 * `android.net.Uri` is not, and turned into a `Uri` at the platform boundary.
 */
data class SelectedVideo(
    val assetIdentifier: String,
    val asset: URI,
    val duration: TimeInterval,
    val partialPose: PartialPoseFrames? = null,
)

/** Turnip/Media/VideoTrackGeometry.swift */
data class VideoTrackGeometry(val naturalSize: CGSize, val preferredTransform: CGAffineTransform) {
    val displayedSize: CGSize get() = TODO("stub")
}
