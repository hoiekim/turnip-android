package com.hoiekim.turnip.processing

import com.hoiekim.turnip.foundation.CMTime
import com.hoiekim.turnip.foundation.CMTimeRange
import com.hoiekim.turnip.media.*

/**
 * What a run reads off the video's file itself, apart from decoding its frames: on iOS the `AVURLAsset` loads
 * `loadTracks(withMediaType: .video)`, `load(.duration)`, the track's `load(.nominalFrameRate)` and
 * `load(.timeRange)`, and `VideoPoseArchive.Fingerprint.of(asset)`. iOS needs no seam here — its tests read a real
 * file `TestVideoWriter` writes — but a plain JVM test can't open a video ([AVURLAsset]'s loads run on the platform's
 * media stack), so the pipeline takes these through this interface: [MediaVideoAssetLoader] on the device, a fake
 * that describes the same file in the JVM tests.
 */
interface VideoAssetLoading {
    /** The asset's first video track, or null when it has none. Throws when the file can't be read. */
    suspend fun loadVideoTrack(asset: AVURLAsset): VideoAssetTrack?

    /** The asset's length, the container's own figure. Throws when the file can't be read. */
    suspend fun loadDuration(asset: AVURLAsset): CMTime

    /** The file's fingerprint ([VideoPoseArchive.Fingerprint.of]); null when it can't be read. */
    suspend fun fingerprint(asset: AVURLAsset): VideoPoseArchive.Fingerprint?
}

/**
 * A video track's timing, what the pipeline loads off `AVAssetTrack`: the rate it declares (0 when it declares
 * none) and the stretch of the file it spans.
 */
data class VideoAssetTrack(
    val nominalFrameRate: Float,
    val timeRange: CMTimeRange,
)

/** [VideoAssetLoading] over the asset's own loads ([AVURLAsset], [AVAssetTrack]), as the Swift pipeline reads them. */
class MediaVideoAssetLoader : VideoAssetLoading {
    override suspend fun loadVideoTrack(asset: AVURLAsset): VideoAssetTrack? {
        val track = asset.loadVideoTrack() ?: return null
        // The track's own duration from its start: `AVAssetTrack.timeRange` on iOS, whose duration is what the
        // pipeline reads; invalid when the header doesn't say, which leaves the progress total unknown.
        return VideoAssetTrack(
            nominalFrameRate = track.loadNominalFrameRate(),
            timeRange = CMTimeRange(CMTime.zero, track.duration),
        )
    }

    override suspend fun loadDuration(asset: AVURLAsset): CMTime = asset.loadDuration()

    override suspend fun fingerprint(asset: AVURLAsset): VideoPoseArchive.Fingerprint? =
        VideoPoseArchive.Fingerprint.of(asset)
}
