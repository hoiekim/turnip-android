package com.hoiekim.turnip.livepose

import com.hoiekim.turnip.foundation.TimeInterval
import com.hoiekim.turnip.pose.DetectedPerson
import com.hoiekim.turnip.pose.MultiPoseFrame
import com.hoiekim.turnip.pose.PoseFrameResult
import com.hoiekim.turnip.pose.PoseKeypoint
import com.hoiekim.turnip.trickdetection.NormalizedRect

// The parts of TurnipTests/PoseFixture.swift the live pose tests use: `PoseFixture.body`, `DetectedPerson.fixture`
// and `MultiPoseFrame(single:)`. That fixture belongs to the pose part's test sources; this package keeps its own
// copy, under names of its own, so the two merge without clashing.

/** Synthetic whole-body `PoseFrameResult`s: no video and no model. */
internal object LivePoseFixture {
    /** 30 fps sampled at the pipeline's stride of 3. */
    const val frameInterval: TimeInterval = 0.1

    /**
     * Where each joint of a standing athlete sits relative to the hip midpoint, in torso lengths (shoulder midpoint
     * to hip midpoint), y down.
     */
    private val standingLayout: Map<String, Pair<Float, Float>> = mapOf(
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
     * A whole athlete with every joint confident, laid out around the hip midpoint `hip` (x, y) with a torso
     * [torso] long in normalized units.
     */
    fun body(
        index: Int,
        hip: Pair<Float, Float>,
        torso: Float = 0.1f,
        interval: TimeInterval = frameInterval,
    ): PoseFrameResult {
        val keypoints = PoseKeypoint.names.map { name ->
            val (layoutX, layoutY) = standingLayout[name] ?: (0f to 0f)
            PoseKeypoint(
                name = name,
                y = hip.second + layoutY * torso,
                x = hip.first + layoutX * torso,
                confidence = 0.9f,
            )
        }
        return PoseFrameResult(frameIndex = index * 3, timestamp = index.toDouble() * interval, keypoints = keypoints)
    }
}

/**
 * A fixture pose as one person the model found, boxed around its confident joints (or every joint, when none is
 * confident).
 */
internal fun fixturePerson(keypoints: List<PoseKeypoint>, score: Float = 0.9f): DetectedPerson {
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
 * A fixture frame holding one person. Keeps the fixture itself as the frame's one-person view, so frames that come
 * back out of the pipeline still equal the fixture.
 */
internal fun singlePersonFrame(frame: PoseFrameResult): MultiPoseFrame = MultiPoseFrame(
    primary = frame,
    people = if (frame.keypoints.isEmpty()) emptyList() else listOf(fixturePerson(frame.keypoints)),
)
