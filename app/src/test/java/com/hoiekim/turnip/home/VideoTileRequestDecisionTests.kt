package com.hoiekim.turnip.home

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pins the guard `VideoTileView.ThumbnailState.load` runs before issuing a thumbnail request. A tile's state
 * combination is unreachable without a view host, so the decision is the seam.
 */
class VideoTileRequestDecisionTests {
    @Test
    fun anEmptyTileRequestsOnAppearance() {
        assertTrue(
            VideoTileView.shouldRequestImage(
                hasImage = false, imageIsDegraded = false, hasRequestInFlight = false,
                loadedRevision = 0, revision = 0, replacingCurrentImage = false,
            ),
        )
    }

    @Test
    fun aDegradedImageIsRequestedAgainOnAppearance() {
        assertTrue(
            VideoTileView.shouldRequestImage(
                hasImage = true, imageIsDegraded = true, hasRequestInFlight = false,
                loadedRevision = 0, revision = 0, replacingCurrentImage = false,
            ),
        )
    }

    @Test
    fun aFinalImageAtTheCurrentRevisionIsNotRequestedAgain() {
        assertFalse(
            VideoTileView.shouldRequestImage(
                hasImage = true, imageIsDegraded = false, hasRequestInFlight = false,
                loadedRevision = 2, revision = 2, replacingCurrentImage = false,
            ),
        )
    }

    @Test
    fun anInFlightRequestIsNotDuplicatedOnAppearance() {
        assertFalse(
            VideoTileView.shouldRequestImage(
                hasImage = false, imageIsDegraded = false, hasRequestInFlight = true,
                loadedRevision = 0, revision = 0, replacingCurrentImage = false,
            ),
        )
    }

    @Test
    fun aFinalImageFromAnEarlierRevisionIsRequestedAgainOnAppearance() {
        // The replacement request was cancelled by a scroll before it delivered: the image on screen is
        // final-looking, no request is in flight, and this is the only path left that can repaint it.
        assertTrue(
            VideoTileView.shouldRequestImage(
                hasImage = true, imageIsDegraded = false, hasRequestInFlight = false,
                loadedRevision = 0, revision = 1, replacingCurrentImage = false,
            ),
        )
    }

    @Test
    fun aReplacementIsIssuedOverAFinalImageAtTheCurrentRevision() {
        assertTrue(
            VideoTileView.shouldRequestImage(
                hasImage = true, imageIsDegraded = false, hasRequestInFlight = false,
                loadedRevision = 2, revision = 2, replacingCurrentImage = true,
            ),
        )
    }

    @Test
    fun aReplacementIsIssuedEvenWhileAnEarlierRequestIsStillInFlight() {
        // The replacing path cancels what it finds before requesting, so an in-flight request is not a reason to
        // skip it.
        assertTrue(
            VideoTileView.shouldRequestImage(
                hasImage = true, imageIsDegraded = true, hasRequestInFlight = true,
                loadedRevision = 0, revision = 1, replacingCurrentImage = true,
            ),
        )
    }
}
