package com.hoiekim.turnip.processing

import android.graphics.Bitmap
import com.hoiekim.turnip.foundation.CGSize

/**
 * Loads a video's poster frame, aspect-fit into a size in pixels — null when the gallery has none to give. What
 * Processing draws for a video before its player has a frame to show. Called on the main thread.
 */
typealias PosterLoader = suspend (size: CGSize) -> Bitmap?

/**
 * A video one swipe away from the one Processing is showing: what it looks like while it slides in under the
 * finger, and how to land on it once the swipe commits. Processing never sees the gallery's own asset type;
 * whoever pushes it supplies both halves.
 */
data class BrowseNeighbor(
    /** The neighbor's poster frame, drawn on the page that slides in alongside the one leaving. */
    val poster: PosterLoader,
    /**
     * Resolves the neighbor and replaces this screen with it, on the main thread. Returns `false` when nothing
     * started — another resolution already in flight, or the neighbor gone from the gallery since the swipe began
     * — so the page it was carrying off screen can be brought back.
     */
    val browse: () -> Boolean,
)
