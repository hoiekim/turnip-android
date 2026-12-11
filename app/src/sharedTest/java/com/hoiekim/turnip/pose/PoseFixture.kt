package com.hoiekim.turnip.pose

import com.hoiekim.turnip.foundation.TimeInterval
import com.hoiekim.turnip.trickdetection.NormalizedRect

/**
 * A positioned keypoint seed for fixture builders: where the keypoint sits plus the confidence the fixture should
 * carry. The seed is shared by the crop-rect and motion-signal fixtures in this target.
 */
data class KeypointSeed(
    var x: Float,
    var y: Float,
    var confidence: Float,
)

/**
 * Synthetic [PoseFrameResult]s for the pose-consuming tests. No video and no model: [body] lays out a whole confident
 * athlete, which the motion signal needs; [frame] places only the hips and upper body and fills the rest of the 17
 * keypoints in below the confidence threshold, which is enough for crop and clip tests.
 *
 * Swift's `(x: Float, y: Float)` tuples are `Pair<Float, Float>`s here, `first` the x and `second` the y
 * (`hip = 0.5f to 0.5f`).
 */
object PoseFixture {
    /** 30 fps sampled at the pipeline's stride of 3. */
    const val frameInterval: TimeInterval = 0.1

    private val hipNames: Set<String> = setOf("left_hip", "right_hip")
    private val upperBodyNames: Set<String> = setOf("left_shoulder", "right_shoulder", "nose")

    fun frame(
        index: Int,
        hip: Pair<Float, Float>?,
        upperBody: Pair<Float, Float>? = null,
        leftHip: KeypointSeed? = null,
        rightHip: KeypointSeed? = null,
    ): PoseFrameResult {
        val keypoints = PoseKeypoint.names.map { name ->
            if (name == "left_hip" && leftHip != null) {
                return@map PoseKeypoint(name = name, y = leftHip.y, x = leftHip.x, confidence = leftHip.confidence)
            }
            if (name == "right_hip" && rightHip != null) {
                return@map PoseKeypoint(name = name, y = rightHip.y, x = rightHip.x, confidence = rightHip.confidence)
            }
            if (hip != null && hipNames.contains(name)) {
                return@map PoseKeypoint(name = name, y = hip.second, x = hip.first, confidence = 0.9f)
            }
            if (upperBody != null && upperBodyNames.contains(name)) {
                return@map PoseKeypoint(name = name, y = upperBody.second, x = upperBody.first, confidence = 0.9f)
            }
            PoseKeypoint(name = name, y = 0f, x = 0f, confidence = 0.05f)
        }
        return PoseFrameResult(
            frameIndex = index * 3,
            timestamp = index.toDouble() * frameInterval,
            keypoints = keypoints,
        )
    }

    /**
     * One frame per x position, hips confident, y fixed — the shape most motion fixtures want. [blankFrames] drops
     * every keypoint on those indices below the confidence threshold.
     */
    fun frames(hipXPositions: List<Float>, blankFrames: Set<Int> = emptySet()): List<PoseFrameResult> =
        hipXPositions.mapIndexed { index, x ->
            frame(index = index, hip = if (blankFrames.contains(index)) null else x to 0.5f)
        }

    /**
     * Where each joint of a standing athlete sits relative to the hip midpoint, in torso lengths (shoulder midpoint to
     * hip midpoint), y down.
     */
    val standingLayout: Map<String, Pair<Float, Float>> = mapOf(
        "nose" to (0f to -1.4f), "left_eye" to (-0.1f to -1.5f), "right_eye" to (0.1f to -1.5f),
        "left_ear" to (-0.2f to -1.45f), "right_ear" to (0.2f to -1.45f),
        "left_shoulder" to (-0.4f to -1f), "right_shoulder" to (0.4f to -1f),
        "left_elbow" to (-0.5f to -0.5f), "right_elbow" to (0.5f to -0.5f),
        "left_wrist" to (-0.5f to 0f), "right_wrist" to (0.5f to 0f),
        "left_hip" to (-0.25f to 0f), "right_hip" to (0.25f to 0f),
        "left_knee" to (-0.25f to 0.9f), "right_knee" to (0.25f to 0.9f),
        "left_ankle" to (-0.25f to 1.8f), "right_ankle" to (0.25f to 1.8f),
    )

