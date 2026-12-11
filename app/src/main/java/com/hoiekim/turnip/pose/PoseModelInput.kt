package com.hoiekim.turnip.pose

/**
 * One frame reduced to exactly what `MoveNetMultiPoseModel.runInference(input)` consumes: the packed RGB uint8
 * tensor plus the letterbox geometry that placed the frame in it, so the keypoints the model returns can be mapped
 * back to frame-normalized coordinates.
 *
 * A value on purpose. The live capture path has to let go of every camera frame before its analyzer returns — the
 * camera recycles them from a small pool — so what crosses from the capture executor to the model is this tensor
 * (~258 KB for a portrait frame's 224×384 input), never the frame.
 */
data class PoseModelInput(val tensor: ByteArray, val mapping: LetterboxMapping) {
    override fun equals(other: Any?): Boolean =
        other is PoseModelInput && tensor.contentEquals(other.tensor) && mapping == other.mapping

    override fun hashCode(): Int = tensor.contentHashCode() * 31 + mapping.hashCode()
}
