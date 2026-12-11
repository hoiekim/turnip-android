package com.hoiekim.turnip.camera

import com.hoiekim.turnip.processing.DetectedClips
import com.hoiekim.turnip.processing.PartialPoseFrames
import java.io.File

/**
 * A finished take, handed from the camera screen to whoever keeps it: the file in app storage, plus the clips
 * detected live while it was being recorded (with the frames they were scored from) when live inference covered the
 * whole take. [detectedClips] is null when it did not — the model was still loading, the queue shed samples, the
 * device throttled — and the take goes through Processing like a picked video.
 */
data class CameraRecording(
    val fileURL: File,
    val detectedClips: DetectedClips?,
    /**
     * What live inference did score when it fell short, so Processing analyzes only the rest. Null when
     * [detectedClips] is set, and when nothing was scored live at all.
     */
    val partialPose: PartialPoseFrames? = null,
    /**
     * Every frame live inference scored, whether or not they covered the take: what the pose archive keeps for the
     * take once it is in the gallery (`VideoPoseArchive`), so analyzing it again later reuses them. Null when nothing
     * was scored live.
     */
    val livePose: PartialPoseFrames? = null,
)
