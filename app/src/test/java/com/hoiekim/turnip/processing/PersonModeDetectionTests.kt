package com.hoiekim.turnip.processing

import com.hoiekim.turnip.foundation.CGSize
import com.hoiekim.turnip.pose.DetectedPerson
import com.hoiekim.turnip.pose.MultiPoseFrame
import com.hoiekim.turnip.pose.PoseFixture
import com.hoiekim.turnip.pose.PoseTrack
import com.hoiekim.turnip.pose.fixture
import com.hoiekim.turnip.settings.PersonMode
import com.hoiekim.turnip.trickdetection.CropRectCalculator
import com.hoiekim.turnip.trickdetection.NormalizedRect
import com.hoiekim.turnip.trickdetection.TrickWindow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/**
 * [ProcessingPipeline.detect] in each person mode. The athlete is the single-peak fixture the pipeline tests use (a
 * vertical slide at x 0.65); a bystander stands still at x 0.2 the whole take, and the model is surer of the
 * bystander.
 */
class PersonModeDetectionTests {
    private val size = CGSize(1080.0, 1920.0)
    private val pipeline = ProcessingPipeline()

    /** Following one person follows whoever the model is surest of in each frame: here the bystander, who never
     * moves, so nothing is found. */
    @Test
    fun testFollowingOnePersonFollowsWhoeverTheModelIsSurestOf() {
        val frames = athleteAndBystander()

        val detection = pipeline.detect(frames, mode = PersonMode.one, renderedPixelSize = size)

        assertTrue(detection.clips.isEmpty())
        assertTrue(detection.people.isEmpty())
        assertEquals(frames.map { it.primary }, detection.poseFrames)
    }

    /**
     * Following everyone measures each person against their own activity: the athlete's trick is found though the
     * model was surer of the bystander, it belongs to the athlete, and its crop is fitted to the athlete alone. The
     * bystander owns no clip, so isn't kept.
     */
    @Test
    fun testFollowingEveryoneGivesTheAthleteTheirOwnClip() {
        val frames = athleteAndBystander()

        val detection = pipeline.detect(frames, mode = PersonMode.everyone, renderedPixelSize = size)

        val clip = detection.clips.firstOrNull().unwrapped()
        assertEquals(1, detection.clips.size)
        assertEquals(1, detection.people.size)
        assertEquals(detection.people.firstOrNull()?.id, clip.personID)
        val athlete = detection.poseFrames(clip.personID)
        assertEquals(frames.size, athlete.size)
        assertTrue(
            "the clip's frames are the athlete's, not the bystander's",
            athlete.all { frame -> frame.keypoints.all { abs(it.x - 0.65f) < 0.1f } },
        )
        val inWindow = athlete.filter { it.timestamp >= clip.window.startTime && it.timestamp <= clip.window.endTime }
        assertEquals(CropRectCalculator().cropRect(inWindow, renderedPixelSize = size), clip.cropRect)
    }

    /** Two people tricking in turn get a clip each, their own person on each, in start order. */
    @Test
    fun testTwoPeopleTrickingInTurnEachGetTheirOwnClipInStartOrder() {
        val first = slide(start = 10)
        val second = slide(start = 40)
        val frames = (0 until 60).map { index ->
            MultiPoseFrame(
                frameIndex = index * 3, timestamp = index * PoseFixture.frameInterval,
                people = listOf(
                    DetectedPerson.fixture(PoseFixture.body(index = index, hip = 0.75f to second[index]).keypoints),
                    DetectedPerson.fixture(PoseFixture.body(index = index, hip = 0.25f to first[index]).keypoints),
                ),
            )
        }

        val detection = pipeline.detect(frames, mode = PersonMode.everyone, renderedPixelSize = size)

        assertEquals(2, detection.clips.size)
        assertEquals(2, detection.people.size)
        assertTrue(detection.clips[0].window.startTime < detection.clips[1].window.startTime)
        assertNotEquals(detection.clips[0].personID, detection.clips[1].personID)
        val firstClipHips = detection.poseFrames(detection.clips[0].personID).flatMap { it.keypoints }.map { it.x }
        assertTrue("the earlier trick is the left person's", firstClipHips.all { abs(it - 0.25f) < 0.1f })
    }

    @Test
    fun testAClipWithoutAPersonReadsEveryScoredFrame() {
        val frames = athleteAndBystander().map { it.primary }
        val detection = DetectedClips(
            clips = emptyList(), poseFrames = frames, people = listOf(PoseTrack(id = 3, frames = emptyList())),
        )

        assertEquals(frames, detection.poseFrames(null))
        assertEquals("an unknown person falls back too", frames, detection.poseFrames(7))
        assertEquals(emptyList<Any>(), detection.poseFrames(3))
    }

