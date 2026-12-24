package com.hoiekim.turnip.pose

/**
 * Runs multi-person 2D pose estimation on video frames (17 COCO keypoints per person, frame-normalized to [0, 1] in
 * display orientation).
 *
 * Conforming engines serialize inference off the main thread so callers across the file-processing pipeline
 * (`ProcessingPipeline`) and the live camera path (`CameraCaptureViewModel`) can invoke inference without knowing
 * which model backs it.
 */
interface PoseEngine : AutoCloseable {
    /**
     * Stable identifier recorded on contributed sources (`sources.pose_engine`) and matched against trick-model
     * manifests (`input_desc.pose_engine`).
     */
    val engineIdentifier: String

    /**
     * Reduces a pixel buffer to a [PoseModelInput] off the inference lock so the live capture path can preprocess on
     * its own executor and only take the lock for inference.
     */
    val inputPreparer: PoseInputPreparer

    /** Preprocesses, then infers. Used by the file-based processing path. */
    suspend fun runInference(pixelBuffer: PixelBuffer): List<DetectedPerson>

    /** Runs inference on an already-prepared input and returns frame-normalized people. */
    suspend fun runInference(input: PoseModelInput): List<DetectedPerson>
}

/**
 * Loads the active on-device pose engine off the main thread.
 *
 * Defaults to RTMPose-t (`rtmpose-t-256x192`); set `TURNIP_POSE_ENGINE=movenet` (or `movenet-mp-lightning-384`) in
 * the process environment to fall back to [MoveNetMultiPoseModel].
 */
object PoseEngineLoader {
    const val environmentKey = "TURNIP_POSE_ENGINE"

    fun resolveEngineIdentifier(environment: Map<String, String> = System.getenv()): String =
        when (environment[environmentKey]?.lowercase()) {
            "movenet", MoveNetMultiPoseModel.engineIdentifier -> MoveNetMultiPoseModel.engineIdentifier
            else -> RTMPoseModel.engineIdentifier
        }

    val activeEngineIdentifier: String
        get() = resolveEngineIdentifier()

    suspend fun load(environment: Map<String, String> = System.getenv()): PoseEngine =
        if (resolveEngineIdentifier(environment) == RTMPoseModel.engineIdentifier) {
            RTMPoseModel.load()
        } else {
            MoveNetMultiPoseModel.load()
        }
}
