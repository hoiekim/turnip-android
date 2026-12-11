package com.hoiekim.turnip.settings

import com.hoiekim.turnip.pose.VideoFrameSampler

// Stubs for the settings part's types, mirroring Turnip/Settings/*.swift (docs/PORTING.md §7). Deleted at merge.
// TurnipSettings is declared with the two members the camera reads, constructible so the camera's view model
// tests can hand one in, as the Swift tests do.

enum class AnalysisMode(val rawValue: String) {
    realTime("realTime"),
    offline("offline"),
}

enum class PersonMode(val rawValue: String) {
    one("one"),
    everyone("everyone"),
}

class TurnipSettings(
    var analysisMode: AnalysisMode = AnalysisMode.realTime,
    analysisGranularity: Int = VideoFrameSampler.targetSamplesPerSecond,
) {
    val analysisGranularity: Int = analysisGranularity
}

class TurnipSettingsStore private constructor() {
    val current: TurnipSettings get() = TODO("stub")

    companion object {
        val shared: TurnipSettingsStore by lazy { TODO("stub") }
    }
}
