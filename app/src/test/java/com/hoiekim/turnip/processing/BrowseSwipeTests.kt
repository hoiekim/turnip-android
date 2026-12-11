package com.hoiekim.turnip.processing

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.tween
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowseSwipeTests {
    // The page follows the finger

    @Test
    fun testThePageFollowsARightDragOneToOneWhenThereIsAPreviousVideo() {
        assertEquals(140.0, BrowseSwipe.pageOffset(translation = 140.0, hasPrevious = true, hasNext = true), 0.0)
    }

    @Test
    fun testThePageFollowsALeftDragOneToOneWhenThereIsANextVideo() {
        assertEquals(-140.0, BrowseSwipe.pageOffset(translation = -140.0, hasPrevious = true, hasNext = true), 0.0)
    }

    /**
     * At the newest end of the grid a rightward drag has nowhere to land, so the page only gives a little — and
     * still in the direction the finger moved, not against it.
     */
    @Test
    fun testARightDragAtTheNewestEndOfTheGridMovesTheShortenedDistance() {
        val offset = BrowseSwipe.pageOffset(translation = 140.0, hasPrevious = false, hasNext = true)
        assertEquals(140 * BrowseSwipe.endOfGridResistance, offset, 0.0)
        assertTrue(offset > 0)
        assertTrue(offset < 140)
    }

    @Test
    fun testALeftDragAtTheOldestEndOfTheGridMovesTheShortenedDistance() {
        val offset = BrowseSwipe.pageOffset(translation = -140.0, hasPrevious = true, hasNext = false)
        assertEquals(-140 * BrowseSwipe.endOfGridResistance, offset, 0.0)
        assertTrue(offset < 0)
        assertTrue(offset > -140)
    }

    /** The direction with a neighbor is unaffected by the other end of the grid being reached. */
    @Test
    fun testTheShortenedTravelAppliesOnlyToTheDirectionWithNoNeighbor() {
        assertEquals(-140.0, BrowseSwipe.pageOffset(translation = -140.0, hasPrevious = false, hasNext = true), 0.0)
        assertEquals(140.0, BrowseSwipe.pageOffset(translation = 140.0, hasPrevious = true, hasNext = false), 0.0)
    }

    @Test
    fun testAnUnmovedDragLeavesThePageWhereItIs() {
        assertEquals(0.0, BrowseSwipe.pageOffset(translation = 0.0, hasPrevious = true, hasNext = true), 0.0)
    }

    /** A drag below the commit distance still moves the page: the feedback is what says the swipe was seen, whether
     * or not it will land. */
    @Test
    fun testAShortDragStillMovesThePage() {
        assertEquals(12.0, BrowseSwipe.pageOffset(translation = 12.0, hasPrevious = true, hasNext = true), 0.0)
    }

    // What letting go commits to

    @Test
    fun testARightDragPastTheCommitDistanceBrowsesToThePreviousVideo() {
        assertEquals(
            BrowseSwipe.Direction.previous,
            BrowseSwipe.commit(translation = 140.0, hasPrevious = true, hasNext = true),
        )
    }

    @Test
    fun testALeftDragPastTheCommitDistanceBrowsesToTheNextVideo() {
        assertEquals(
            BrowseSwipe.Direction.next,
            BrowseSwipe.commit(translation = -140.0, hasPrevious = true, hasNext = true),
        )
    }

    @Test
    fun testADragExactlyAtTheCommitDistanceBrowses() {
        assertEquals(
            BrowseSwipe.Direction.previous,
            BrowseSwipe.commit(translation = BrowseSwipe.commitDistance, hasPrevious = true, hasNext = true),
        )
    }

    @Test
    fun testADragShortOfTheCommitDistanceSpringsBackInsteadOfBrowsing() {
        assertNull(BrowseSwipe.commit(translation = BrowseSwipe.commitDistance - 1, hasPrevious = true, hasNext = true))
        assertNull(
            BrowseSwipe.commit(translation = -(BrowseSwipe.commitDistance - 1), hasPrevious = true, hasNext = true),
        )
    }

    @Test
    fun testAnUnmovedDragCommitsToNothing() {
        assertNull(BrowseSwipe.commit(translation = 0.0, hasPrevious = true, hasNext = true))
    }

    /** Not a wraparound carousel: a long drag off either end of the grid stays on the video it started on. */
    @Test
    fun testADragOffTheNewestEndOfTheGridCommitsToNothing() {
        assertNull(BrowseSwipe.commit(translation = 300.0, hasPrevious = false, hasNext = true))
    }

    @Test
    fun testADragOffTheOldestEndOfTheGridCommitsToNothing() {
        assertNull(BrowseSwipe.commit(translation = -300.0, hasPrevious = true, hasNext = false))
    }

    @Test
    fun testNeitherDirectionCommitsWhenTheGridHoldsOnlyThisVideo() {
        assertNull(BrowseSwipe.commit(translation = 300.0, hasPrevious = false, hasNext = false))
        assertNull(BrowseSwipe.commit(translation = -300.0, hasPrevious = false, hasNext = false))
    }

    // A flick commits a short drag

    /**
     * A quick flick lifts well short of `commitDistance`, but its projected end reaches far past the page — the
     * pager feel, where a fast short swipe turns the page.
     */
    @Test
    fun testAFlickShortOfTheCommitDistanceBrowsesWhenItsProjectedEndReachesFarEnough() {
        assertEquals(
            BrowseSwipe.Direction.previous,
            BrowseSwipe.commit(
                translation = 30.0, predictedTranslation = BrowseSwipe.flickDistance,
                hasPrevious = true, hasNext = true,
            ),
        )
        assertEquals(
            BrowseSwipe.Direction.next,
            BrowseSwipe.commit(
                translation = -30.0, predictedTranslation = -BrowseSwipe.flickDistance,
                hasPrevious = true, hasNext = true,
            ),
        )
    }

    @Test
    fun testASlowShortDragSpringsBackEvenWithItsProjectedEndKnown() {
        assertNull(
            BrowseSwipe.commit(
                translation = 30.0, predictedTranslation = BrowseSwipe.flickDistance - 1,
                hasPrevious = true, hasNext = true,
            ),
        )
    }

    /** A finger that reverses before lifting projects the other way; that is not a flick toward the neighbor the
     * drag uncovered. */
    @Test
    fun testAFlickProjectedAgainstTheDragDirectionSpringsBack() {
        assertNull(
            BrowseSwipe.commit(
                translation = 30.0, predictedTranslation = -BrowseSwipe.flickDistance,
                hasPrevious = true, hasNext = true,
            ),
        )
    }

    @Test
    fun testAFlickOffTheEndOfTheGridCommitsToNothing() {
        assertNull(
            BrowseSwipe.commit(
                translation = 30.0, predictedTranslation = BrowseSwipe.flickDistance,
                hasPrevious = false, hasNext = true,
            ),
        )
    }

    /** The projection never overrides a drag that already travelled far enough. */
    @Test
    fun testADragPastTheCommitDistanceBrowsesWhateverItsProjectedEnd() {
        assertEquals(
            BrowseSwipe.Direction.previous,
            BrowseSwipe.commit(
                translation = BrowseSwipe.commitDistance, predictedTranslation = 0.0,
                hasPrevious = true, hasNext = true,
            ),
        )
    }

    // A settle is keyed on every release

    /**
     * The paged view animates a settle only when the settle reads as changed, so two releases in a row with the same
     * slide must still differ, or the second one would cut.
     */
    @Test
    fun testEverySettleReadsAsAChangeEvenWithTheSameAnimation() {
        var settle = BrowseSwipe.Settle()
        val slide = tween<Float>(durationMillis = 300, easing = FastOutSlowInEasing)
        settle = settle.play(slide) {}
        val first = settle
        settle = settle.play(slide) {}
        assertNotEquals(first, settle)
        assertEquals(slide, settle.animation)
    }

    @Test
    fun testASettleRunsItsChange() {
        val settle = BrowseSwipe.Settle()
        var offset = 140.0
        settle.play(tween(durationMillis = 200, easing = LinearOutSlowInEasing)) { offset = 0.0 }
        assertEquals(0.0, offset, 0.0)
    }

    // A flick's projected end

    @Test
    fun testAFingerThatStoppedBeforeLiftingProjectsNoFurther() {
        assertEquals(40.0, BrowseSwipe.predictedEndTranslation(translation = 40.0, velocity = 0.0), 0.0)
    }

    @Test
    fun testAFlickProjectsAheadOfTheFingerByItsSpeed() {
        val predicted = BrowseSwipe.predictedEndTranslation(translation = 40.0, velocity = 1200.0)
        assertEquals(40.0 + 1200 * BrowseSwipe.projectionTime, predicted, 1e-9)
        val direction = BrowseSwipe.commit(40.0, predicted, hasPrevious = true, hasNext = true)
        assertEquals(BrowseSwipe.Direction.previous, direction)
    }

    /** A slow, short drag is a change of mind: its projection stays short of the flick distance. */
    @Test
    fun testASlowShortDragDoesNotProjectPastTheFlickDistance() {
        val predicted = BrowseSwipe.predictedEndTranslation(translation = -40.0, velocity = -200.0)
        assertNull(BrowseSwipe.commit(-40.0, predicted, hasPrevious = true, hasNext = true))
    }
}
