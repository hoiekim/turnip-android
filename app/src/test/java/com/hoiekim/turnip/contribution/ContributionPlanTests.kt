package com.hoiekim.turnip.contribution

import com.hoiekim.turnip.cliplist.ClipListItem
import com.hoiekim.turnip.foundation.TimeInterval
import com.hoiekim.turnip.pose.PoseFrameResult
import com.hoiekim.turnip.pose.PoseKeypoint
import com.hoiekim.turnip.trickdetection.NormalizedRect
import com.hoiekim.turnip.trickdetection.TrickWindow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * `ContributionPlan`'s constructor pins (`docs/CONTRIBUTION_DESIGN.md` §2.3, §3.3, §8): a clip marked as someone else
 * is never sent, the first clip marked as the user decides the sent person, every other person's clips stay behind
 * as `otherPerson`, the 0.3 / 0.6 gap thresholds decide patchy / unusable, and nothing is sent when the pose is
 * unusable or absent.
 */
class ContributionPlanTests {
    /**
     * The first clip's person wins even when another person has more clips: their pose is requested, their clips are
     * the only ones sent, and the rest are marked `otherPerson`.
     */
    @Test
    fun firstPersonsClipsAreSentAndOtherPersonsStayBehind() {
        val items = listOf(
            clip(personID = 1, window = TrickWindow(startTime = 0.0, endTime = 0.5)),
            clip(personID = 2, window = TrickWindow(startTime = 0.5, endTime = 1.0)),
            clip(personID = 2, window = TrickWindow(startTime = 1.0, endTime = 1.5)),
            clip(personID = 2, window = TrickWindow(startTime = 1.5, endTime = 2.0)),
        )
        var requestedPerson: Int? = null
        var calls = 0
        val plan = ContributionPlan(items, videoID = "video-1", duration = 2.0) { person ->
            calls += 1
            requestedPerson = person
            frames((0 until 20).map { it / 10.0 })
        }

        assertEquals(1, calls)
        assertEquals(1, requestedPerson)
        assertEquals(
            listOf(
                ContributionPlan.ClipStatus.ready,
                ContributionPlan.ClipStatus.otherPerson,
                ContributionPlan.ClipStatus.otherPerson,
                ContributionPlan.ClipStatus.otherPerson,
            ),
            plan.clips.map { it.status },
        )
        assertEquals(ContributionPlan.Quality.good, plan.quality)
        val source = unwrap(plan.source)
        assertEquals("video-1", source.videoID)
        assertEquals(listOf(items[0].id), source.clips.map { it.clipID })
    }

    /** A clip marked as someone else is never sent, even of the same person as a clip marked as the user that is. */
    @Test
    fun aClipMarkedAsSomeoneElseIsNeverSent() {
        val items = listOf(
            clip(personID = 1, window = TrickWindow(startTime = 0.0, endTime = 0.5)),
            clip(personID = 1, window = TrickWindow(startTime = 0.5, endTime = 1.0), isMe = false),
        )
        val plan = ContributionPlan(items, videoID = "video-1", duration = 2.0) { _ ->
            frames((0 until 20).map { it / 10.0 })
        }

        assertEquals(
            listOf(ContributionPlan.ClipStatus.ready, ContributionPlan.ClipStatus.someoneElse),
            plan.clips.map { it.status },
        )
        assertTrue(plan.hasReadyClips)
        val source = unwrap(plan.source)
        assertEquals(listOf(items[0].id), source.clips.map { it.clipID })
    }

    /**
     * A first clip marked as someone else doesn't decide whose pose is sent: the first clip marked as the user
     * does.
     */
    @Test
    fun theFirstClipMarkedAsTheUserDecidesThePerson() {
        val items = listOf(
            clip(personID = 2, window = TrickWindow(startTime = 0.0, endTime = 0.5), isMe = false),
            clip(personID = 1, window = TrickWindow(startTime = 0.5, endTime = 1.0)),
        )
        var requestedPerson: Int? = null
        val plan = ContributionPlan(items, videoID = "video-1", duration = 2.0) { person ->
            requestedPerson = person
            frames((0 until 20).map { it / 10.0 })
        }

        assertEquals(1, requestedPerson)
        assertEquals(
            listOf(ContributionPlan.ClipStatus.someoneElse, ContributionPlan.ClipStatus.ready),
            plan.clips.map { it.status },
        )
        assertEquals(listOf(items[1].id), unwrap(plan.source).clips.map { it.clipID })
    }

