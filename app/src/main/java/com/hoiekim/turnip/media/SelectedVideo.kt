package com.hoiekim.turnip.media

import com.hoiekim.turnip.cliplist.ClipListItem
import com.hoiekim.turnip.foundation.TimeInterval
import com.hoiekim.turnip.processing.DetectedClips
import com.hoiekim.turnip.processing.PartialPoseFrames
import java.util.UUID

/**
 * The hand-off from Home to the Processing screen, which consumes the picked video.
 *
 * Carries the readable [AVURLAsset] — for a gallery video its `content://` URI, which is what carries read access to
 * the file — rather than a bare path. MediaStore still stays out of the pipeline: consumers see the asset, not
 * `MediaAsset`.
 *
 * A value (equality by every field), so it can sit in the navigation state.
 */
data class SelectedVideo(
    /**
     * `MediaAsset.localIdentifier` of the source, kept so later screens can re-fetch metadata or write results back
     * next to the original; a draft's own identifier for a draft.
     */
    val assetIdentifier: String,
    /**
     * Readable asset. For gallery videos this is the MediaStore URI; for anything exported first (an edited or
     * high-frame-rate video) it reads a temp file — see `PhotoVideoResolver`.
     */
    val asset: AVURLAsset,
    val duration: TimeInterval,
    /**
     * Clips already detected for this video (with the frames they were scored from), when the camera scored it live
     * while it was being recorded (docs/LIVE_POSE.md). Home lands such a video on the clip list directly; null means
     * nothing has analyzed it yet and Home goes to Processing.
     */
    val detectedClips: DetectedClips? = null,
    /**
     * The pose frames the camera did score, when it scored this take live but not all of it. Processing then
     * analyzes only what they miss (`PoseBackfill`). Null when [detectedClips] is set, and for a video no live pass
     * ever saw.
     */
    val partialPose: PartialPoseFrames? = null,
    /**
     * The draft this is (`DraftStore`), for a camera take not in the gallery; `null` for a gallery video.
     * [assetIdentifier] is then the draft's own (`Draft.assetIdentifier`), and [asset] reads its take from the app's
     * storage.
     */
    val draftID: UUID? = null,
    /**
     * The clips a draft reopened from Home's Drafts row was left with, which Clip List starts from in place of
     * [detectedClips]' own; `null` for anything else.
     */
    val draftClips: List<ClipListItem>? = null,
)
