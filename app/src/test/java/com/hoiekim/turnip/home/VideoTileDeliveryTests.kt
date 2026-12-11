package com.hoiekim.turnip.home

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pins which thumbnail deliveries mark a tile's revision as loaded. The handler that consumes this runs inside
 * `VideoTileView.ThumbnailState.load` against Compose state, so the decision is the seam.
 */
class VideoTileDeliveryTests {
    @Test
    fun aFinalImageLoadsTheRequestedRevision() {
        assertTrue(VideoTileView.deliveryLoadsRevision(hasResult = true, isDegraded = false))
    }

    @Test
    fun aFinalCallbackCarryingNoImageDoesNotLoadTheRequestedRevision() {
        // A failed replacement request ends without repainting: the previous revision's thumbnail is still on
        // screen, and this is the only signal that keeps the appearance path open for it.
        assertFalse(VideoTileView.deliveryLoadsRevision(hasResult = false, isDegraded = false))
    }

    @Test
    fun aDegradedImageDoesNotLoadTheRequestedRevision() {
        assertFalse(VideoTileView.deliveryLoadsRevision(hasResult = true, isDegraded = true))
    }

    @Test
    fun aDegradedCallbackCarryingNoImageDoesNotLoadTheRequestedRevision() {
        assertFalse(VideoTileView.deliveryLoadsRevision(hasResult = false, isDegraded = true))
    }
}
