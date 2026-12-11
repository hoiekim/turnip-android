package com.hoiekim.turnip.livepose

import android.content.Context
import android.os.PowerManager
import android.util.Size
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import com.hoiekim.turnip.foundation.AppEnvironment
import com.hoiekim.turnip.foundation.TimeInterval
import com.hoiekim.turnip.pose.PoseInputPreparer
import com.hoiekim.turnip.pose.VideoFrameSampler
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlin.math.roundToInt

/**
 * The capture side of live pose inference: a CameraX [ImageAnalysis] use case bound next to the recorder, and its
 * analyzer.
 *
 * Per docs/LIVE_POSE.md "Capture side": the use case delivers the camera's native YUV_420_888 frames on a dedicated
 * thread and keeps only the latest frame while the analyzer is busy (`STRATEGY_KEEP_ONLY_LATEST`, iOS's
 * `alwaysDiscardsLateVideoFrames`). While a recording is confirmed started, every delivered frame is timestamped
 * against the file's timeline and offered to a [LivePoseFrameGate]; a kept frame is converted (YUV or RGBA, whichever
 * the use case delivers) and reduced to its model input right here, in the callback, and pushed to the recording's
 * channel. The image is closed before the callback returns — the use case recycles them from a small pool, and
 * holding one stalls delivery. Frames the gate passes over cost one lock and a compare; only kept frames pay for the
 * RGB conversion.
 *
 * Analyzed frames share the recording's 16:9 aspect, so the keypoints scored on them are normalized against the same
 * picture the file holds.
 *
 * The only mutable state is the current [Session], under a lock; the use case and executor are created once.
 */
