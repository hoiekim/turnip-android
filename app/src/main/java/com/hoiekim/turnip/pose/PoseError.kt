package com.hoiekim.turnip.pose

/**
 * Errors from the pose pipeline: frame decode (pipeline step 1), model load, and inference.
 *
 * Named for the failure domain, not the caller: these errors belong to the pipeline itself, so no one screen that
 * surfaces them owns them. The message is the iOS `errorDescription`, word for word.
 */
sealed class PoseError(message: String, cause: Throwable? = null) : Exception(message, cause) {
    data object ModelNotFound : PoseError(
        "MoveNet MultiPose model not found. See Turnip/Models/README.md for download instructions.",
    )

    data class VideoLoadFailed(val underlying: Throwable?) : PoseError(
        if (underlying != null) {
            "Failed to load the selected video: ${underlying.localizedMessage ?: underlying.toString()}"
        } else {
            "Failed to load the selected video."
        },
        underlying,
    )

    data class InferenceFailed(val value: String) : PoseError("Pose inference failed: $value")
}
