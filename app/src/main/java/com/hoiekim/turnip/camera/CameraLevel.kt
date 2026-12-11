package com.hoiekim.turnip.camera

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.lang.ref.WeakReference
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.sign
import kotlin.math.sqrt

/**
 * How far the phone is rolled, as the camera's level indicator shows it (`docs/UIUX.md` §1b): read off the same
 * gravity vector the roll track is written from ([RollTrackRecorder]), but in the screen's terms rather than the
 * recorded picture's, since it is drawn on the screen.
 */
data class CameraLevel(
    /**
     * The phone's roll from upright portrait, in radians, clockwise as its holder sees the screen: −π to π. A line
     * drawn on the screen turned by its negative lies along the real horizon.
     */
    val rollRadians: Double,
) {
    /**
     * Which of the four ways to hold the phone the roll is nearest, in quarter turns clockwise from upright portrait:
     * the take is leveled against that one, as the system camera's is.
     */
    val quarterTurns: Int
        get() = roundedHalfAwayFromZero(rollRadians / (PI / 2)).toInt()

    /** How far the phone is tilted from that nearest way of holding it, in degrees, clockwise positive: −45 to 45. */
    val tiltDegrees: Double
        get() = (rollRadians - quarterTurns.toDouble() * PI / 2) * 180 / PI

    companion object {
        /**
         * The least of gravity (in g) that has to lie in the screen's plane for the indicator to show, the sine of
         * 45°: below it the phone is nearer flat than upright, where a roll swings with the smallest movement and
         * says little about the horizon in the picture. Higher than `RollTrack.minimumInPlaneGravity`: a sample
         * skipped in a file costs nothing, a line spinning on screen does.
         */
        val minimumInPlaneGravity: Double = sqrt(0.5)

        /**
         * Swift's failable `init?(gravityX:gravityY:)`, from [GravitySample]'s x (to the right of the portrait screen)
         * and y (toward the top of the phone). Upright, gravity is (0, −1); rolled clockwise by θ it reads
         * (sin θ, −cos θ). Null when the phone is too near flat ([minimumInPlaneGravity]).
         */
        operator fun invoke(gravityX: Double, gravityY: Double): CameraLevel? {
            if (!gravityX.isFinite() || !gravityY.isFinite() || hypot(gravityX, gravityY) < minimumInPlaneGravity) {
                return null
            }
            return CameraLevel(rollRadians = atan2(gravityX, -gravityY))
        }

        /** Swift's `rounded()`: ties away from zero. */
        private fun roundedHalfAwayFromZero(value: Double): Double = sign(value) * floor(abs(value) + 0.5)
    }
}

/**
 * Feeds the camera preview's level indicator while a preview is on screen: gravity from the roll recorder's motion
 * updates, so the app runs one gravity listener, turned into a [CameraLevel] and handed to each observer on the main
 * thread.
 *
 * Observers are held weakly by owner. Two previews can overlap for a moment, a closed camera still sliding away under
 * one just opened, so sampling runs while any is registered rather than being started and stopped by one of them.
 * Its members are called on the main thread.
 */
class CameraLevelMonitor(
    private val recorder: RollTrackRecorder,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
) {
    private class Observer(owner: Any, val onChange: (CameraLevel?) -> Unit) {
        val owner = WeakReference(owner)
    }

    private var observers: List<Observer> = emptyList()

    /**
     * Calls [onChange] with each reading, null while the phone is too near flat to have one, until [owner] is
     * removed or collected. A second registration of the same owner replaces the first.
     */
    fun addObserver(owner: Any, onChange: (CameraLevel?) -> Unit) {
        val wasIdle = observers.isEmpty()
        observers = observers.filter { it.owner.get() !== owner } + Observer(owner, onChange)
        if (!wasIdle) return
        recorder.observeGravity { gravity ->
            val level = CameraLevel(gravityX = gravity.x, gravityY = gravity.y)
            scope.launch { publish(level) }
        }
    }

    fun removeObserver(owner: Any) {
        observers = observers.filter { it.owner.get() !== owner }
        stopIfIdle()
    }

    private fun publish(level: CameraLevel?) {
        observers = observers.filter { it.owner.get() != null }
        for (observer in observers) {
            observer.onChange(level)
        }
        stopIfIdle()
    }

    private fun stopIfIdle() {
        if (observers.isNotEmpty()) return
        recorder.observeGravity(null)
    }
}
