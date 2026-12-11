package com.hoiekim.turnip.designsystem

import com.hoiekim.turnip.foundation.CGFloat
import com.hoiekim.turnip.foundation.CGPoint
import com.hoiekim.turnip.foundation.CGRect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The uncropping flight geometry both expansion containers draw with: the card's window must start as exactly what
 * the tile shows, end as the whole content, and scale width and height by one factor the whole way.
 */
class ExpansionFlightGeometryTests {
    private val tile = CGRect(200.0, 100.0, 176.0, 176.0)
    private val destination = CGRect(51.0, 129.0, 290.0, 515.0)

    @Test
    fun startsOnTheTileShowingTheFocusRectsCenterSquare() {
        val focus = CGRect(CGPoint.zero, destination.size)
        val geometry = ExpansionFlightGeometry.resolve(
            progress = 0.0,
            sourceFrame = tile,
            destination = destination,
            focus = focus,
        )
        assertEquals(tile, geometry.rect)
        // A square tile aspect-fills the portrait focus rect, so it shows its center square.
        assertEquals(290.0, geometry.region.width, 0.001)
        assertEquals(290.0, geometry.region.height, 0.001)
        assertEquals(focus.midX, geometry.region.midX, 0.001)
        assertEquals(focus.midY, geometry.region.midY, 0.001)
        assertEquals(176.0 / 290.0, geometry.scale, 0.0001)
    }

    @Test
    fun endsOnTheDestinationShowingTheWholeContent() {
        val focus = CGRect(40.0, 80.0, 120.0, 200.0)
        val geometry = ExpansionFlightGeometry.resolve(
            progress = 1.0,
            sourceFrame = tile,
            destination = destination,
            focus = focus,
        )
        assertEquals(destination, geometry.rect)
        assertEquals(CGRect(CGPoint.zero, destination.size), geometry.region)
        assertEquals(1.0, geometry.scale, 0.0001)
    }

    @Test
    fun regionAlwaysMapsOntoRectByOneUniformScale() {
        val focus = CGRect(40.0, 80.0, 120.0, 200.0)
        for (step in 0..10) {
            val progress = step.toDouble() / 10
            val geometry = ExpansionFlightGeometry.resolve(
                progress = progress,
                sourceFrame = tile,
                destination = destination,
                focus = focus,
            )
            assertEquals(geometry.rect.width, geometry.region.width * geometry.scale, 0.001)
            assertEquals(geometry.rect.height, geometry.region.height * geometry.scale, 0.001)
        }
    }

    @Test
    fun subFocusRectStartsOnItsOwnCenterSquare() {
        val focus = CGRect(40.0, 80.0, 120.0, 200.0)
        val geometry = ExpansionFlightGeometry.resolve(
            progress = 0.0,
            sourceFrame = tile,
            destination = destination,
            focus = focus,
        )
        assertEquals(120.0, geometry.region.width, 0.001)
        assertEquals(120.0, geometry.region.height, 0.001)
        assertEquals(100.0, geometry.region.midX, 0.001)
        assertEquals(180.0, geometry.region.midY, 0.001)
    }

    @Test
    fun degenerateFocusFallsBackToTheWholeContent() {
        val geometry = ExpansionFlightGeometry.resolve(
            progress = 0.0,
            sourceFrame = tile,
            destination = destination,
            focus = CGRect.zero,
        )
        assertEquals(290.0, geometry.region.width, 0.001)
        assertEquals(290.0, geometry.region.height, 0.001)
    }

    @Test
    fun scrubEasingIsSymmetricAndBounded() {
        assertEquals(0.0, FlightScrubber.easeInOut(0.0), 0.0001)
        assertEquals(0.5, FlightScrubber.easeInOut(0.5), 0.0001)
        assertEquals(1.0, FlightScrubber.easeInOut(1.0), 0.0001)
        assertTrue(FlightScrubber.easeInOut(0.25) < 0.25)
        assertTrue(FlightScrubber.easeInOut(0.75) > 0.75)
    }

