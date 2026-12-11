package com.hoiekim.turnip.pose

import com.hoiekim.turnip.foundation.TimeInterval
import java.io.File

// Stubs for the clip editor port (docs/PORTING.md §7): the pose declarations it uses, mirrored from the Swift
// sources, with TODO bodies. Deleted when pose's real port is merged.

/** `PoseKeypoint.swift`'s `PoseKeypoint`. */
data class PoseKeypoint(val name: String, val y: Float, val x: Float, val confidence: Float)

/** `PoseKeypoint.swift`'s `PoseFrameResult`. */
data class PoseFrameResult(val frameIndex: Int, val timestamp: TimeInterval, val keypoints: List<PoseKeypoint>)

/**
 * `TurnipTests/PoseFixture.swift`'s `PoseFixture`, the pose domain's test helper the clip editor's tests build
 * their athletes with. The real one lives in pose's test sources; a hip or upper-body position, Swift's
 * `(x: Float, y: Float)` tuple, is a `Pair` of x and y.
 */
object PoseFixture {
    fun frame(index: Int, hip: Pair<Float, Float>?, upperBody: Pair<Float, Float>? = null): PoseFrameResult =
        TODO("stub")

    fun frames(hipXPositions: List<Float>): List<PoseFrameResult> = TODO("stub")
}

/**
 * `TurnipTests/TestVideoWriter.swift`'s `TestVideoWriter`, the device tests' writer of tiny H.264 movies, which the
 * clip editor's frame-times test reads. The real one lives in androidTest sources beside the sampler tests it serves;
 * the movie's `URL` is a `File`.
 */
object TestVideoWriter {
    suspend fun writeTestVideo(frameCount: Int, width: Int, height: Int, fps: Int): File = TODO("stub")
}
