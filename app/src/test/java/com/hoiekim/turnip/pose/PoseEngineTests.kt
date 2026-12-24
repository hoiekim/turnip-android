package com.hoiekim.turnip.pose

import com.hoiekim.turnip.foundation.CGPoint
import com.hoiekim.turnip.foundation.CGRect
import com.hoiekim.turnip.foundation.CGSize
import com.hoiekim.turnip.trickdetection.NormalizedRect
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PoseEngineTests {
    @Test
    fun moveNetEngineIdentifierMatchesFarmAndMLContract() {
        assertEquals("movenet-mp-lightning-384", MoveNetMultiPoseModel.engineIdentifier)
    }

    @Test
    fun poseEngineInterfaceDispatchesInferenceAndClose() = runBlocking {
        val expected = listOf(
            DetectedPerson(
                score = 0.9f,
                box = NormalizedRect(minX = 0.2f, maxX = 0.6f, minY = 0.1f, maxY = 0.9f),
                keypoints = emptyList(),
            ),
        )
        var closed = false
        val engine: PoseEngine = object : PoseEngine {
            override val engineIdentifier: String = "stub-engine"
            override val inputPreparer: PoseInputPreparer = PoseInputPreparer(longSide = 384)
            override suspend fun runInference(pixelBuffer: PixelBuffer): List<DetectedPerson> = expected
            override suspend fun runInference(input: PoseModelInput): List<DetectedPerson> = expected
            override fun close() {
                closed = true
            }
        }

        assertEquals("stub-engine", engine.engineIdentifier)
        val mapping = LetterboxMapping(
            scale = 1.0,
            offsetX = 0.0,
            offsetY = 0.0,
            inputSize = CGSize(320.0, 320.0),
            sourceExtent = CGRect(CGPoint(0.0, 0.0), CGSize(320.0, 320.0)),
        )
        val result = engine.runInference(PoseModelInput(tensor = ByteArray(0), mapping = mapping))
        assertEquals(expected, result)
        engine.close()
        assertTrue(closed)
    }
}
