package com.hoiekim.turnip.pose

import com.hoiekim.turnip.foundation.AppEnvironment
import com.hoiekim.turnip.foundation.TurnipJson
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * Piecewise-linear isotonic calibration mapping raw SimCC peak scores onto MoveNet's `[0, 1]` confidence scale per
 * COCO joint (fitted in Phase 0 by `turnip-ml/PoseModels/spike/calibrate_scores.py`).
 */
data class PoseScoreCalibration(
    val engine: String,
    val joints: Map<String, Curve>,
) {
    @Serializable
    data class Curve(
        val x: List<Float>,
        val y: List<Float>,
    )

    @Serializable
    private class Payload(
        @SerialName("schema_version") val schemaVersion: Int,
        val engine: String,
        val joints: Map<String, Curve>,
    )

    /** Maps [score] through the joint's piecewise-linear curve, clamping outside the knot range. */
    fun calibrate(score: Float, jointName: String): Float {
        val curve = joints[jointName] ?: return score
        if (curve.x.isEmpty()) return score
        if (score <= curve.x.first()) return curve.y.first()
        val last = curve.x.size - 1
        if (score >= curve.x[last]) return curve.y[last]

        var low = 0
        var high = last
        while (low + 1 < high) {
            val mid = low + (high - low) / 2
            if (curve.x[mid] <= score) {
                low = mid
            } else {
                high = mid
            }
        }
        val span = curve.x[high] - curve.x[low]
        if (span <= 0f) return curve.y[low]
        val fraction = (score - curve.x[low]) / span
        return curve.y[low] + fraction * (curve.y[high] - curve.y[low])
    }

    companion object {
        fun fromJson(json: ByteArray): PoseScoreCalibration {
            val payload = TurnipJson.decodeFromString(
                Payload.serializer(),
                json.decodeToString(throwOnInvalidSequence = true),
            )
            if (payload.schemaVersion != 1) {
                throw PoseError.InferenceFailed("Unsupported calibration schema_version ${payload.schemaVersion}")
            }
            for ((joint, curve) in payload.joints) {
                if (curve.x.isEmpty() || curve.x.size != curve.y.size) {
                    throw PoseError.InferenceFailed("Invalid calibration curve for joint $joint")
                }
            }
            return PoseScoreCalibration(engine = payload.engine, joints = payload.joints)
        }

        fun loadBundled(assetPath: String = "models/calibration_rtmpose_t.json"): PoseScoreCalibration? = try {
            AppEnvironment.appContext.assets.open(assetPath).use { fromJson(it.readBytes()) }
        } catch (_: Exception) {
            null
        }
    }
}
