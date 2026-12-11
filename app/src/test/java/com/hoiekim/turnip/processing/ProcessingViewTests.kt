package com.hoiekim.turnip.processing

import com.hoiekim.turnip.foundation.CGRect
import com.hoiekim.turnip.foundation.CGSize
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** `ProcessingView`'s statics: the letterbox the pose overlay and the video frame it reports share, and drag rules. */
class ProcessingViewTests {
    // The letterboxed video rect (AVMakeRect)

    @Test
    fun testALandscapeVideoLetterboxesAcrossATallWindow() {
        val rect = ProcessingView.aspectFitRect(CGSize(1920.0, 1080.0), CGRect(0.0, 0.0, 390.0, 844.0))
        assertEquals(0.0, rect.minX, 1e-9)
        assertEquals(390.0, rect.width, 1e-9)
        assertEquals(390.0 * 1080 / 1920, rect.height, 1e-9)
        assertEquals(422.0, rect.midY, 1e-9)
    }

    @Test
    fun testAPortraitVideoPillarboxesInsideAWideRect() {
        val rect = ProcessingView.aspectFitRect(CGSize(1080.0, 1920.0), CGRect(10.0, 20.0, 800.0, 400.0))
        assertEquals(400.0, rect.height, 1e-9)
        assertEquals(400.0 * 1080 / 1920, rect.width, 1e-9)
        assertEquals(20.0, rect.minY, 1e-9)
        assertEquals(410.0, rect.midX, 1e-9)
    }

    @Test
    fun testAVideoOfTheWindowsOwnShapeFillsIt() {
        val window = CGRect(0.0, 0.0, 390.0, 844.0)
        assertEquals(window, ProcessingView.aspectFitRect(CGSize(780.0, 1688.0), window))
    }

    @Test
    fun testADegenerateAspectRatioGivesAnEmptyRectAtTheCenter() {
        val rect = ProcessingView.aspectFitRect(CGSize.zero, CGRect(0.0, 0.0, 390.0, 844.0))
        assertEquals(CGRect(195.0, 422.0, 0.0, 0.0), rect)
    }

    // Which axis a drag takes

    @Test
    fun testAMostlyDownwardDragIsADismiss() {
        assertTrue(ProcessingView.isDownwardTranslation(CGSize(10.0, 30.0)))
    }

    @Test
    fun testAMostlySidewaysDragIsABrowse() {
        assertFalse(ProcessingView.isDownwardTranslation(CGSize(30.0, 10.0)))
        assertFalse(ProcessingView.isDownwardTranslation(CGSize(-30.0, 29.0)))
    }

    /** An upward drag means nothing here, so it takes the horizontal branch, which so little width leaves inert. */
    @Test
    fun testAnUpwardDragIsNotADismiss() {
        assertFalse(ProcessingView.isDownwardTranslation(CGSize(0.0, -40.0)))
    }

    // The fallback dismiss, for a presenter that doesn't drive it

    @Test
    fun testADismissCommitsPastTheCommitDistanceOrOnAFlick() {
        assertTrue(ProcessingView.dismissCommits(BrowseSwipe.commitDistance, 0.0))
        assertTrue(ProcessingView.dismissCommits(10.0, BrowseSwipe.flickDistance))
        assertFalse(ProcessingView.dismissCommits(BrowseSwipe.commitDistance - 1, BrowseSwipe.flickDistance - 1))
    }
}

/**
 * The state behind Processing's one drag: the axis lock, the scrub latch, a presenter's live dismiss, the committed
 * slide and the trash's slide, driven the way the gesture drives them.
 */
class ProcessingSwipeStateTests {
    private class FakeHost : ProcessingSwipeState.Host {
        override var previous: BrowseNeighbor? = null
        override var next: BrowseNeighbor? = null
        override var isAnalyzing = false
        override var isBrowsingNeighbor = false
        override var dismissGestureHooks: ProcessingView.DismissGestureHooks? = null
        var pauses = 0
        var cancels = 0
        var closes = 0

        override fun pausePlayer() {
            pauses += 1
        }

        override fun cancelRun() {
            cancels += 1
        }

        override fun close() {
            closes += 1
        }
    }

    private class Neighbor(var lands: Boolean = true) {
        var browses = 0
        val value = BrowseNeighbor(poster = { null }, browse = {
            browses += 1
            lands
        })
    }

    private class Hooks(var commits: Boolean = true) {
        val changes = mutableListOf<Double>()
        val ends = mutableListOf<Pair<Double, Double>>()
        var cancellations = 0
        val value = ProcessingView.DismissGestureHooks(
            onChanged = { changes += it },
            onEnded = { translation, predicted ->
                ends += translation to predicted
                commits
            },
            onCancelled = { cancellations += 1 },
        )
    }

