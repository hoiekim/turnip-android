package com.hoiekim.turnip.cliplist

import androidx.media3.common.Player
import com.hoiekim.turnip.clipeditor.ClipEditorViewModel
import com.hoiekim.turnip.clipeditor.FollowCrop
import com.hoiekim.turnip.clipeditor.FollowFraming
import com.hoiekim.turnip.foundation.CGPoint
import com.hoiekim.turnip.foundation.TimeInterval
import com.hoiekim.turnip.media.mayAutoplayVideoLoops
import com.hoiekim.turnip.trickdetection.NormalizedRect
import com.hoiekim.turnip.trickdetection.TrickWindow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * A stand-in for a tile's real loop: records the lifecycle calls it received and the geometry it was built over, so a
 * test can assert both what ran and which range, through which framing, would have played.
 */
private class FakeLoop(
    val geometry: ClipCardPlaybackGeometry,
    /** Run in place of a real loop's wait for its first frame (`ExoPlayerLoop.cue`). */
    private val whileCueing: (() -> Unit)? = null,
) : ClipLooping {
    override val player: Player get() = throw UnsupportedOperationException("a fake loop has no player")
    var playCount = 0
    var pauseCount = 0
    var stopCount = 0

    override suspend fun cue() {
        whileCueing?.invoke()
    }

    override fun play() {
        playCount += 1
    }

    override fun pause() {
        pauseCount += 1
    }

    override fun stop() {
        stopCount += 1
    }
}

/**
 * Every loop [ClipCardPlayback] asked for and every framing and window it loaded a composition for, all in order, plus
 * the two accessibility settings behind its gate. A class so a test can flip either setting after construction — both
 * can change while a tile is mounted.
 */
private class LoopRecorder {
    data class CompositionRequest(val cropRect: NormalizedRect, val followCrop: FollowCrop?)

    var isVideoAutoplayEnabled = true
    var isReduceMotionEnabled = false
    var duration: TimeInterval? = null

    /** Handed to every loop made, to run while the build waits for it to be cued. */
    var whileCueing: (() -> Unit)? = null
    val loops = mutableListOf<FakeLoop>()
    val compositionRequests = mutableListOf<CompositionRequest>()
    val compositionWindows = mutableListOf<TrickWindow>()
}

@OptIn(ExperimentalCoroutinesApi::class)
class ClipCardPlaybackTests {
    private val window = TrickWindow(startTime = 2.0, endTime = 5.0)

    /**
     * The same clip after an editor commit shortened its end. Distinct from [window], so a rebuild that reuses the
     * pre-edit loop is visible rather than indistinguishable.
     */
    private val editedWindow = TrickWindow(startTime = 2.0, endTime = 3.5)
    private val cropRect = NormalizedRect(minX = 0.1f, maxX = 0.6f, minY = 0.1f, maxY = 0.6f)

    /**
     * A crop-area pan with the window left alone — the edit that has to rebuild on its own, since a composition is
     * what carries framing and the loop's time range is unchanged by it.
     */
    private val pannedCropRect = NormalizedRect(minX = 0.4f, maxX = 0.9f, minY = 0.1f, maxY = 0.6f)

    /**
     * A follow crop held still and turned half a radian: a framing an editor commit can change without touching the
     * window or the crop rect.
     */
    private val turned = FollowCrop(
        keyframes = emptyList(),
        resting = FollowFraming(center = CGPoint(50.0, 50.0), scale = 1.0, rotationRadians = 0.5),
        isAutoFollow = false,
    )

