package com.hoiekim.turnip.pose

import android.graphics.Bitmap
import com.hoiekim.turnip.foundation.CGFloat
import com.hoiekim.turnip.foundation.CGRect
import com.hoiekim.turnip.foundation.CGSize
import com.hoiekim.turnip.foundation.TimeInterval
import com.hoiekim.turnip.trickdetection.NormalizedRect
import java.util.UUID

// Stubs for the pose part's types, mirroring Turnip/Pose/*.swift (docs/PORTING.md §7). Deleted at merge.
// The value types are declared whole (a data class has no body to stub), with the constants the livepose tests
// read; MultiPoseFrame's convenience constructor derives `primary` exactly as Swift's does, since the packed-frame
// and store tests round-trip through it.

data class PoseKeypoint(
    val name: String,
    val y: Float,
    val x: Float,
    val confidence: Float,
    val id: UUID = UUID.randomUUID(),
) {
    companion object {
        val confidenceThreshold: Float = 0.3f

        val names: List<String> = listOf(
            "nose", "left_eye", "right_eye", "left_ear", "right_ear",
            "left_shoulder", "right_shoulder", "left_elbow", "right_elbow",
            "left_wrist", "right_wrist", "left_hip", "right_hip",
            "left_knee", "right_knee", "left_ankle", "right_ankle",
        )
    }
}

data class DetectedPerson(
    val score: Float,
    val box: NormalizedRect,
    val keypoints: List<PoseKeypoint>,
) {
    companion object {
        val maximumCount: Int = 6
    }
}

data class PoseFrameResult(
    val frameIndex: Int,
    val timestamp: TimeInterval,
    val keypoints: List<PoseKeypoint>,
    val id: UUID = UUID.randomUUID(),
)

data class MultiPoseFrame(
    val primary: PoseFrameResult,
    val people: List<DetectedPerson>,
) {
    val frameIndex: Int get() = primary.frameIndex
    val timestamp: TimeInterval get() = primary.timestamp

    constructor(frameIndex: Int, timestamp: TimeInterval, people: List<DetectedPerson>) : this(
        PoseFrameResult(frameIndex, timestamp, people.maxByOrNull { it.score }?.keypoints ?: emptyList()),
        people,
    )
}

data class LetterboxMapping(
    val scale: CGFloat,
    val offsetX: CGFloat,
    val offsetY: CGFloat,
    val inputSize: CGSize,
    val sourceExtent: CGRect,
)

data class PoseModelInput(
    val tensor: ByteArray,
    val mapping: LetterboxMapping,
)

class PoseInputPreparer(val longSide: Int) {
    fun prepare(pixelBuffer: Bitmap, rotationDegrees: Int = 0): PoseModelInput = TODO("stub")
}

sealed class PoseError(message: String) : Exception(message) {
    data class InferenceFailed(val value: String) : PoseError("Pose inference failed: $value")
}

object PoseResultLogger {
    @Suppress("UNUSED_PARAMETER")
    fun log(result: PoseFrameResult) {
        // Stub: logging only, so the drain under test runs.
    }
}

class MoveNetMultiPoseModel private constructor() {
    val inputPreparer: PoseInputPreparer get() = TODO("stub")

    suspend fun runInference(input: PoseModelInput): List<DetectedPerson> = TODO("stub")

    companion object {
        suspend fun load(): MoveNetMultiPoseModel = TODO("stub")
    }
}

class VideoFrameSampler private constructor() {
    companion object {
        val targetSamplesPerSecond: Int = 10
    }
}

object PoseOverlayView {
    val edges: List<Pair<String, String>> = listOf(
        "left_shoulder" to "right_shoulder", "left_hip" to "right_hip",
        "left_shoulder" to "left_hip", "right_shoulder" to "right_hip",
        "left_shoulder" to "left_elbow", "left_elbow" to "left_wrist",
        "right_shoulder" to "right_elbow", "right_elbow" to "right_wrist",
        "left_hip" to "left_knee", "left_knee" to "left_ankle",
        "right_hip" to "right_knee", "right_knee" to "right_ankle",
        "nose" to "left_eye", "nose" to "right_eye",
        "left_eye" to "left_ear", "right_eye" to "right_ear",
    )
}
