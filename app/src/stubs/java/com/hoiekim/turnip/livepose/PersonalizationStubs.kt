package com.hoiekim.turnip.livepose

// Stubs for the personalization part (docs/PORTING.md §7): only the members it uses, mirroring the Swift
// declarations. Deleted at merge and replaced by the real port; everything with logic is TODO("stub").

/** iOS's `ProcessInfo.ThermalState`, which Turnip/LivePose/LivePoseThermalPolicy.swift is written in. */
enum class ThermalState {
    nominal,
    fair,
    serious,
    critical,
    ;

    companion object {
        /** From `PowerManager.getCurrentThermalStatus`. */
        fun fromThermalStatus(status: Int): ThermalState = TODO("stub")
    }
}

/** Turnip/LivePose/LivePoseThermalPolicy.swift */
object LivePoseThermalPolicy {
    enum class Response {
        normal,
        halved,
        stopped,
    }

    fun response(state: ThermalState): Response = TODO("stub")
}