class LivePoseFrameTap(
    private val thermalSource: ThermalStateSource = PowerManagerThermalStateSource(),
    /** Seconds on a monotonic clock, `ProcessInfo.systemUptime`'s role. Injected for tests. */
    private val uptime: () -> TimeInterval = { System.nanoTime() / 1e9 },
) : ImageAnalysis.Analyzer {
    /** The analysis use case the camera session binds. Built on first use, so a JVM test never touches CameraX. */
    val output: ImageAnalysis by lazy {
        ImageAnalysis.Builder()
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            .setResolutionSelector(
                ResolutionSelector.Builder()
                    .setAspectRatioStrategy(AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY)
                    .setResolutionStrategy(
                        ResolutionStrategy(
                            ANALYSIS_SIZE,
                            ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER,
                        ),
                    )
                    .build(),
            )
            .build()
            .also { it.setAnalyzer(captureExecutor, this) }
    }

    internal enum class Phase {
        /** Record was tapped; the recorder has not confirmed it is writing yet. */
        armed,
        recording,
    }

    /**
     * One recording's capture-side state. Replaced wholesale on each [arm]; mutated in place under the tap's lock.
     * Public so tests can exercise [apply] without a camera.
     */
    class Session(
        val recording: LivePoseRecording,
        val preparer: PoseInputPreparer,
        val frameRate: Double,
        /**
         * Clockwise degrees from the analysis frame to the recorded file's orientation — passed to
         * `preparer.prepare` so every kept frame is uprighted before it is letterboxed into the model's input.
         */
        val rotationDegrees: Int,
        val gate: LivePoseFrameGate,
    ) {
        internal var phase = Phase.armed
        val anchor = LivePoseTimestampAnchor()
        val metrics = LivePoseMetrics()

        /** Uptime when the thermal state last entered `serious`; null while it is not there. */
        var seriousSince: TimeInterval? = null
            private set

        /** File-relative time of the last frame delivered while recording, for [LivePoseMetrics.lateFrameDrops]. */
        internal var lastDelivered: TimeInterval? = null

        fun apply(response: LivePoseThermalPolicy.Response, now: TimeInterval) {
            if (response == LivePoseThermalPolicy.Response.stopped) {
                metrics.stoppedForThermal = true
            }
            // A stop is terminal for this recording: `isComplete` already rejects any outcome after one, so a later
            // cool-down must not revive the gate and spend inference on discarded frames.
            gate.thermal = if (metrics.stoppedForThermal) LivePoseThermalPolicy.Response.stopped else response
            val since = seriousSince
            when {
                response == LivePoseThermalPolicy.Response.halved && since == null -> seriousSince = now
                response != LivePoseThermalPolicy.Response.halved && since != null -> {
                    metrics.secondsAtSerious += now - since
                    seriousSince = null
                }
            }
        }

        fun closeThermalAccounting(now: TimeInterval) {
            val since = seriousSince ?: return
            metrics.secondsAtSerious += now - since
            seriousSince = null
        }
    }

    /** What the callback needs once it has decided to keep a frame, copied out so the letterbox runs unlocked. */
    private class Admission(
        val recording: LivePoseRecording,
        val preparer: PoseInputPreparer,
        val frameIndex: Int,
        val timestamp: TimeInterval,
        val rotationDegrees: Int,
    )

    private val captureExecutor: ExecutorService by lazy {
        Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "com.hoiekim.turnip.livepose.capture").apply { priority = Thread.MAX_PRIORITY - 1 }
        }
    }
    private val lock = ReentrantLock()
    private var session: Session? = null

    /**
     * Record was tapped. Frames are counted from [recordingDidStart], not from here. [sampleRate] is the Settings
     * screen's granularity control (`TurnipSettings.analysisGranularity`) — it sets the gate's base interval to
     * `1 / sampleRate` so the live path samples at the same rate the user configured for the file path, rather than
     * always the shipped default.
     */
    fun arm(
        recording: LivePoseRecording,
        preparer: PoseInputPreparer,
        frameRate: Double,
        rotationDegrees: Int,
        sampleRate: Int = VideoFrameSampler.targetSamplesPerSecond,
    ) {
        val gate = LivePoseFrameGate(baseInterval = 1.0 / sampleRate.toDouble())
        val fresh = Session(
            recording = recording,
            preparer = preparer,
            frameRate = frameRate,
            rotationDegrees = rotationDegrees,
            gate = gate,
        )
        fresh.apply(LivePoseThermalPolicy.response(thermalSource.thermalState), uptime())
        lock.withLock { session = fresh }
        thermalSource.setListener { state -> thermalStateDidChange(state) }
    }

    /** The recorder confirmed it is writing; the next frame anchors the file timeline. */
    fun recordingDidStart() {
        lock.withLock { session?.phase = Phase.recording }
    }

    /**
     * The recorder finished. Hands the recording's consumer back so the caller can await its outcome; null when
     * nothing was armed.
     */
    fun endRecording(): LivePoseRecording? {
        val ended = takeSession() ?: return null
        ended.closeThermalAccounting(uptime())
        ended.recording.finish(ended.metrics)
        return ended.recording
    }

    /**
     * The recording is being abandoned (leaving the camera, session teardown): stop the consumer too, keeping what
     * was measured.
     */
    fun cancel() {
        val cancelled = takeSession() ?: return
        cancelled.closeThermalAccounting(uptime())
        cancelled.recording.cancel(cancelled.metrics)
    }

    private fun takeSession(): Session? {
        val taken = lock.withLock {
            val current = session
            session = null
            current
        }
        if (taken != null) thermalSource.setListener(null)
        return taken
    }

    private fun thermalStateDidChange(state: ThermalState) {
        val response = LivePoseThermalPolicy.response(state)
        val now = uptime()
        lock.withLock { session?.apply(response, now) }
    }

    override fun analyze(image: ImageProxy) {
        image.use {
            val presentationTime = image.imageInfo.timestamp / 1e9
            val admission = admit(presentationTime) ?: return
            val start = uptime()
            try {
                val input = admission.preparer.prepare(image.toBitmap(), admission.rotationDegrees)
                val elapsed = uptime() - start
                lock.withLock { session?.let { it.metrics.preprocess = it.metrics.preprocess.record(elapsed) } }
                admission.recording.channel.push(
                    LivePoseSample(frameIndex = admission.frameIndex, timestamp = admission.timestamp, input = input),
                )
            } catch (_: Exception) {
                lock.withLock { session?.let { it.metrics.preprocessFailures += 1 } }
            }
        }
    }

    /**
     * The per-frame decision, all under the lock: anchor the timestamp, count the frame (and the frames the camera
     * delivered that the analyzer was too busy to see), ask the gate. Returns what the letterbox needs when the frame
     * is kept.
     */
    private fun admit(presentationTime: TimeInterval): Admission? = lock.withLock {
        val current = session
        if (current == null || current.phase != Phase.recording) return@withLock null
        current.metrics.framesDelivered += 1
        val timestamp = current.anchor.fileRelative(presentationTime)
        current.metrics.lateFrameDrops += skippedFrames(current.lastDelivered, timestamp, current.frameRate)
        current.lastDelivered = timestamp
        current.metrics.recordingDuration = timestamp
        if (!current.gate.admits(timestamp)) return@withLock null
        Admission(
            recording = current.recording,
            preparer = current.preparer,
            frameIndex = Math.round(timestamp * current.frameRate).toInt(),
            timestamp = timestamp,
            rotationDegrees = current.rotationDegrees,
        )
    }

    companion object {
        /**
         * Near 720p: the model's input has a long side of 384, so more pixels only cost conversion time. 16:9, the
         * recording's aspect (sensor-oriented, as CameraX sizes are).
         */
        private val ANALYSIS_SIZE = Size(1280, 720)

        /**
         * How many frames the camera delivered between two the analyzer saw, from the gap between their timestamps:
         * CameraX drops frames for a busy analyzer without telling it, where iOS calls `didDrop` for each.
         */
        internal fun skippedFrames(previous: TimeInterval?, current: TimeInterval, frameRate: Double): Int {
            if (previous == null || !(frameRate > 0)) return 0
            return maxOf(0, ((current - previous) * frameRate).roundToInt() - 1)
        }
    }
}

/**
 * The device's thermal state and its changes, `ProcessInfo.thermalState` and its notification's counterpart: the
 * platform's [PowerManagerThermalStateSource] on the device, a fake in tests.
 */
interface ThermalStateSource {
    val thermalState: ThermalState

    /** Calls [listener] on each change until it is replaced or cleared with null. */
    fun setListener(listener: ((ThermalState) -> Unit)?)
}

/** `PowerManager.getCurrentThermalStatus` and `addThermalStatusListener` (API 29, the app's floor). */
class PowerManagerThermalStateSource(
    private val context: () -> Context = { AppEnvironment.appContext },
) : ThermalStateSource {
    private val powerManager: PowerManager? by lazy { context().getSystemService(PowerManager::class.java) }
    private val lock = ReentrantLock()
    private var registered: PowerManager.OnThermalStatusChangedListener? = null

    override val thermalState: ThermalState
        get() = ThermalState.fromThermalStatus(powerManager?.currentThermalStatus ?: PowerManager.THERMAL_STATUS_NONE)

    override fun setListener(listener: ((ThermalState) -> Unit)?) {
        val manager = powerManager ?: return
        lock.withLock {
            registered?.let { manager.removeThermalStatusListener(it) }
            registered = null
            if (listener != null) {
                val platformListener = PowerManager.OnThermalStatusChangedListener { status ->
                    listener(ThermalState.fromThermalStatus(status))
                }
                // Delivered on the main thread; the tap does its own locking.
                manager.addThermalStatusListener(platformListener)
                registered = platformListener
            }
        }
    }
}
