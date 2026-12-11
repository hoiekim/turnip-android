package com.hoiekim.turnip.pose

import android.graphics.Bitmap
import androidx.compose.ui.graphics.Color
import com.hoiekim.turnip.foundation.CGPoint
import com.hoiekim.turnip.foundation.CMTime
import com.hoiekim.turnip.foundation.TimeInterval
import com.hoiekim.turnip.trickdetection.TrickWindow
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.net.URI

// Stubs for the cliplist part (docs/PORTING.md §7): deleted at merge, replaced by the real port.

@Serializable
data class PoseKeypoint(val name: String, val y: Float, val x: Float, val confidence: Float) {
    companion object {
        val names: List<String> get() = TODO("stub")
    }
}

@Serializable
data class PoseFrameResult(
    @SerialName("f") val frameIndex: Int,
    @SerialName("t") val timestamp: TimeInterval,
    @SerialName("k") val keypoints: List<PoseKeypoint>,
)

@Serializable
data class PoseTrack(val id: Int, val frames: List<PoseFrameResult>)

data class LabColor(val lightness: Float, val greenRed: Float, val blueYellow: Float) {
    val cgColor: Color get() = TODO("stub")

    fun distance(other: LabColor): Float = TODO("stub")

    companion object {
        /** `init(red:green:blue:)`. */
        fun red(red: Float, green: Float, blue: Float): LabColor = TODO("stub")

        /** `init?(_ color: CGColor)`. */
        operator fun invoke(color: Color): LabColor? = TODO("stub")

        fun median(colors: List<LabColor>): LabColor? = TODO("stub")
    }
}

data class TorsoSample(
    val timestamp: TimeInterval,
    val leftShoulder: CGPoint,
    val rightShoulder: CGPoint,
    val leftHip: CGPoint,
    val rightHip: CGPoint,
    val confidence: Float,
) {
    val readingPoints: List<CGPoint> get() = TODO("stub")

    companion object {
        /** `init?(frame:)`. */
        operator fun invoke(frame: PoseFrameResult): TorsoSample? = TODO("stub")

        fun picks(
            frames: List<PoseFrameResult>,
            window: TrickWindow,
            count: Int = 2,
            spacing: TimeInterval = 0.5,
        ): List<TorsoSample> = TODO("stub")
    }
}

class TorsoColorReader {
    suspend fun color(samples: List<TorsoSample>, asset: URI): LabColor? = TODO("stub")

    companion object {
        fun colors(image: Bitmap, points: List<CGPoint>): List<LabColor> = TODO("stub")
    }
}

object VideoFrameSampler {
    fun compositionFrameDuration(minFrameDuration: CMTime, nominalFrameRate: Float): CMTime = TODO("stub")
}

/** PoseFixture (a pose test helper). */
object PoseFixture {
    val frameInterval: TimeInterval get() = TODO("stub")

    fun frame(
        index: Int,
        hip: Pair<Float, Float>?,
        upperBody: Pair<Float, Float>? = null,
    ): PoseFrameResult = TODO("stub")

    fun frames(hipXPositions: List<Float>, blankFrames: Set<Int> = emptySet()): List<PoseFrameResult> = TODO("stub")

    fun body(
        index: Int,
        hip: Pair<Float, Float>,
        torso: Float = 0.1f,
        offsets: Map<String, Pair<Float, Float>> = emptyMap(),
        dropped: Set<String> = emptySet(),
    ): PoseFrameResult = TODO("stub")

    fun bodies(hipXPositions: List<Float>, torso: Float = 0.1f): List<PoseFrameResult> = TODO("stub")

    fun slide(quietFrames: Int, start: Float, perFrame: Float, movingFrames: Int, tailFrames: Int): List<Float> =
        TODO("stub")
}

/** TestVideoWriter (a test helper that writes a real video). */
object TestVideoWriter {
    suspend fun writeTestVideo(frameCount: Int, width: Int, height: Int, fps: Int): java.io.File = TODO("stub")
}