    private val host = FakeHost()

    private fun TestScope.swipe(): ProcessingSwipeState =
        ProcessingSwipeState(backgroundScope, host).also { it.pageWidth = 400.0 }

    /** A whole drag as the gesture reports it: its moves, its lift, then the end of the touch. */
    private fun ProcessingSwipeState.drag(vararg moves: CGSize, predicted: CGSize = moves.last()) {
        for (move in moves) dragChanged(move)
        dragEnded(moves.last(), predicted)
        dragTouchEnded()
    }

    private fun slideTrash(direction: BrowseSwipe.Direction, browse: () -> Boolean) =
        VideoTrash(asksFirst = false) { VideoTrashOutcome.Slide(direction, browse) }

    private fun TestScope.finishSlide() {
        advanceTimeBy((ProcessingView.slideDuration * 1000).toLong() + 1)
        runCurrent()
    }

    // Browsing

    @Test
    fun testTheStripFollowsAHorizontalFinger() = runTest {
        host.previous = Neighbor().value
        val swipe = swipe()
        swipe.dragChanged(CGSize(25.0, 3.0))
        swipe.dragChanged(CGSize(48.0, 5.0))
        assertEquals(48.0, swipe.dragTranslation, 0.0)
        assertEquals(DragAxis.horizontal, swipe.dragAxis)
        assertTrue("a drag in progress holds the corner controls", swipe.controlsWait)
    }

    @Test
    fun testTheStripGivesOnlyALittleWithNoVideoThatWay() = runTest {
        val swipe = swipe()
        swipe.dragChanged(CGSize(-80.0, 0.0))
        assertEquals(-80 * BrowseSwipe.endOfGridResistance, swipe.dragTranslation, 1e-9)
    }

    @Test
    fun testADragThatFallsShortSpringsBackAndLetsTheControlsTapAgain() = runTest {
        host.next = Neighbor().value
        val swipe = swipe()
        val before = swipe.settle
        swipe.drag(CGSize(-30.0, 0.0))
        assertEquals(0.0, swipe.dragTranslation, 0.0)
        assertNotEquals("the spring back plays as a settle", before, swipe.settle)
        assertNull(swipe.committedDirection)
        assertFalse("a drag that fell short still lets its lift tap a control", swipe.controlsWait)
    }

    @Test
    fun testACommittedDragSlidesThePageOffThenBrowses() = runTest {
        val next = Neighbor()
        host.next = next.value
        val swipe = swipe()
        swipe.drag(CGSize(-25.0, 0.0), CGSize(-90.0, 2.0))
        assertEquals(BrowseSwipe.Direction.next, swipe.committedDirection)
        assertEquals(-400.0, swipe.dragTranslation, 0.0)
        assertEquals("the player stops before the screen is replaced under it", 1, host.pauses)
        assertTrue("a committed swipe holds the corner controls", swipe.controlsWait)
        assertEquals("the browse waits for the slide", 0, next.browses)
        finishSlide()
        assertEquals(1, next.browses)
        assertEquals(BrowseSwipe.Direction.next, swipe.committedDirection)
    }

    @Test
    fun testAQuickShortFlickCommits() = runTest {
        val previous = Neighbor()
        host.previous = previous.value
        val swipe = swipe()
        swipe.drag(CGSize(22.0, 0.0), CGSize(40.0, 0.0), predicted = CGSize(260.0, 0.0))
        assertEquals(BrowseSwipe.Direction.previous, swipe.committedDirection)
        assertEquals(400.0, swipe.dragTranslation, 0.0)
    }

    @Test
    fun testABrowseThatDoesNotStartBringsThePageBack() = runTest {
        val next = Neighbor(lands = false)
        host.next = next.value
        val swipe = swipe()
        swipe.drag(CGSize(-120.0, 0.0))
        finishSlide()
        assertEquals(1, next.browses)
        assertNull(swipe.committedDirection)
        assertEquals(0.0, swipe.dragTranslation, 0.0)
    }

    @Test
    fun testACancelledBrowseBringsThePageBack() = runTest {
        host.next = Neighbor().value
        val swipe = swipe()
        swipe.drag(CGSize(-120.0, 0.0))
        finishSlide()
        host.isBrowsingNeighbor = true
        assertFalse(swipe.canBrowse)
        host.isBrowsingNeighbor = false
        swipe.browsingSettled()
        assertNull(swipe.committedDirection)
        assertEquals(0.0, swipe.dragTranslation, 0.0)
    }

    @Test
    fun testASecondDragWhileTheFirstIsCommittedIsIgnored() = runTest {
        host.next = Neighbor().value
        host.previous = Neighbor().value
        val swipe = swipe()
        swipe.drag(CGSize(-120.0, 0.0))
        swipe.dragChanged(CGSize(60.0, 0.0))
        assertEquals("the departed video can't be dragged back", -400.0, swipe.dragTranslation, 0.0)
    }

