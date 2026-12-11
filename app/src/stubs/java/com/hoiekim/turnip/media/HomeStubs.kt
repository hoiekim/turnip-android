package com.hoiekim.turnip.media

import com.hoiekim.turnip.cliplist.ClipListItem
import com.hoiekim.turnip.foundation.TimeInterval
import com.hoiekim.turnip.processing.DetectedClips
import com.hoiekim.turnip.processing.PartialPoseFrames
import java.net.URI
import java.util.UUID

// Stub for the home part (docs/PORTING.md §7): replaced by the real port of Turnip/Media/SelectedVideo.swift.
// `asset` is `AVURLAsset`'s counterpart: the video's readable URI (`content://` for a library video, `file:` for a
// draft's take or a composition export).
data class SelectedVideo(
    val assetIdentifier: String,
    val asset: URI,
    val duration: TimeInterval,
    val detectedClips: DetectedClips? = null,
    val partialPose: PartialPoseFrames? = null,
    val draftID: UUID? = null,
    val draftClips: List<ClipListItem>? = null,
)