    /**
     * A whole athlete with every joint confident, laid out around the hip midpoint [hip] with a torso [torso] long in
     * normalized units. The motion signal compares joint by joint and scales by torso length, so a fixture that wants
     * motion measured needs a whole body. [offsets] moves single joints off the standing layout, in normalized units
     * (a kick moves a leg, not the hips); [dropped] puts joints below the confidence threshold.
     */
    fun body(
        index: Int,
        hip: Pair<Float, Float>,
        torso: Float = 0.1f,
        offsets: Map<String, Pair<Float, Float>> = emptyMap(),
        dropped: Set<String> = emptySet(),
        interval: TimeInterval = frameInterval,
    ): PoseFrameResult {
        val keypoints = PoseKeypoint.names.map { name ->
            val layout = standingLayout[name] ?: (0f to 0f)
            val offset = offsets[name] ?: (0f to 0f)
            PoseKeypoint(
                name = name,
                y = hip.second + layout.second * torso + offset.second,
                x = hip.first + layout.first * torso + offset.first,
                confidence = if (dropped.contains(name)) 0.05f else 0.9f,
            )
        }
        return PoseFrameResult(frameIndex = index * 3, timestamp = index.toDouble() * interval, keypoints = keypoints)
    }

    /** One whole-body frame per hip x position, y fixed — the body counterpart of [frames]. */
    fun bodies(
        hipXPositions: List<Float>,
        torso: Float = 0.1f,
        interval: TimeInterval = frameInterval,
    ): List<PoseFrameResult> = hipXPositions.mapIndexed { index, x ->
        body(index = index, hip = x to 0.5f, torso = torso, interval = interval)
    }

    /** Positions for a quiet head, a constant-speed slide, then a quiet tail. */
    fun slide(quietFrames: Int, start: Float, perFrame: Float, movingFrames: Int, tailFrames: Int): List<Float> {
        val moving = (1..movingFrames).map { start + perFrame * it.toFloat() }
        return List(quietFrames) { start } + moving + List(tailFrames) { moving[moving.size - 1] }
    }
}

/**
 * A fixture pose as one person the model found, boxed around its confident joints (or every joint, when none is
 * confident).
 */
fun DetectedPerson.Companion.fixture(keypoints: List<PoseKeypoint>, score: Float = 0.9f): DetectedPerson {
    val confident = keypoints.filter { it.confidence > PoseKeypoint.confidenceThreshold }
    val points = confident.ifEmpty { keypoints }
    return DetectedPerson(
        score = score,
        box = NormalizedRect(
            minX = points.minOfOrNull { it.x } ?: 0f,
            maxX = points.maxOfOrNull { it.x } ?: 0f,
            minY = points.minOfOrNull { it.y } ?: 0f,
            maxY = points.maxOfOrNull { it.y } ?: 0f,
        ),
        keypoints = keypoints,
    )
}

/**
 * A fixture frame holding one person: Swift's `MultiPoseFrame.init(single:)`, a factory function since Kotlin can't
 * add a constructor from outside the class. Keeps the fixture itself as the frame's one-person view, so frames that
 * come back out of the pipeline still equal the fixture.
 */
fun MultiPoseFrame(single: PoseFrameResult): MultiPoseFrame = MultiPoseFrame(
    primary = single,
    people = if (single.keypoints.isEmpty()) emptyList() else listOf(DetectedPerson.fixture(single.keypoints)),
)

/** `MultiPoseFrame.init(single:)` as a function reference (`frames.map(MultiPoseFrame::single)`). */
fun MultiPoseFrame.Companion.single(frame: PoseFrameResult): MultiPoseFrame = MultiPoseFrame(single = frame)
