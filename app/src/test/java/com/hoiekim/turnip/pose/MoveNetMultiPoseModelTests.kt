package com.hoiekim.turnip.pose

import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * `MoveNetMultiPoseModel.validateShape` is pure so it can be exercised without the gitignored `.tflite` — the load
 * path itself is covered by the same function via `load`.
 */
class MoveNetMultiPoseModelTests {
    /** MultiPose's reported output shape, six people of 56 values each, is accepted. */
    @Test
    fun testValidateOutputShapeAcceptsMultiPose() {
        MoveNetMultiPoseModel.validateShape(
            shape = listOf(1, 6, 56),
            expected = MoveNetMultiPoseModel.expectedOutputShape,
            tensorName = "output",
        )
    }

    /**
     * A single-pose MoveNet takes the same resize, allocates and runs, so the output shape is what tells it apart at
     * load — without this a Thunder or Lightning file would fail only in the parse, on the first frame.
     */
    @Test
    fun testValidateOutputShapeRejectsASinglePoseModel() {
        assertThrows(PoseError::class.java) {
            MoveNetMultiPoseModel.validateShape(
                shape = listOf(1, 1, 17, 3),
                expected = MoveNetMultiPoseModel.expectedOutputShape,
                tensorName = "output",
            )
        }
    }

    /**
     * The failure must be the typed `PoseError` naming the expected shape, so the contributor sees *which* model to
     * fetch rather than a bare mismatch.
     */
    @Test
    fun testValidateOutputShapeErrorNamesBothShapes() {
        val error = assertThrows(PoseError::class.java) {
            MoveNetMultiPoseModel.validateShape(
                shape = listOf(1, 1, 17, 3),
                expected = MoveNetMultiPoseModel.expectedOutputShape,
                tensorName = "output",
            )
        }
        val message = (error as? PoseError.InferenceFailed)?.value
            ?: throw AssertionError("expected PoseError.InferenceFailed, got $error")
        assertTrue("error should name the expected shape: $message", message.contains("[1, 6, 56]"))
        assertTrue("error should name the bundled shape: $message", message.contains("[1, 1, 17, 3]"))
    }
}
