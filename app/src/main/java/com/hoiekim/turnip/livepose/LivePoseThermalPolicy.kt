package com.hoiekim.turnip.livepose

import android.os.PowerManager
import com.hoiekim.turnip.foundation.TimeInterval

/**
 * The device's thermal state in the four levels iOS's `ProcessInfo.ThermalState` names, which the live pose
 * thermal policy (docs/LIVE_POSE.md "Thermal policy") is written in. Android reports seven
 * (`PowerManager.getCurrentThermalStatus`); [fromThermalStatus] folds them onto these.
 */
enum class ThermalState {
    nominal,
    fair,
    serious,
    critical,
    ;

    companion object {
        /**
         * `PowerManager.THERMAL_STATUS_*` onto iOS's levels. NONE is nominal; LIGHT and MODERATE, throttling the
         * platform says leaves the experience largely unaffected, are fair; SEVERE, where it is "largely
         * impacted", is serious; CRITICAL, EMERGENCY and SHUTDOWN are critical. A status this build does not know
         * about is hotter than any it does, so it reads as critical, the level that cannot make a recording worse.
         */
        fun fromThermalStatus(status: Int): ThermalState = when (status) {
            PowerManager.THERMAL_STATUS_NONE -> nominal
            PowerManager.THERMAL_STATUS_LIGHT, PowerManager.THERMAL_STATUS_MODERATE -> fair
            PowerManager.THERMAL_STATUS_SEVERE -> serious
            else -> critical
        }
    }
}

/**
 * How live inference reacts to the device heating up, per docs/LIVE_POSE.md "Thermal policy": the recording is
 * never touched, only the sampling is. `serious` halves the sample rate; `critical` stops sampling for the rest of
 * the recording.
 */
object LivePoseThermalPolicy {
    enum class Response {
        /** Sample at the normal rate. */
        normal,

        /** Sample at half the normal rate. */
        halved,

        /** Sample nothing further for this recording. */
        stopped,
    }

    fun response(state: ThermalState): Response = when (state) {
        ThermalState.nominal, ThermalState.fair -> Response.normal
        ThermalState.serious -> Response.halved
        ThermalState.critical -> Response.stopped
    }

    /** The gap between kept samples under [response], or null when nothing should be kept. */
    fun sampleInterval(base: TimeInterval, response: Response): TimeInterval? = when (response) {
        Response.normal -> base
        Response.halved -> base * 2
        Response.stopped -> null
    }
}
