package com.hoiekim.turnip.pose

import org.junit.Assert.assertEquals
import org.junit.Test

class PoseResultLoggerTests {
    @Test
    fun testLineRendersConfidenceAndTimestamp() {
        val keypoints = PoseKeypoint.names.map { name ->
            PoseKeypoint(name = name, y = 0.5f, x = 0.5f, confidence = 0.61f)
        }
        val result = PoseFrameResult(frameIndex = 7, timestamp = 0.23, keypoints = keypoints)

        assertEquals(
            "frame 7 t=0.23s avgConfidence=0.61 usableKeypoints=17/${PoseKeypoint.names.size}",
            PoseResultLogger.line(result = result),
        )
    }

    @Test
    fun testLineRendersEmptyResultAsZeroes() {
        val result = PoseFrameResult(frameIndex = 0, timestamp = 0.0, keypoints = emptyList())

        val line = PoseResultLogger.line(result = result)

        assertEquals("frame 0 t=0.00s avgConfidence=0.00 usableKeypoints=0/${PoseKeypoint.names.size}", line)
    }
}
