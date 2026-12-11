package com.hoiekim.turnip.drafts

import android.graphics.Bitmap
import com.hoiekim.turnip.cliplist.ClipAssetReader
import com.hoiekim.turnip.cliplist.MediaClipAssetReader
import com.hoiekim.turnip.foundation.CGSize
import com.hoiekim.turnip.foundation.CMTime
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.net.URI

/** A still of a draft's take, where a video in the gallery has its gallery thumbnail. */
object TakePoster {
    /** One decode at a time; `Mutex` hands the lock over in the order asked. */
    private val queue = Mutex()

    /**
     * The frame [fraction] of the way into [asset], upright, no larger than [maxPixelSize].
     *
     * One decode at a time, in the order asked, as `ClipThumbnailLoader` decodes: first frames decoded side by side
     * can come back all zeros, a solid green tile, on the iOS simulator at least.
     */
    suspend fun image(
        asset: URI,
        fraction: Double = 0.0,
        maxPixelSize: CGSize,
        reader: ClipAssetReader = MediaClipAssetReader(),
    ): Bitmap? = queue.withLock { frame(asset, fraction, maxPixelSize, reader) }

    private suspend fun frame(asset: URI, fraction: Double, maxPixelSize: CGSize, reader: ClipAssetReader): Bitmap? {
        var time = 0.0
        val seconds = if (fraction > 0) reader.duration(asset) else null
        if (seconds != null && seconds.isFinite()) {
            time = CMTime.of(seconds * fraction, 600).seconds
        }
        // `AVAssetImageGenerator`'s default tolerances are unbounded: any nearby frame will do.
        return reader.frame(asset, time, Double.POSITIVE_INFINITY, maxPixelSize)
    }
}