    /** Only clips of someone else: nothing is sent and no pose is even read. */
    @Test
    fun onlyClipsOfSomeoneElseSendNothing() {
        val items = listOf(clip(personID = null, window = TrickWindow(startTime = 0.0, endTime = 0.9), isMe = false))
        var calls = 0
        val plan = ContributionPlan(items, videoID = "video-1", duration = 1.0) { _ ->
            calls += 1
            frames((0 until 10).map { it / 10.0 })
        }

        assertEquals(0, calls)
        assertTrue(plan.hasClips)
        assertFalse(plan.hasReadyClips)
        assertEquals(listOf(ContributionPlan.ClipStatus.someoneElse), plan.clips.map { it.status })
        assertNull(plan.source)
    }

    /** The sheet's Confirm stays disabled until the 16-or-older confirmation is set, whatever else holds. */
    @Test
    fun confirmNeedsTheAgeConfirmation() {
        val sendable = plan((0..9).map { it / 10.0 })
        assertNotNull(sendable.source)

        assertFalse(ContributionSheet.canConfirm(isSignedIn = true, plan = sendable, confirmsAge = false))
        assertTrue(ContributionSheet.canConfirm(isSignedIn = true, plan = sendable, confirmsAge = true))
        assertFalse(ContributionSheet.canConfirm(isSignedIn = false, plan = sendable, confirmsAge = true))
        val empty = ContributionPlan(emptyList(), videoID = "video-1", duration = 1.0) { _ -> emptyList() }
        assertFalse(ContributionSheet.canConfirm(isSignedIn = true, plan = empty, confirmsAge = true))
    }

    /**
     * Exactly 30% gaps is still good: the patchy threshold is *over* 30%. Seven frames over a ten-slot window leave
     * three gaps.
     */
    @Test
    fun gapFractionAtPatchyBoundaryIsGood() {
        val plan = plan((0..6).map { it / 10.0 })
        assertEquals(ContributionPlan.Quality.good, plan.quality)
        assertNotNull(plan.source)
    }

    /** Four gaps over ten slots is 40%: patchy, so the clips are sent with a warning. */
    @Test
    fun gapFractionAbovePatchyBoundaryIsPatchy() {
        val plan = plan((0..5).map { it / 10.0 })
        assertEquals(ContributionPlan.Quality.patchy, plan.quality)
        assertNotNull(plan.source)
    }

    /** Exactly 60% gaps is still patchy: the unusable threshold is *over* 60%. */
    @Test
    fun gapFractionAtUnusableBoundaryIsPatchy() {
        val plan = plan((0..3).map { it / 10.0 })
        assertEquals(ContributionPlan.Quality.patchy, plan.quality)
        assertNotNull(plan.source)
    }

    /** Seven gaps over ten slots is 70%: unusable, so nothing is sent. */
    @Test
    fun gapFractionAboveUnusableBoundarySendsNothing() {
        val plan = plan((0..2).map { it / 10.0 })
        assertEquals(ContributionPlan.Quality.unusable, plan.quality)
        assertNull(plan.source)
    }

    /** No pose at all: unusable, nothing sent — but the clips are still described, so the sheet can say why. */
    @Test
    fun noPoseAtAllSendsNothing() {
        val plan = ContributionPlan(
            listOf(clip(personID = 1, window = TrickWindow(startTime = 0.0, endTime = 0.9))),
            videoID = "video-1",
            duration = 1.0,
        ) { _ -> emptyList() }
        assertEquals(listOf(ContributionPlan.ClipStatus.ready), plan.clips.map { it.status })
        assertEquals(ContributionPlan.Quality.unusable, plan.quality)
        assertNull(plan.source)
    }

    /** No clips: unusable, nothing sent. */
    @Test
    fun emptyClipListSendsNothing() {
        val plan = ContributionPlan(emptyList(), videoID = "video-1", duration = 1.0) { _ -> emptyList() }
        assertFalse(plan.hasClips)
        assertEquals(ContributionPlan.Quality.unusable, plan.quality)
        assertNull(plan.source)
    }

    /** One ready clip over a ten-slot window, so the gap fraction is the share of its ten slots with no frame. */
    private fun plan(times: List<TimeInterval>): ContributionPlan = ContributionPlan(
        listOf(clip(personID = null, window = TrickWindow(startTime = 0.0, endTime = 0.9))),
        videoID = "video-1",
        duration = 1.0,
    ) { _ -> frames(times) }

    private fun clip(personID: Int?, window: TrickWindow, isMe: Boolean = true): ClipListItem = ClipListItem(
        window = window,
        cropRect = NormalizedRect(minX = 0f, maxX = 1f, minY = 0f, maxY = 1f),
        personID = personID,
        isMe = isMe,
    )

    private fun frames(times: List<TimeInterval>): List<PoseFrameResult> = times.mapIndexed { index, time ->
        PoseFrameResult(
            frameIndex = index,
            timestamp = time,
            keypoints = PoseKeypoint.names.map { PoseKeypoint(name = it, y = 0.4f, x = 0.5f, confidence = 0.9f) },
        )
    }
}