    /**
     * Each cross-fading layer's opacity is a function of the card's travel that spans the whole flight, crosses half
     * exactly at its inflection, and holds near its start value until close to it. Checked for the shipped constants
     * and for a sweep of others, since where the inflections sit and how steep the halves are is tuning, not
     * behaviour.
     */
    @Test
    fun crossfadeOpacityCrossesHalfAtTheInflectionAndSpansTheFlight() {
        val chrome = ExpansionFlightGeometry.chromeCrossfadeInflection
        val scrim = ExpansionFlightGeometry.scrimCrossfadeInflection
        val layers: List<Pair<CGFloat, CGFloat>> = listOf(
            chrome to ExpansionFlightGeometry.chromeCrossfadeSteepness,
            scrim to ExpansionFlightGeometry.scrimCrossfadeSteepness,
            0.2 to 3.0,
            0.5 to 3.0,
            0.8 to 5.0,
        )
        for ((inflection, steepness) in layers) {
            val opacity = { progress: CGFloat ->
                ExpansionFlightGeometry.crossfadeOpacity(progress, inflection, steepness)
            }
            assertEquals(0.0, opacity(0.0), 0.0001)
            assertEquals(1.0, opacity(1.0), 0.0001)
            assertEquals(0.5, opacity(inflection), 0.0001)
            // Still within a few percent of its start value halfway to the inflection.
            assertTrue(opacity(inflection / 2) < 0.1)
            // Monotonic.
            var last = -1.0
            for (step in 0..20) {
                val value = opacity(step.toDouble() / 20)
                assertTrue(value >= last)
                last = value
            }
        }
    }

    @Test
    fun dismissDragMapsLinearlyOntoProgress() {
        val travel = ExpansionFlightGeometry.dismissTravel
        assertEquals(1.0, ExpansionFlightGeometry.progress(translation = 0.0), 0.0)
        assertEquals(0.75, ExpansionFlightGeometry.progress(translation = travel / 4), 0.0001)
        assertEquals(0.0, ExpansionFlightGeometry.progress(translation = travel * 2), 0.0)
        assertEquals("an upward drag stays put", 1.0, ExpansionFlightGeometry.progress(translation = -50.0), 0.0)
    }

    @Test
    fun dismissCommitsPastTheCommitDistanceOrOnAFlick() {
        val distance = ExpansionFlightGeometry.dismissCommitDistance
        val flick = ExpansionFlightGeometry.dismissFlickDistance
        assertTrue(ExpansionFlightGeometry.dismissCommits(translation = distance, predictedTranslation = distance))
        assertTrue(
            "a drag that went far enough closes even if it stopped before lifting",
            ExpansionFlightGeometry.dismissCommits(translation = distance, predictedTranslation = 0.0),
        )
        assertTrue(
            "a quick short flick closes",
            ExpansionFlightGeometry.dismissCommits(translation = 30.0, predictedTranslation = flick),
        )
    }

    @Test
    fun shortDismissDragSpringsBack() {
        val distance = ExpansionFlightGeometry.dismissCommitDistance
        val flick = ExpansionFlightGeometry.dismissFlickDistance
        assertFalse(ExpansionFlightGeometry.dismissCommits(translation = 13.0, predictedTranslation = 13.0))
        assertFalse(
            ExpansionFlightGeometry.dismissCommits(translation = distance - 1, predictedTranslation = distance - 1),
        )
        assertFalse(
            "still moving down at release, but too slowly to count as a flick",
            ExpansionFlightGeometry.dismissCommits(translation = 30.0, predictedTranslation = flick - 1),
        )
        assertFalse(
            "released moving back up",
            ExpansionFlightGeometry.dismissCommits(translation = 30.0, predictedTranslation = -20.0),
        )
    }
}