    @Test
    fun testADragChangingDirectionMidFlightKeepsItsAxis() = runTest {
        val hooks = Hooks()
        host.dismissGestureHooks = hooks.value
        host.previous = Neighbor().value
        val swipe = swipe()
        swipe.dragChanged(CGSize(30.0, 2.0))
        swipe.dragChanged(CGSize(30.0, 120.0))
        assertEquals(DragAxis.horizontal, swipe.dragAxis)
        assertEquals(30.0, swipe.dragTranslation, 0.0)
        assertTrue("a browse never reports to the dismiss hooks", hooks.changes.isEmpty())
    }

    @Test
    fun testARunInFlightTakesNoSwipe() = runTest {
        val hooks = Hooks()
        host.dismissGestureHooks = hooks.value
        host.previous = Neighbor().value
        host.isAnalyzing = true
        val swipe = swipe()
        swipe.drag(CGSize(150.0, 0.0))
        assertEquals(0.0, swipe.dragTranslation, 0.0)
        assertNull(swipe.committedDirection)
        swipe.drag(CGSize(0.0, 200.0))
        assertTrue(hooks.changes.isEmpty())
        assertTrue(hooks.ends.isEmpty())
        assertFalse(swipe.isLeaving)
    }

    /** One that started while browsing was allowed and ended after it stopped being springs back as its touch ends. */
    @Test
    fun testADragOverlappingTheStartOfARunSpringsBack() = runTest {
        host.previous = Neighbor().value
        val swipe = swipe()
        swipe.dragChanged(CGSize(150.0, 0.0))
        host.isAnalyzing = true
        swipe.dragEnded(CGSize(150.0, 0.0), CGSize(150.0, 0.0))
        assertEquals(150.0, swipe.dragTranslation, 0.0)
        swipe.dragTouchEnded()
        assertEquals(0.0, swipe.dragTranslation, 0.0)
        assertNull(swipe.committedDirection)
    }

    // The scrub bar's claim

    @Test
    fun testADragThatStartsOnTheScrubTrackOnlyScrubs() = runTest {
        host.previous = Neighbor().value
        val swipe = swipe()
        swipe.scrubbingChanged(true)
        swipe.dragChanged(CGSize(140.0, 0.0))
        assertEquals(0.0, swipe.dragTranslation, 0.0)
        // The track clears its flag on the lift, which can reach the swipe before its own end does.
        swipe.scrubbingChanged(false)
        swipe.dragEnded(CGSize(140.0, 0.0), CGSize(300.0, 0.0))
        swipe.dragTouchEnded()
        assertNull("a scrub that just ended doesn't fall through to a browse", swipe.committedDirection)
        assertFalse(swipe.dragWasScrub)
    }

    @Test
    fun testAScrubClaimArrivingLateReturnsThePageToRest() = runTest {
        host.previous = Neighbor().value
        val swipe = swipe()
        swipe.dragChanged(CGSize(80.0, 0.0))
        swipe.scrubbingChanged(true)
        assertTrue(swipe.dragWasScrub)
        assertEquals(0.0, swipe.dragTranslation, 0.0)
        swipe.dragChanged(CGSize(160.0, 0.0))
        assertEquals("the scrub keeps the drag", 0.0, swipe.dragTranslation, 0.0)
    }

    @Test
    fun testAScrubClaimArrivingLateCancelsALiveDismiss() = runTest {
        val hooks = Hooks()
        host.dismissGestureHooks = hooks.value
        val swipe = swipe()
        swipe.dragChanged(CGSize(2.0, 40.0))
        swipe.scrubbingChanged(true)
        assertEquals(1, hooks.cancellations)
        swipe.dragEnded(CGSize(2.0, 140.0), CGSize(2.0, 400.0))
        swipe.dragTouchEnded()
        assertTrue("the presenter never hears the end of a drag the scrub took", hooks.ends.isEmpty())
        assertEquals(1, hooks.cancellations)
    }

    // Swiping down

    @Test
    fun testASwipeDownDrivesThePresentersDismissLive() = runTest {
        val hooks = Hooks(commits = true)
        host.dismissGestureHooks = hooks.value
        val swipe = swipe()
        swipe.drag(CGSize(3.0, 30.0), CGSize(5.0, 90.0), predicted = CGSize(6.0, 300.0))
        assertEquals(listOf(30.0, 90.0), hooks.changes)
        assertEquals(listOf(90.0 to 300.0), hooks.ends)
        assertTrue(swipe.isLeaving)
        assertTrue(swipe.controlsWait)
        assertEquals("the presenter owns the close", 0, host.closes)
        assertEquals("an ended dismiss isn't also cancelled", 0, hooks.cancellations)
    }

