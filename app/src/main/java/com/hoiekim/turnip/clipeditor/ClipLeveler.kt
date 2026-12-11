package com.hoiekim.turnip.clipeditor

import com.hoiekim.turnip.media.AVURLAsset
import com.hoiekim.turnip.media.RollTrack
import com.hoiekim.turnip.trickdetection.TrickWindow

/**
 * What Auto rotate asks: the rotation that levels a clip window. The take's own roll track (`RollTrack`, written by
 * the in-app camera) answers when there is one — the phone's gravity reading is the roll, whatever the picture shows.
 * A video with no track, which is every imported one, falls back to reading the horizon off the picture
 * ([HorizonLeveler]), which is a guess: it is right on a sky-over-ground scene and confidently wrong in a gym, which
 * is why the editor's Reset rotate exists.
 */
object ClipLeveler {
    /**
     * The leveling rotation for `window`, in [CropAdjustment.rotationRadians]'s convention, or `null` when nothing
     * could be measured: a track with no sample in the window, or no track and no horizon. Throws only on
     * cancellation or an unreadable file. `asset` is the video's URI (`MediaAsset.contentUri`, or a file's).
     */
    suspend fun levelingRotation(asset: String, window: TrickWindow): Double? {
        val tilts = RollTrack.tilts(AVURLAsset.of(asset), window)
        if (tilts != null) {
            return HorizonLeveler.levelingRotation(tilts)
        }
        return HorizonLeveler.levelingRotation(asset, window)
    }
}