    /**
     * Duplicate clips from different tracks covering the same trick in both time and pose space collapse to the
     * better-supported track, while simultaneous tricks by spatially separate people both survive.
     */
    @Test
    fun testDeduplicateAcrossTracksSuppressesSameSpaceDuplicatesAndKeepsSeparatePeople() {
        val athleteFrames = (0 until 40).map { index ->
            PoseFixture.body(index = index, hip = 0.45f to 0.5f)
        }
        val fragmentFrames = (10 until 25).map { index ->
            PoseFixture.body(index = index, hip = 0.47f to 0.51f)
        }
        val otherPersonFrames = (0 until 40).map { index ->
            PoseFixture.body(index = index, hip = 0.85f to 0.5f)
        }
        val tracks = listOf(
            PoseTrack(id = 0, frames = athleteFrames),
            PoseTrack(id = 1, frames = fragmentFrames),
            PoseTrack(id = 2, frames = otherPersonFrames),
        )
        val fullRect = NormalizedRect(minX = 0f, maxX = 1f, minY = 0f, maxY = 1f)
        val clips = listOf(
            ProcessedClip(
                window = TrickWindow(startTime = 0.5, endTime = 3.5),
                cropRect = fullRect, personID = 0, confidence = 0.72f,
            ),
            ProcessedClip(
                window = TrickWindow(startTime = 1.0, endTime = 3.2),
                cropRect = fullRect, personID = 1, confidence = 0.85f,
            ),
            ProcessedClip(
                window = TrickWindow(startTime = 0.5, endTime = 3.5),
                cropRect = fullRect, personID = 2, confidence = 0.70f,
            ),
        )

        val deduplicated = ProcessingPipeline.deduplicateAcrossTracks(clips = clips, people = tracks)

        assertEquals(listOf(0, 2), deduplicated.map { it.personID })
    }

    /** Two people tricking at the exact same time in separate regions of the frame each keep their own clip. */
    @Test
    fun testSimultaneousTricksByDistinctPeopleBothSurviveDetection() {
        val motion = slide(start = 15)
        val frames = (0 until 60).map { index ->
            MultiPoseFrame(
                frameIndex = index * 3, timestamp = index * PoseFixture.frameInterval,
                people = listOf(
                    DetectedPerson.fixture(PoseFixture.body(index = index, hip = 0.2f to motion[index]).keypoints),
                    DetectedPerson.fixture(PoseFixture.body(index = index, hip = 0.8f to motion[index]).keypoints),
                ),
            )
        }

        val detection = pipeline.detect(frames, mode = PersonMode.everyone, renderedPixelSize = size)

        assertEquals(2, detection.clips.size)
        assertEquals(2, detection.people.size)
        assertEquals(2, detection.clips.mapNotNull { it.personID }.toSet().size)
    }

    /**
     * When two tracks overlap on the same moving athlete (for example, from duplicate detector boxes), end-to-end
     * detection collapses them to a single clip and drops the redundant track from `people`.
     */
    @Test
    fun testOverlappingDuplicateTracksCollapseToOneClipAndOnePerson() {
        val motion = slide(start = 15)
        val frames = (0 until 60).map { index ->
            MultiPoseFrame(
                frameIndex = index * 3, timestamp = index * PoseFixture.frameInterval,
                people = listOf(
                    DetectedPerson.fixture(
                        PoseFixture.body(index = index, hip = 0.50f to motion[index]).keypoints, score = 0.9f,
                    ),
                    DetectedPerson.fixture(
                        PoseFixture.body(index = index, hip = 0.52f to motion[index]).keypoints, score = 0.6f,
                    ),
                ),
            )
        }

        val detection = pipeline.detect(frames, mode = PersonMode.everyone, renderedPixelSize = size)

        assertEquals(1, detection.clips.size)
        assertEquals(1, detection.people.size)
        assertEquals(detection.people[0].id, detection.clips[0].personID)
    }

    // Fixtures

    private fun athleteAndBystander(): List<MultiPoseFrame> {
        val athlete =
            PoseFixture.slide(quietFrames = 15, start = 0.2f, perFrame = 0.1f, movingFrames = 6, tailFrames = 14)
        return athlete.mapIndexed { index, y ->
            MultiPoseFrame(
                frameIndex = index * 3, timestamp = index * PoseFixture.frameInterval,
                people = listOf(
                    DetectedPerson.fixture(
                        PoseFixture.body(index = index, hip = 0.2f to 0.5f).keypoints, score = 0.95f,
                    ),
                    DetectedPerson.fixture(
                        PoseFixture.body(index = index, hip = 0.65f to y).keypoints, score = 0.8f,
                    ),
                ),
            )
        }
    }

    /** Hip heights for a 60-frame take: still at 0.2, a six-frame slide down starting at [start], then still at the
     * bottom. */
    private fun slide(start: Int): List<Float> = PoseFixture.slide(
        quietFrames = start, start = 0.2f, perFrame = 0.1f, movingFrames = 6, tailFrames = 60 - start - 6,
    )
}
