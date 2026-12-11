package com.hoiekim.turnip.pose

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class PoseKeypointParsingTests {
    /**
     * 17 keypoints x (y, x, score), with distinct values so we can catch an accidental y/x swap — a well-known
     * MoveNet integration bug.
     */
    private fun makeRawValues(): List<Float> = (0 until 17).flatMap { index ->
        val base = index.toFloat()
        listOf(base + 0.1f, base + 0.2f, base + 0.3f) // y, x, score
    }

    @Test
    fun testParseProducesSeventeenKeypointsInOrderWithYBeforeX() {
        val keypoints = PoseKeypoint.parse(values = makeRawValues())

        assertEquals(PoseKeypoint.names.size, keypoints.size)

        keypoints.forEachIndexed { index, keypoint ->
            val base = index.toFloat()
            assertEquals(PoseKeypoint.names[index], keypoint.name)
            assertEquals(base + 0.1f, keypoint.y, 0.0001f)
            assertEquals(base + 0.2f, keypoint.x, 0.0001f)
            assertEquals(base + 0.3f, keypoint.confidence, 0.0001f)
        }
    }

    @Test
    fun testUsableKeypointCountExcludesLowConfidence() {
        val values = MutableList(51) { 0f }
        // Keypoint 0: confidence above threshold. Keypoint 1: below threshold.
        values[2] = 0.9f
        values[5] = 0.1f

        val keypoints = PoseKeypoint.parse(values = values)
        val result = PoseFrameResult(frameIndex = 0, timestamp = 0.0, keypoints = keypoints)

        assertEquals(1, result.usableKeypointCount)
    }

    @Test
    fun testParseThrowsOnMalformedInput() {
        val tooShort = listOf(0.1f, 0.2f, 0.3f)

        assertThrows(PoseError::class.java) { PoseKeypoint.parse(values = tooShort) }
    }
}

class DetectedPersonParsingTests {
    /**
     * Six people's worth of values, each scored `scores[index]`, with every value distinct so a swapped field shows:
     * keypoint `k` of person `p` is (y, x, score) = (p + k / 100, p + k / 100 + 0.001, 0.5) and the box is
     * (ymin, xmin, ymax, xmax) = (p + 0.1, p + 0.2, p + 0.3, p + 0.4).
     */
    private fun makeRawValues(scores: List<Float>): List<Float> = scores.flatMapIndexed { person, score ->
        val base = person.toFloat()
        val keypoints = (0 until 17).flatMap { index ->
            val value = base + index.toFloat() / 100
            listOf(value, value + 0.001f, 0.5f)
        }
        keypoints + listOf(base + 0.1f, base + 0.2f, base + 0.3f, base + 0.4f, score)
    }

    @Test
    fun testParseKeepsOnlyPeopleAtOrAboveTheMinimumScoreInModelOrder() {
        val people = DetectedPerson.parse(values = makeRawValues(scores = listOf(0.6f, 0.1f, 0.25f, 0f, 0.9f, 0.24f)))

        assertEquals(listOf(0.6f, 0.25f, 0.9f), people.map { it.score })
    }

    /** The box is y-first like the keypoints: (ymin, xmin, ymax, xmax). */
    @Test
    fun testParseReadsTheBoxYFirst() {
        val people = DetectedPerson.parse(values = makeRawValues(scores = listOf(0f, 0.8f, 0f, 0f, 0f, 0f)))

        val box = people.first().box
        assertEquals(1.1f, box.minY, 0.0001f)
        assertEquals(1.2f, box.minX, 0.0001f)
        assertEquals(1.3f, box.maxY, 0.0001f)
        assertEquals(1.4f, box.maxX, 0.0001f)
    }

    @Test
    fun testParseReadsEachPersonsOwnKeypointsInCOCOOrder() {
        val people = DetectedPerson.parse(values = makeRawValues(scores = listOf(0f, 0f, 0.8f, 0f, 0f, 0f)))

        val keypoints = people.first().keypoints
        assertEquals(PoseKeypoint.names, keypoints.map { it.name })
        assertEquals(2.16f, keypoints[16].y, 0.0001f)
        assertEquals(2.161f, keypoints[16].x, 0.0001f)
        assertEquals(0.5f, keypoints[16].confidence, 0.0001f)
    }

    @Test
    fun testParseThrowsOnASinglePoseOutput() {
        assertThrows(PoseError::class.java) { DetectedPerson.parse(values = List(51) { 0f }) }
    }

    @Test
    fun testMostConfidentKeypointsAreThoseOfTheHighestScoringPerson() {
        val people = DetectedPerson.parse(values = makeRawValues(scores = listOf(0.4f, 0.9f, 0.7f, 0f, 0f, 0f)))

        assertEquals(1.0f, people.mostConfidentKeypoints.firstOrNull()?.y ?: Float.NaN, 0.0001f)
    }

    /** Nobody found reads as no pose, which every consumer already treats as nothing located. */
    @Test
    fun testMostConfidentKeypointsAreEmptyWhenNobodyWasFound() {
        assertEquals(emptyList<PoseKeypoint>(), emptyList<DetectedPerson>().mostConfidentKeypoints)
    }
}
