package com.hoiekim.turnip.livepose

import com.hoiekim.turnip.pose.MultiPoseFrame
import com.hoiekim.turnip.pose.PoseKeypoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The packed form drops the per-keypoint identity and labels and keeps only the numbers, in COCO order — so a
 * round-trip must restore the values exactly, and nothing else.
 */
class PackedPoseFrameTests {
    @Test
    fun testPackUnpackRestoresAWholeBodyFrame() {
        val frame = singlePersonFrame(LivePoseFixture.body(index = 2, hip = 0.5f to 0.4f))
        val unpacked = PackedPoseFrame(frame).unpack()

        assertEquals(frame.frameIndex, unpacked.frameIndex)
        assertEquals(frame.timestamp, unpacked.timestamp, 0.0)
        assertEquals(1, unpacked.people.size)
        assertEquals(frame.people[0].score, unpacked.people[0].score, 0f)
        assertEquals(frame.people[0].box, unpacked.people[0].box)
        // Names come back from the joint index, not from the stored frame.
        assertEquals(frame.primary.keypoints.map { it.name }, unpacked.primary.keypoints.map { it.name })
        assertSameKeypoints(unpacked.primary.keypoints, frame.primary.keypoints)
    }

    @Test
    fun testPackUnpackRestoresEveryPersonInOrder() {
        val people = (0 until 6).map { index ->
            fixturePerson(
                listOf(PoseKeypoint(name = "nose", y = 0.1f * index.toFloat(), x = 0.2f, confidence = 0.9f)),
                score = 0.9f - index.toFloat() * 0.1f,
            )
        }
        val frame = MultiPoseFrame(frameIndex = 7, timestamp = 0.7, people = people)
        val unpacked = PackedPoseFrame(frame).unpack()

        assertEquals(6, unpacked.people.size)
        assertEquals(people.map { it.score }, unpacked.people.map { it.score })
        for ((got, want) in unpacked.people.zip(people)) {
            assertSameKeypoints(got.keypoints, want.keypoints)
        }
        // The primary is re-derived from the most-confident person, as the rich frame does.
        assertEquals(listOf("nose"), unpacked.primary.keypoints.map { it.name })
    }

    @Test
    fun testPackUnpackRestoresASingleKeypointPerson() {
        // The drain's own fixture shape: one joint, not seventeen.
        val single = fixturePerson(listOf(PoseKeypoint(name = "nose", y = 0.2f, x = 0.1f, confidence = 0.9f)))
        val frameWithSingle = MultiPoseFrame(frameIndex = 0, timestamp = 0.0, people = listOf(single))

        val unpacked = PackedPoseFrame(frameWithSingle).unpack()

        assertEquals(1, unpacked.people.size)
        assertEquals(1, unpacked.people[0].keypoints.size)
        assertEquals("nose", unpacked.people[0].keypoints[0].name)
        assertSameKeypoints(unpacked.people[0].keypoints, single.keypoints)
    }

    @Test
    fun testPackUnpackRestoresAnEmptyFrame() {
        val frame = MultiPoseFrame(frameIndex = 8, timestamp = 0.8, people = emptyList())
        val unpacked = PackedPoseFrame(frame).unpack()

        assertEquals(8, unpacked.frameIndex)
        assertEquals(0.8, unpacked.timestamp, 0.0)
        assertTrue(unpacked.people.isEmpty())
    }

    @Test
    fun testPackedPersonCarriesThreeFloatsPerJointAndNothingElse() {
        val person = fixturePerson(LivePoseFixture.body(index = 0, hip = 0.5f to 0.5f).keypoints)
        val packed = PackedPosePerson(person)

        assertEquals(PoseKeypoint.names.size * 3, packed.keypoints.size)
        assertEquals("y first, then x, then confidence", person.keypoints[0].y, packed.keypoints[0], 0f)
        assertEquals(person.keypoints[0].x, packed.keypoints[1], 0f)
        assertEquals(person.keypoints[0].confidence, packed.keypoints[2], 0f)
    }

    /** Compares keypoints by value — y, x, confidence — not by identity: unpacking mints fresh ids, by design. */
    private fun assertSameKeypoints(lhs: List<PoseKeypoint>, rhs: List<PoseKeypoint>) {
        assertEquals(lhs.map { listOf(it.y, it.x, it.confidence) }, rhs.map { listOf(it.y, it.x, it.confidence) })
    }
}
