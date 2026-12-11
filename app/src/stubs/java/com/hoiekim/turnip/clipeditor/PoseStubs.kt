package com.hoiekim.turnip.clipeditor

import com.hoiekim.turnip.foundation.CGAffineTransform
import com.hoiekim.turnip.foundation.TimeInterval
import com.hoiekim.turnip.media.AVAsset
import com.hoiekim.turnip.trickdetection.TrickWindow
import java.io.File

// Stubs for the pose part (docs/PORTING.md §7): the ClipEditor declarations RollTrackTests uses.

/** Stub of `HorizonLeveler.swift`'s `enum HorizonLeveler`. */
object HorizonLeveler {
    /** `levelingRotation(forHorizonTilts:)`. */
    fun levelingRotation(tilts: List<Double>): Double? = TODO("stub")
}

/** Stub of `ClipLeveler.swift`'s `enum ClipLeveler`. */
object ClipLeveler {
    /** `levelingRotation(in:window:)`. */
    suspend fun levelingRotation(asset: AVAsset, window: TrickWindow): Double? = TODO("stub")
}

/**
 * Stub of the test helper `HorizonVideoFixture` (TurnipTests/HorizonLevelerTests.swift), which the ClipEditor port
 * owns and is expected to put in androidTest (it writes movies). `rollSamples` are Swift's `(time:, tilt:)` tuples.
 */
object HorizonVideoFixture {
    val tilt: Double get() = TODO("stub")

    @Suppress("LongParameterList")
    suspend fun write(
        tilt: Double,
        width: Int,
        height: Int,
        transform: CGAffineTransform = CGAffineTransform.identity,
        fps: Int = 30,
        rollSamples: List<Pair<TimeInterval, Double>>? = null,
    ): File = TODO("stub")
}
