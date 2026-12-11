package com.hoiekim.turnip.media

import com.hoiekim.turnip.foundation.TimeInterval

// Stubs for the media part's types, mirroring Turnip/Media/RollTrack.swift (docs/PORTING.md §7). Deleted at merge.

object RollTrack {
    val identifier: String = "mdta/com.hoiekim.turnip.roll"

    val sampleInterval: TimeInterval = 1.0 / 30

    fun tilt(gravityX: Double, gravityY: Double, videoRotationDegrees: Int, isFrontCamera: Boolean): Double? =
        TODO("stub")
}