    @Before
    fun setUp() {
        Dispatchers.setMain(StandardTestDispatcher())
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun geometry(
        window: TrickWindow? = null,
        cropRect: NormalizedRect? = null,
        followCrop: FollowCrop? = null,
    ): ClipCardPlaybackGeometry = ClipCardPlaybackGeometry(
        window = window ?: this.window,
        cropRect = cropRect ?: this.cropRect,
        followCrop = followCrop,
    )

    /**
     * The asset resolves to nothing and never needs to — no test here builds a real loop over it.
     *
     * The gate lambda runs the production rule over the recorder's settings rather than restating `&&` here, so
     * dropping either condition from `mayAutoplayVideoLoops` fails the tests below instead of only the truth table.
     */
    private fun makePlayback(recorder: LoopRecorder): ClipCardPlayback = ClipCardPlayback(
        asset = java.io.File("/dev/null").toURI(),
        mayAutoplayLoops = {
            mayAutoplayVideoLoops(
                isVideoAutoplayEnabled = recorder.isVideoAutoplayEnabled,
                isReduceMotionEnabled = recorder.isReduceMotionEnabled,
            )
        },
        loadComposition = { geometry ->
            recorder.compositionRequests.add(
                LoopRecorder.CompositionRequest(cropRect = geometry.cropRect, followCrop = geometry.followCrop),
            )
            recorder.compositionWindows.add(geometry.window)
            null
        },
        loadDuration = { recorder.duration },
        makeLoop = { _, geometry, _ ->
            val loop = FakeLoop(geometry = geometry, whileCueing = recorder.whileCueing)
            recorder.loops.add(loop)
            loop
        },
    )

    /**
     * Loop construction is deferred behind the composition load, so nothing built by a call is observable until that
     * build finishes. Reads the job before joining it — a finished build clears the slot.
     */
    private suspend fun settle(playback: ClipCardPlayback) {
        playback.buildTask?.join()
    }

    // The gate on auto-playing loops

    @Test
    fun theGateWantsBothSettingsToAllowLooping() {
        assertTrue(mayAutoplayVideoLoops(isVideoAutoplayEnabled = true, isReduceMotionEnabled = false))
        assertFalse(mayAutoplayVideoLoops(isVideoAutoplayEnabled = false, isReduceMotionEnabled = false))
        assertFalse(mayAutoplayVideoLoops(isVideoAutoplayEnabled = true, isReduceMotionEnabled = true))
        assertFalse(mayAutoplayVideoLoops(isVideoAutoplayEnabled = false, isReduceMotionEnabled = true))
    }

    /**
     * Nothing is built and nothing is even loaded: the composition load is the expensive half, so a gate that only
     * skipped the loop would still pay for it.
     */
    @Test
    fun autoplayDisabledBuildsNoLoopAtAll() = runTest {
        val recorder = LoopRecorder()
        recorder.isVideoAutoplayEnabled = false
        val playback = makePlayback(recorder)

        playback.start(geometry(), isSuspended = false)
        settle(playback)

        assertTrue(recorder.compositionRequests.isEmpty())
        assertTrue(recorder.loops.isEmpty())
        assertNull(playback.loop)
    }

    @Test
    fun autoplayDisabledWhileSuspendedKeepsTheTilePausedOnResume() = runTest {
        val recorder = LoopRecorder()
        val playback = makePlayback(recorder)
        playback.start(geometry(), isSuspended = false)
        settle(playback)
        playback.setSuspended(true)

        recorder.isVideoAutoplayEnabled = false
        playback.setSuspended(false)
        settle(playback)

        assertEquals(1, recorder.loops.size)
        assertEquals(1, recorder.loops[0].playCount)
        assertEquals(1, recorder.loops[0].pauseCount)
    }

    /**
     * Reduce Motion (Remove animations) is the other half of the checklist's requirement, and a separate setting: it
     * has to stop the loop on its own, with video autoplay left at its default.
     */
    @Test
    fun reduceMotionBuildsNoLoopWithAutoplayStillOn() = runTest {
        val recorder = LoopRecorder()
        recorder.isReduceMotionEnabled = true
        val playback = makePlayback(recorder)

        playback.start(geometry(), isSuspended = false)
        settle(playback)

        assertTrue(recorder.isVideoAutoplayEnabled)
        assertTrue(recorder.loops.isEmpty())
        assertNull(playback.loop)
    }

    @Test
    fun reduceMotionTurnedOnWhileSuspendedKeepsTheTilePausedOnResume() = runTest {
        val recorder = LoopRecorder()
        val playback = makePlayback(recorder)
        playback.start(geometry(), isSuspended = false)
        settle(playback)
        playback.setSuspended(true)

        recorder.isReduceMotionEnabled = true
        playback.setSuspended(false)
        settle(playback)

        assertEquals(1, recorder.loops.size)
        assertEquals(1, recorder.loops[0].playCount)
        assertEquals(1, recorder.loops[0].pauseCount)
    }

    /**
     * The uncovered half (#198): the flip lands while the tile is mounted and unsuspended — no suspension edge arrives
     * to carry the re-check, so the settings-change handler itself has to pause the loop. The loop stays mounted (like
     * a suspension), and a later start must not rebuild or replay it while the gate is still against looping.
     */
    @Test
    fun autoplayTurnedOffWhilePlayingPausesTheLoopOnSettingsChange() = runTest {
        val recorder = LoopRecorder()
        val playback = makePlayback(recorder)
        playback.start(geometry(), isSuspended = false)
        settle(playback)

        recorder.isVideoAutoplayEnabled = false
        playback.accessibilitySettingsChanged()
        settle(playback)

        assertEquals(1, recorder.loops.size)
        assertEquals(1, recorder.loops[0].playCount)
        assertEquals(1, recorder.loops[0].pauseCount)
        assertNotNull(playback.loop)

        playback.start(geometry(), isSuspended = false)
        settle(playback)
        assertEquals(1, recorder.loops.size)
        assertEquals(1, recorder.loops[0].playCount)
    }

    /** Reduce Motion's sibling of the same flip: its own setting, video autoplay left at its default. */
    @Test
    fun reduceMotionTurnedOnWhilePlayingPausesTheLoopOnSettingsChange() = runTest {
        val recorder = LoopRecorder()
        val playback = makePlayback(recorder)
        playback.start(geometry(), isSuspended = false)
        settle(playback)

        recorder.isReduceMotionEnabled = true
        playback.accessibilitySettingsChanged()
        settle(playback)

        assertEquals(1, recorder.loops.size)
        assertEquals(1, recorder.loops[0].playCount)
        assertEquals(1, recorder.loops[0].pauseCount)
        assertNotNull(playback.loop)
    }

    /**
     * Flipping the setting back resumes the loop the flip-off paused — the pause is not a teardown, so no rebuild is
     * owed.
     */
    @Test
    fun autoplayTurnedBackOnResumesTheLoopPausedByTheFlipOff() = runTest {
        val recorder = LoopRecorder()
        val playback = makePlayback(recorder)
        playback.start(geometry(), isSuspended = false)
        settle(playback)

        recorder.isVideoAutoplayEnabled = false
        playback.accessibilitySettingsChanged()
        recorder.isVideoAutoplayEnabled = true
        playback.accessibilitySettingsChanged()
        settle(playback)

        assertEquals(1, recorder.loops.size)
        assertEquals(1, recorder.loops[0].pauseCount)
        assertEquals(2, recorder.loops[0].playCount)
    }

    /**
     * The gate flips while a build is in flight (before its loads are awaited): the build must not assign a loop that
     * plays against the new setting, and flipping back plus a fresh start builds one.
     */
    @Test
    fun gateFlippedOffBeforeTheBuildFinishesAssignsNoLoop() = runTest {
        val recorder = LoopRecorder()
        val playback = makePlayback(recorder)

        playback.start(geometry(), isSuspended = false)
        recorder.isVideoAutoplayEnabled = false
        settle(playback)

        assertTrue(recorder.loops.isEmpty())
        assertNull(playback.loop)

        recorder.isVideoAutoplayEnabled = true
        playback.start(geometry(), isSuspended = false)
        settle(playback)

        assertEquals(1, recorder.loops.size)
        assertEquals(1, recorder.loops[0].playCount)
    }

    // Mounting and releasing

    @Test
    fun startBuildsALoopOverTheItemsGeometryAndPlaysIt() = runTest {
        val recorder = LoopRecorder()
        val playback = makePlayback(recorder)

        playback.start(geometry(followCrop = turned), isSuspended = false)
        settle(playback)

        assertEquals(
            listOf(LoopRecorder.CompositionRequest(cropRect = cropRect, followCrop = turned)),
            recorder.compositionRequests,
        )
        assertEquals(1, recorder.loops.size)
        assertEquals(geometry(followCrop = turned), recorder.loops[0].geometry)
        assertEquals(1, recorder.loops[0].playCount)
        assertSame(recorder.loops[0], playback.loop)
    }

    @Test
    fun startWhileSuspendedBuildsNoLoop() = runTest {
        val recorder = LoopRecorder()
        val playback = makePlayback(recorder)

        playback.start(geometry(), isSuspended = true)
        settle(playback)

        assertTrue(recorder.loops.isEmpty())
        assertNull(playback.loop)
    }

    @Test
    fun repeatedStartResumesTheSameLoop() = runTest {
        val recorder = LoopRecorder()
        val playback = makePlayback(recorder)

        playback.start(geometry(), isSuspended = false)
        settle(playback)
        playback.start(geometry(), isSuspended = false)
        settle(playback)

        assertEquals(1, recorder.loops.size)
        assertEquals(2, recorder.loops[0].playCount)
    }

    /**
     * A card's effects can fire twice on its first appearance, so two starts for one target routinely land before
     * either has a loop. The second joins the build in flight instead of racing a duplicate decoder onto the same tile.
     */
    @Test
    fun twoStartsBeforeTheFirstBuildFinishesBuildOneLoop() = runTest {
        val recorder = LoopRecorder()
        val playback = makePlayback(recorder)

        playback.start(geometry(), isSuspended = false)
        playback.start(geometry(), isSuspended = false)
        settle(playback)

        assertEquals(1, recorder.compositionRequests.size)
        assertEquals(1, recorder.loops.size)
    }

    /**
     * A start for a DIFFERENT target does replace the build in flight: letting the loser finish would record its
     * geometry as the mounted one and mask the rebuild the live target needs.
     */
    @Test
    fun aStartForANewTargetReplacesTheBuildInFlight() = runTest {
        val recorder = LoopRecorder()
        val playback = makePlayback(recorder)

        playback.start(geometry(), isSuspended = false)
        val replaced = playback.buildTask
        playback.start(geometry(window = editedWindow), isSuspended = false)
        replaced?.join()
        settle(playback)

        assertEquals(1, recorder.loops.size)
        assertEquals(editedWindow, recorder.loops[0].geometry.window)
        assertSame(recorder.loops[0], playback.loop)
    }

    /**
     * The window can also arrive through `start` — the card's effect re-fires on an editor commit — with the pre-edit
     * loop still mounted and nothing having torn it down. Asserts the *new* loop's range, so reusing the stale one
     * fails.
     */
    @Test
    fun startWithAChangedWindowRebuildsOverTheNewRange() = runTest {
        val recorder = LoopRecorder()
        val playback = makePlayback(recorder)
        playback.start(geometry(), isSuspended = false)
        settle(playback)

        playback.start(geometry(window = editedWindow), isSuspended = false)
        settle(playback)

        assertEquals(2, recorder.loops.size)
        assertEquals(1, recorder.loops[0].stopCount)
        assertEquals(editedWindow, recorder.loops[1].geometry.window)
        assertEquals(1, recorder.loops[1].playCount)
        assertSame(recorder.loops[1], playback.loop)
    }

    /**
     * A crop-area pan leaves the window alone, so a rebuild keyed on the window would keep playing the pre-edit
     * framing. Asserts the framing the new loop was built with AND the framing its composition was loaded for — the
     * composition is what actually renders the crop.
     */
    @Test
    fun startWithAChangedCropRectAloneRebuildsOverTheNewFraming() = runTest {
        val recorder = LoopRecorder()
        val playback = makePlayback(recorder)
        playback.start(geometry(), isSuspended = false)
        settle(playback)

        playback.start(geometry(cropRect = pannedCropRect), isSuspended = false)
        settle(playback)

        assertEquals(2, recorder.loops.size)
        assertEquals(1, recorder.loops[0].stopCount)
        assertEquals(window, recorder.loops[1].geometry.window)
        assertEquals(pannedCropRect, recorder.loops[1].geometry.cropRect)
        assertEquals(listOf(cropRect, pannedCropRect), recorder.compositionRequests.map { it.cropRect })
    }

    /**
     * The follow crop is stored apart from `cropRect` and an editor commit can change it alone, so it has to key the
     * rebuild on its own too.
     */
    @Test
    fun startWithAChangedFollowCropAloneRebuildsOverTheNewFraming() = runTest {
        val recorder = LoopRecorder()
        val playback = makePlayback(recorder)
        playback.start(geometry(), isSuspended = false)
        settle(playback)

        playback.start(geometry(followCrop = turned), isSuspended = false)
        settle(playback)

        assertEquals(2, recorder.loops.size)
        assertEquals(turned, recorder.loops[1].geometry.followCrop)
        assertEquals(listOf(null, turned), recorder.compositionRequests.map { it.followCrop })
    }

    @Test
    fun teardownReleasesTheLoop() = runTest {
        val recorder = LoopRecorder()
        val playback = makePlayback(recorder)
        playback.start(geometry(), isSuspended = false)
        settle(playback)

        playback.teardown()

        assertEquals(1, recorder.loops[0].stopCount)
        assertNull(playback.loop)
    }

    /**
     * A tile scrolled off mid-load must not have a decoder assigned to it after the fact — `teardown` cancels the
     * build, it doesn't only release an already-built loop.
     */
    @Test
    fun teardownBeforeTheBuildFinishesAssignsNoLoop() = runTest {
        val recorder = LoopRecorder()
        val playback = makePlayback(recorder)

        playback.start(geometry(), isSuspended = false)
        val cancelled = playback.buildTask
        playback.teardown()
        cancelled?.join()

        assertTrue(recorder.loops.isEmpty())
        assertNull(playback.loop)
    }

    /**
     * The loop is cued on its first frame before the card is given it, and a tile scrolled off in that wait is the
     * same hazard: the build stops the loop it made and assigns none.
     */
    @Test
    fun teardownWhileTheLoopIsCuedStopsItAndAssignsNone() = runTest {
        val recorder = LoopRecorder()
        val playback = makePlayback(recorder)
        recorder.whileCueing = { playback.teardown() }

        playback.start(geometry(), isSuspended = false)
        val cancelled = playback.buildTask
        cancelled?.join()

        assertEquals(1, recorder.loops.size)
        assertEquals(1, recorder.loops[0].stopCount)
        assertEquals(0, recorder.loops[0].playCount)
        assertNull(playback.loop)
    }

    /**
     * The editor opening mid-load is the same hazard from the other direction: `setSuspended` can only pause a loop
     * that already exists, so the load itself has to re-check before assigning one behind the cover. The tile then
     * comes back on resume.
     */
    @Test
    fun suspendingBeforeTheBuildFinishesAssignsNoLoopAndResumeBuildsOne() = runTest {
        val recorder = LoopRecorder()
        val playback = makePlayback(recorder)

        playback.start(geometry(), isSuspended = false)
        playback.setSuspended(true)
        settle(playback)
        assertTrue(recorder.loops.isEmpty())
        assertNull(playback.loop)

        playback.setSuspended(false)
        settle(playback)

        assertEquals(1, recorder.loops.size)
        assertEquals(geometry(), recorder.loops[0].geometry)
        assertEquals(1, recorder.loops[0].playCount)
    }

    @Test
    fun startAfterTeardownBuildsAFreshLoop() = runTest {
        val recorder = LoopRecorder()
        val playback = makePlayback(recorder)
        playback.start(geometry(), isSuspended = false)
        settle(playback)
        playback.teardown()

        playback.start(geometry(), isSuspended = false)
        settle(playback)

        assertEquals(2, recorder.loops.size)
        assertEquals(1, recorder.loops[1].playCount)
        assertSame(recorder.loops[1], playback.loop)
    }

    // Prepared cards beside the current page

    /**
     * A neighbour page's card builds its loop without playing it, so it slides in on its own first frame; becoming the
     * current page plays that same loop rather than building another.
     */
    @Test
    fun prepareBuildsAPausedLoopThatResumingPlays() = runTest {
        val recorder = LoopRecorder()
        val playback = makePlayback(recorder)

        playback.prepare(geometry())
        settle(playback)
        assertEquals(1, recorder.loops.size)
        assertEquals(0, recorder.loops[0].playCount)
        assertSame(recorder.loops[0], playback.loop)

        playback.setSuspended(false)
        settle(playback)
        assertEquals(1, recorder.loops.size)
        assertEquals(1, recorder.loops[0].playCount)
    }

    /**
     * The current card swiped away mid-build becomes a prepared one: it keeps the loop it was building, paused,
     * instead of dropping it the way a covered card does.
     */
    @Test
    fun aStartedCardPreparedMidBuildKeepsItsLoopPaused() = runTest {
        val recorder = LoopRecorder()
        val playback = makePlayback(recorder)

        playback.start(geometry(), isSuspended = false)
        playback.prepare(geometry())
        settle(playback)

        assertEquals(1, recorder.loops.size)
        assertEquals(0, recorder.loops[0].playCount)
        assertNotNull(playback.loop)
    }

    /** Swiping back to a card already playing pauses it and keeps it mounted. */
    @Test
    fun preparingAPlayingCardPausesItWithoutRebuilding() = runTest {
        val recorder = LoopRecorder()
        val playback = makePlayback(recorder)
        playback.start(geometry(), isSuspended = false)
        settle(playback)

        playback.prepare(geometry())
        settle(playback)

        assertEquals(1, recorder.loops.size)
        assertEquals(1, recorder.loops[0].pauseCount)
        assertEquals(0, recorder.loops[0].stopCount)
    }

    @Test
    fun prepareBuildsNoLoopWhenLoopsMayNotAutoplay() = runTest {
        val recorder = LoopRecorder()
        recorder.isReduceMotionEnabled = true
        val playback = makePlayback(recorder)

        playback.prepare(geometry())
        settle(playback)

        assertTrue(recorder.loops.isEmpty())
    }

    // Suspension while the editor covers the grid

    @Test
    fun suspendingPausesWithoutReleasingTheLoop() = runTest {
        val recorder = LoopRecorder()
        val playback = makePlayback(recorder)
        playback.start(geometry(), isSuspended = false)
        settle(playback)

        playback.setSuspended(true)

        assertEquals(1, recorder.loops[0].pauseCount)
        assertEquals(0, recorder.loops[0].stopCount)
        assertNotNull(playback.loop)
    }

    @Test
    fun resumingReusesTheMountedLoop() = runTest {
        val recorder = LoopRecorder()
        val playback = makePlayback(recorder)
        playback.start(geometry(), isSuspended = false)
        settle(playback)
        playback.setSuspended(true)

        playback.setSuspended(false)
        settle(playback)

        assertEquals(1, recorder.loops.size)
        assertEquals(2, recorder.loops[0].playCount)
    }

    // An editor commit that moves the window

    @Test
    fun windowChangeRebuildsTheLoopOverTheNewRange() = runTest {
        val recorder = LoopRecorder()
        val playback = makePlayback(recorder)
        playback.start(geometry(), isSuspended = false)
        settle(playback)

        playback.windowChanged(editedWindow)
        settle(playback)

        assertEquals(2, recorder.loops.size)
        assertEquals(1, recorder.loops[0].stopCount)
        assertEquals(editedWindow, recorder.loops[1].geometry.window)
        assertEquals(1, recorder.loops[1].playCount)
        assertSame(recorder.loops[1], playback.loop)
        // A crop that follows the athlete is fitted to the frames inside the window, so the composition has to be
        // reloaded for the new one too, not just the loop's range.
        assertEquals(listOf(window, editedWindow), recorder.compositionWindows)
    }

    /**
     * The window arrives through a callback that carries no framing, so the rebuild has to take the framing from what
     * the lifecycle already stored — reading it off stale composable state would resume on pre-edit framing and record
     * that as the mounted geometry, masking the rebuild a later crop edit needs.
     */
    @Test
    fun windowChangeKeepsTheFramingItWasAlreadyBuiltFor() = runTest {
        val recorder = LoopRecorder()
        val playback = makePlayback(recorder)
        playback.start(geometry(followCrop = turned), isSuspended = false)
        settle(playback)

        playback.windowChanged(editedWindow)
        settle(playback)

        assertEquals(geometry(window = editedWindow, followCrop = turned), recorder.loops[1].geometry)
    }

    @Test
    fun windowChangeWhileSuspendedRebuildsOnResumeNotOnThePreEditRange() = runTest {
        val recorder = LoopRecorder()
        val playback = makePlayback(recorder)
        playback.start(geometry(), isSuspended = false)
        settle(playback)
        playback.setSuspended(true)

        playback.windowChanged(editedWindow)
        settle(playback)
        assertEquals(1, recorder.loops[0].stopCount)
        assertNull(playback.loop)

        // No window argument: the rebuild can only come from what `windowChanged` stored, so the assertion below can't
        // pass on a value this test just handed in.
        playback.setSuspended(false)
        settle(playback)

        assertEquals(2, recorder.loops.size)
        assertEquals(editedWindow, recorder.loops[1].geometry.window)
        assertEquals(1, recorder.loops[1].playCount)
    }

    // Clamping a window that overshoots the asset's duration

    /**
     * The detector's trailing buffer can leave `endTime` past the asset's real duration — most often on the last
     * detected trick, whose landing tends to sit closest to when recording stopped. A loop never surfaces a failure
     * for an out-of-bounds range; it just never plays, so the build has to clamp before handing the range to
     * `makeLoop`.
     */
    @Test
    fun startClampsAWindowThatOvershootsTheLoadedDuration() = runTest {
        val recorder = LoopRecorder()
        recorder.duration = 4.0
        val overshooting = TrickWindow(startTime = 2.0, endTime = 5.0)
        val playback = makePlayback(recorder)

        playback.start(geometry(window = overshooting), isSuspended = false)
        settle(playback)

        assertEquals(1, recorder.loops.size)
        assertEquals(ClipEditorViewModel.clamped(overshooting, 4.0), recorder.loops[0].geometry.window)
    }

    /**
     * A window already inside the duration builds unchanged — the clamp is a no-op, not a second source of truth that
     * could disagree with the item's own window.
     */
    @Test
    fun startWithAWindowInsideTheDurationBuildsItUnchanged() = runTest {
        val recorder = LoopRecorder()
        recorder.duration = 10.0
        val playback = makePlayback(recorder)

        playback.start(geometry(), isSuspended = false)
        settle(playback)

        assertEquals(window, recorder.loops[0].geometry.window)
    }

    /**
     * The rebuild check compares the item's own (unclamped) geometry, not the clamped one the loop was actually built
     * with — otherwise every later resume of an overshooting clip would see its stored `loopGeometry` disagree with the
     * item's window and rebuild forever instead of just resuming.
     */
    @Test
    fun repeatedStartOfAnOvershootingWindowResumesRatherThanRebuilding() = runTest {
        val recorder = LoopRecorder()
        recorder.duration = 4.0
        val overshooting = TrickWindow(startTime = 2.0, endTime = 5.0)
        val playback = makePlayback(recorder)

        playback.start(geometry(window = overshooting), isSuspended = false)
        settle(playback)
        playback.start(geometry(window = overshooting), isSuspended = false)
        settle(playback)

        assertEquals(1, recorder.loops.size)
        assertEquals(2, recorder.loops[0].playCount)
    }

    /**
     * The duration can't be read at all (`null`, not merely pending — the build already awaits it): builds the raw
     * window unclamped rather than refusing to play.
     */
    @Test
    fun startWithAnUnreadableDurationBuildsTheRawWindow() = runTest {
        val recorder = LoopRecorder()
        val overshooting = TrickWindow(startTime = 2.0, endTime = 5.0)
        val playback = makePlayback(recorder)

        playback.start(geometry(window = overshooting), isSuspended = false)
        settle(playback)

        assertEquals(overshooting, recorder.loops[0].geometry.window)
    }

    // testARealLoopStartsOnThePostersFrame decodes a real video: in androidTest (`ClipCardPlaybackTests`).
}