    @Test
    fun testASwipeDownThePresenterSpringsBackLeavesTheScreenUp() = runTest {
        val hooks = Hooks(commits = false)
        host.dismissGestureHooks = hooks.value
        val swipe = swipe()
        swipe.drag(CGSize(0.0, 30.0))
        assertFalse(swipe.isLeaving)
        assertFalse(swipe.controlsWait)
    }

    @Test
    fun testASwipeDownWithNoPresenterHooksClosesPastTheCommitDistance() = runTest {
        val swipe = swipe()
        swipe.drag(CGSize(0.0, 30.0))
        assertEquals(0, host.closes)
        swipe.drag(CGSize(0.0, 30.0), CGSize(0.0, 70.0))
        assertEquals(1, host.closes)
        assertTrue(swipe.isLeaving)
    }

    @Test
    fun testACancelledSwipeDownHandsThePresenterItsCancellation() = runTest {
        val hooks = Hooks()
        host.dismissGestureHooks = hooks.value
        val swipe = swipe()
        swipe.dragChanged(CGSize(0.0, 40.0))
        swipe.dragTouchEnded()
        assertEquals(1, hooks.cancellations)
        assertNull("the next drag starts afresh", swipe.dragAxis)
    }

    @Test
    fun testACancelledBrowseDragSpringsBack() = runTest {
        host.previous = Neighbor().value
        val swipe = swipe()
        swipe.dragChanged(CGSize(120.0, 0.0))
        swipe.dragTouchEnded()
        assertEquals(0.0, swipe.dragTranslation, 0.0)
        assertNull(swipe.committedDirection)
        assertNull(swipe.dragAxis)
    }

    // The back control

    @Test
    fun testBackCancelsARunInFlightThenLeaves() = runTest {
        val swipe = swipe()
        host.isAnalyzing = true
        swipe.handleBackAction()
        assertEquals(1, host.cancels)
        assertEquals(1, host.closes)
        host.isAnalyzing = false
        swipe.handleBackAction()
        assertEquals(1, host.cancels)
        assertEquals(2, host.closes)
    }

    // The trash

    @Test
    fun testTheTrashSlidesTheNextVideoIn() = runTest {
        val neighbor = Neighbor()
        val swipe = swipe()
        swipe.deleteVideo(slideTrash(BrowseSwipe.Direction.next, neighbor.value.browse)) {}
        assertTrue(swipe.isTrashing)
        assertTrue(swipe.controlsWait)
        runCurrent()
        assertFalse(swipe.isTrashing)
        assertEquals(BrowseSwipe.Direction.next, swipe.trashDirection)
        assertEquals(-400.0, swipe.dragTranslation, 0.0)
        finishSlide()
        assertEquals(1, neighbor.browses)
        assertEquals(0, host.closes)
    }

    @Test
    fun testTheTrashLeavesWhenTheSlideCannotLand() = runTest {
        val neighbor = Neighbor(lands = false)
        val swipe = swipe()
        swipe.deleteVideo(slideTrash(BrowseSwipe.Direction.previous, neighbor.value.browse)) {}
        runCurrent()
        finishSlide()
        assertEquals(1, host.closes)
        assertTrue(swipe.isLeaving)
    }

    @Test
    fun testACancelledBrowseAfterTheTrashLeavesRatherThanSpringingBack() = runTest {
        val swipe = swipe()
        swipe.deleteVideo(slideTrash(BrowseSwipe.Direction.next) { true }) {}
        runCurrent()
        finishSlide()
        swipe.browsingSettled()
        assertEquals("the page it would spring back to is a video that is gone", 1, host.closes)
    }

    @Test
    fun testTheTrashClosesWithNoVideoBeside() = runTest {
        val swipe = swipe()
        swipe.deleteVideo(VideoTrash(asksFirst = true) { VideoTrashOutcome.Close }) {}
        runCurrent()
        assertEquals(1, host.closes)
        assertEquals(1, host.pauses)
        assertTrue(swipe.isLeaving)
    }

    @Test
    fun testADeclinedOrFailedDeleteLeavesTheScreenAsItWas() = runTest {
        val failures = mutableListOf<String>()
        val swipe = swipe()
        swipe.deleteVideo(VideoTrash(asksFirst = false) { VideoTrashOutcome.Kept }) { failures += it }
        runCurrent()
        swipe.deleteVideo(VideoTrash(asksFirst = false) { VideoTrashOutcome.Failed("No access") }) { failures += it }
        runCurrent()
        assertEquals(listOf("No access"), failures)
        assertEquals(0, host.closes)
        assertFalse(swipe.isTrashing)
        assertFalse(swipe.controlsWait)
        assertNull(swipe.committedDirection)
    }
}
