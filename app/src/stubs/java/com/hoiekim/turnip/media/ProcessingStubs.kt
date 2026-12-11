package com.hoiekim.turnip.media

import android.media.MediaMetadataRetriever
import com.hoiekim.turnip.foundation.CGAffineTransform
import com.hoiekim.turnip.foundation.CGSize
import com.hoiekim.turnip.foundation.CMTime
import com.hoiekim.turnip.foundation.TimeInterval
import com.hoiekim.turnip.processing.*
import java.io.File
import java.net.URI

// Stubs for the processing part (docs/PORTING.md §7): only the members it uses, mirroring Turnip/Media/*.swift.
// Everything with logic is TODO("stub").

/**
 * `AVURLAsset`'s counterpart (the media port's `AVURLAsset.kt`): a readable video at a `content://` or `file:` URI.
 */
data class AVURLAsset(val url: URI) {
    constructor(file: File) : this(file.toURI())

    suspend fun loadDuration(): CMTime = TODO("stub")

    suspend fun loadVideoTrack(): AVAssetTrack? = TODO("stub")

    fun makeMetadataRetriever(): MediaMetadataRetriever = TODO("stub")
}

/** `AVAssetTrack`'s counterpart (the media port's `AVURLAsset.kt`). */
class AVAssetTrack private constructor() {
    val naturalSize: CGSize get() = TODO("stub")
    val preferredTransform: CGAffineTransform get() = TODO("stub")
    val duration: CMTime get() = TODO("stub")

    suspend fun loadNominalFrameRate(): Float = TODO("stub")
}

/** Turnip/Media/SelectedVideo.swift */
data class SelectedVideo(
    val assetIdentifier: String,
    val asset: AVURLAsset,
    val duration: TimeInterval,
    val partialPose: PartialPoseFrames? = null,
)

/** Turnip/Media/VideoTrackGeometry.swift */
data class VideoTrackGeometry(val naturalSize: CGSize, val preferredTransform: CGAffineTransform) {
    val displayedSize: CGSize get() = TODO("stub")
}
