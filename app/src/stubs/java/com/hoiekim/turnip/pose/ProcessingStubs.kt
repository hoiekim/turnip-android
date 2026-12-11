package com.hoiekim.turnip.pose

import android.graphics.Bitmap
import com.hoiekim.turnip.foundation.CGSize
import com.hoiekim.turnip.foundation.TimeInterval
import com.hoiekim.turnip.trickdetection.*
import java.io.File
import java.net.URI

// Stubs for the processing part (docs/PORTING.md §7): only the members it uses, mirroring Turnip/Pose/*.swift.
// Constants carry their Swift values; everything with logic is TODO("stub").

/** Turnip/Pose/PoseKeypoint.swift */
data class PoseKeypoint(val name: String, val y: Float, val x: Float, val confidence: Float) {
    companion object {
        val names: List<String> = listOf(
            "nose", "left_eye", "right_eye", "left_ear", "right_ear",
            "left_shoulder", "right_shoulder", "left_elbow", "right_elbow",
            "left_wrist", "right_wrist", "left_hip", "right_hip",
            "left_knee", "right_knee", "left_ankle", "right_ankle",
        )
    }
}

/** Turnip/Pose/PoseKeypoint.swift */
data class DetectedPerson(val score: Float, val box: NormalizedRect, val keypoints: List<PoseKeypoint>) {
    companion object
}

/** Turnip/Pose/PoseKeypoint.swift */
data class MultiPoseFrame(val primary: PoseFrameResult, val people: List<DetectedPerson>) {
    constructor(frameIndex: Int, timestamp: TimeInterval, people: List<DetectedPerson>) : this(TODO("stub"), people)

    val frameIndex: Int get() = TODO("stub")
    val timestamp: TimeInterval get() = TODO("stub")

    companion object
}

/** Turnip/Pose/PoseKeypoint.swift */
data class PoseTrack(val id: Int, val frames: List<PoseFrameResult>)

/** Turnip/Pose/PoseKeypoint.swift */
data class PoseFrameResult(val frameIndex: Int, val timestamp: TimeInterval, val keypoints: List<PoseKeypoint>)

/** Turnip/Pose/VideoFrameSampler.swift */
data class SampledFrame(
    val frameIndex: Int,
    val timestamp: TimeInterval,
    val pixelBuffer: Bitmap,
    val renderSize: CGSize,
)

/** Turnip/Pose/VideoFrameSampler.swift */
data class VideoFrameSampler(val sampleRate: Int = targetSamplesPerSecond) {
    suspend fun sampleFrames(asset: URI, handler: suspend (SampledFrame) -> Unit): Unit = TODO("stub")

    suspend fun sampleFrames(asset: URI, times: List<TimeInterval>, handler: suspend (SampledFrame) -> Unit): Unit =
        TODO("stub")

    companion object {
        const val targetSamplesPerSecond: Int = 10
        const val wantedTimeTolerance: TimeInterval = 1e-4

        fun stride(nominalFrameRate: Float, sampleRate: Int = targetSamplesPerSecond): Int = TODO("stub")
    }
}

/** Turnip/Pose/MoveNetMultiPoseModel.swift */
class MoveNetMultiPoseModel private constructor() {
    suspend fun runInference(pixelBuffer: Bitmap): List<DetectedPerson> = TODO("stub")

    companion object {
        const val inputLongSide: Int = 384

        suspend fun load(): MoveNetMultiPoseModel = TODO("stub")
    }
}

// Test helpers the processing tests use (TurnipTests/PoseFixture.swift, TurnipTests/TestVideoWriter.swift). They port
// beside the pose tests; stubbed here until then. The Swift `(x: Float, y: Float)` tuples are `Pair<Float, Float>`.

/** TurnipTests/PoseFixture.swift */
object PoseFixture {
    const val frameInterval: TimeInterval = 0.1

    fun frame(index: Int, hip: Pair<Float, Float>?): PoseFrameResult = TODO("stub")

    fun frames(hipXPositions: List<Float>, blankFrames: Set<Int> = emptySet()): List<PoseFrameResult> = TODO("stub")

    fun body(
        index: Int,
        hip: Pair<Float, Float>,
        torso: Float = 0.1f,
        offsets: Map<String, Pair<Float, Float>> = emptyMap(),
        dropped: Set<String> = emptySet(),
        interval: TimeInterval = frameInterval,
    ): PoseFrameResult = TODO("stub")

    fun slide(quietFrames: Int, start: Float, perFrame: Float, movingFrames: Int, tailFrames: Int): List<Float> =
        TODO("stub")
}

/** TurnipTests/PoseFixture.swift: `DetectedPerson.fixture(_:score:)`. */
fun DetectedPerson.Companion.fixture(keypoints: List<PoseKeypoint>, score: Float = 0.9f): DetectedPerson = TODO("stub")

/** TurnipTests/PoseFixture.swift: `MultiPoseFrame.init(single:)`. */
fun MultiPoseFrame.Companion.single(frame: PoseFrameResult): MultiPoseFrame = TODO("stub")

/** TurnipTests/TestVideoWriter.swift */
object TestVideoWriter {
    suspend fun writeTestVideo(frameCount: Int, width: Int, height: Int, fps: Int): File = TODO("stub")

    fun writeAudioOnlyFile(): File = TODO("stub")
}
