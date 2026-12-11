package com.hoiekim.turnip.clipeditor

import com.hoiekim.turnip.foundation.CGPoint
import com.hoiekim.turnip.foundation.CGRect
import com.hoiekim.turnip.foundation.CGSize
import com.hoiekim.turnip.pose.PoseFixture
import com.hoiekim.turnip.pose.PoseFrameResult
import com.hoiekim.turnip.trickdetection.TrickWindow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FollowPoseTests {
    private val portrait = CGSize(1080.0, 1920.0)

    /** An athlete 10% of the frame tall, sampled every 0.1 s at `indices`, standing at `x(index)`. */
    private fun athlete(indices: IntRange, x: (Int) -> Float): List<PoseFrameResult> =
        indices.map { PoseFixture.frame(index = it, hip = Pair(x(it), 0.6f), upperBody = Pair(x(it), 0.5f)) }

    private fun walking(index: Int): Float = 0.2f + 0.015f * index.toFloat()

    /**
     * A track that starts halfway through, the trim having pulled the window out past it, takes the first half from
     * the surest pose in each frame, where that pose is the athlete, and keeps its own frames as they were.
     */
    @Test
    fun testAPersonsTrackIsFilledBeforeItStarts() {
        val own = athlete(20 until 40, x = ::walking)
        val surest = athlete(0 until 40, x = ::walking)

        val filled = FollowPose.frames(own = own, others = listOf(surest), renderedPixelSize = portrait)

        assertEquals(surest.map { it.frameIndex }, filled.map { it.frameIndex })
        assertEquals(surest.map { it.timestamp }, filled.map { it.timestamp })
        for ((frame, expected) in filled.take(20).zip(surest.take(20))) {
            assertEquals("at ${frame.timestamp} s", expected.keypoints, frame.keypoints)
        }
        assertEquals(own.map { it.keypoints }, filled.drop(20).map { it.keypoints })
    }

    /** The same after the track ends, and in a frame inside it the tracker didn't see them in. */
    @Test
    fun testAPersonsTrackIsFilledAfterItEndsAndWhereItMissedThem() {
        val own = athlete(0 until 20, x = ::walking).toMutableList()
        own[10] = PoseFrameResult(
            frameIndex = own[10].frameIndex,
            timestamp = own[10].timestamp,
            keypoints = emptyList(),
        )
        val surest = athlete(0 until 40, x = ::walking)

        val filled = FollowPose.frames(own = own, others = listOf(surest), renderedPixelSize = portrait)

        assertEquals(40, filled.size)
        assertEquals(surest[10].keypoints, filled[10].keypoints)
        assertEquals(surest[39].keypoints, filled[39].keypoints)
    }

    /**
     * Of two people in the other poses, both within reach, the one nearest where the athlete was last seen is
     * followed, whichever is listed first. The bystander walks a tenth of the frame's width beside the athlete: about
     * half a body size from where the athlete was a sample before, inside the 0.8 the reach allows, where the athlete
     * is a twelfth of one.
     */
    @Test
    fun testTheNearestPersonIsFollowed() {
        val own = athlete(20 until 40, x = ::walking)
        val bystander = athlete(0 until 20) { walking(it) + 0.1f }
        val surest = athlete(0 until 20, x = ::walking)

        val filled = FollowPose.frames(own = own, others = listOf(bystander, surest), renderedPixelSize = portrait)

        assertEquals(40, filled.size)
        for (index in 0 until 20) {
            assertEquals("at $index", surest[index].keypoints, filled[index].keypoints)
        }
    }

    /**
     * Someone out of reach of where the athlete was last seen is not the athlete, and nothing is filled in. Here they
     * are at the foot of the frame and the athlete at its head, eight of the athlete's 192 px heights apart, past the
     * 6.5 the reach grows to over two seconds.
     */
    @Test
    fun testSomeoneOutOfReachIsNotFollowed() {
        val own = (20 until 40).map {
            PoseFixture.frame(index = it, hip = Pair(0.5f, 0.15f), upperBody = Pair(0.5f, 0.05f))
        }
        val bystander = (0 until 20).map {
            PoseFixture.frame(index = it, hip = Pair(0.5f, 0.95f), upperBody = Pair(0.5f, 0.85f))
        }

        val filled = FollowPose.frames(own = own, others = listOf(bystander), renderedPixelSize = portrait)

        assertEquals(own.map { it.frameIndex }, filled.map { it.frameIndex })
    }

    /**
     * Past two seconds with nobody near, the walk stops: someone at the same spot later on is as likely to be someone
     * else.
     */
    @Test
    fun testTheWalkStopsAfterTwoSecondsWithoutASighting() {
        val own = athlete(40 until 60, x = { 0.5f })
        val surest = athlete(0 until 15, x = { 0.5f })

        val filled = FollowPose.frames(own = own, others = listOf(surest), renderedPixelSize = portrait)

        assertEquals(own.map { it.frameIndex }, filled.map { it.frameIndex })
    }

    /** A clip with no person, or a track that locates nothing, is left as it is. */
    @Test
    fun testWithNothingToStartFromThePoseIsUnchanged() {
        val surest = athlete(0 until 20, x = ::walking)
        val empty = (0 until 10).map {
            PoseFrameResult(frameIndex = it * 3, timestamp = it.toDouble() / 10, keypoints = emptyList())
        }

        assertEquals(
            empty.map { it.frameIndex },
            FollowPose.frames(own = empty, others = listOf(surest), renderedPixelSize = portrait).map { it.frameIndex },
        )
        assertEquals(
            surest.map { it.frameIndex },
            FollowPose.frames(own = surest, others = emptyList(), renderedPixelSize = portrait).map { it.frameIndex },
        )
    }

    /**
     * Filled in, Auto follow follows the athlete through the first half of the window rather than holding still at the
     * framing of the track's first frame.
     */
    @Test
    fun testAutoFollowMovesThroughTheFilledHalf() {
        val own = athlete(20 until 40, x = ::walking)
        val surest = athlete(0 until 40, x = ::walking)
        val frame = CGRect(CGPoint.zero, portrait)
        val window = TrickWindow(startTime = 0.0, endTime = 3.9)

        val alone = AutoFollow().defaultCrop(poseFrames = own, window = window, cropRect = frame, videoSize = portrait)
        val filled = AutoFollow().defaultCrop(
            poseFrames = FollowPose.frames(own = own, others = listOf(surest), renderedPixelSize = portrait),
            window = window,
            cropRect = frame,
            videoSize = portrait,
        )

        val early = alone.path.framing(0.2).center.x
        val late = alone.path.framing(1.6).center.x
        assertEquals("alone, the crop holds until the track starts", early, late, 0.5)
        assertTrue(
            "filled in, it follows the athlete across",
            filled.path.framing(0.2).center.x < filled.path.framing(1.6).center.x - 50,
        )
    }
}
