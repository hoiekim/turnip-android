package com.hoiekim.turnip.camera

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import com.hoiekim.turnip.foundation.AppEnvironment
import com.hoiekim.turnip.foundation.TimeInterval
import com.hoiekim.turnip.foundation.TurnipLog
import com.hoiekim.turnip.media.RollTrack
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Gravity in the device frame, in g, as iOS's `CMDeviceMotion.gravity` reads it: x to the right of the portrait
 * screen, y toward the top of the phone, z out of the screen; an upright phone reads (0, −1, 0). Android's gravity
 * sensor reports the opposite sign in m/s² ([SensorManagerGravitySensor] converts).
 */
data class GravitySample(val x: Double, val y: Double, val z: Double)

/** One roll sample of a take: the horizon's tilt ([RollTrack.tilt]) at a time on the recorded file's timeline. */
data class RollTrackSample(val time: TimeInterval, val tilt: Double)

/**
 * Writes the phone's roll into a recording as it is made (`RollTrack`): one tilt sample per gravity reading while the
 * recorder records. Gravity comes from the gravity sensor (the accelerometer, low-passed, where there is none), which
 * needs no permission, and nothing leaves the device: the samples go into the user's own video file and nowhere else
 * (`docs/PRIVACY.md`).
 *
 * iOS hands each sample to an `AVCaptureMetadataInput` on the capture session, which the movie output writes as a
 * timed metadata track. CameraX's recorder takes no such input, so here the take's samples are stamped on the
 * file's timeline — against [recordingDidStart], when the recorder confirmed it is writing — and, once the recorder
 * has finalized the file, [RollTrackWriter] adds them to it as an MP4 timed metadata track ([takeSamples]).
 *
 * A reference type with its own lock: the sensor thread delivers samples while the capture view model starts and
 * stops it from the main thread. Without a gravity sensor, [start] is a no-op and the take records no roll.
 *
 * The same updates feed the camera's level indicator ([observeGravity], [CameraLevelMonitor]), which shows whenever
 * the preview does, so they run while either a take or an observer wants them: one sensor listener for the app.
 */
class RollTrackRecorder(
    private val sensor: GravitySensor = SensorManagerGravitySensor(),
    /** Nanoseconds on the clock [recordingDidStart] and the samples are stamped with. Injected for tests. */
    private val clockNanos: () -> Long = { SystemClock.elapsedRealtimeNanos() },
) {
    /** The picture geometry a take was started with, for the sensor callback. */
    private class Geometry(val videoRotationDegrees: Int, val isFrontCamera: Boolean)

    private val lock = ReentrantLock()
    private var geometry: Geometry? = null

    /** When the recorder confirmed it is writing, on [clockNanos]: time zero of the file. Null until it has. */
    private var startNanos: Long? = null

    /**
     * The end of the last sample kept this take, so the next one starts after it: iOS's input rejects a group that
     * starts before the previous one ends, and a metadata track's samples must not overlap either.
     */
    private var lastEnd: TimeInterval? = null
    private var samples: MutableList<RollTrackSample> = mutableListOf()

    /** Whether the recorder is recording, for the take being sampled; null between takes. */
    private var isRecording: (() -> Boolean)? = null

    /** Who else is handed every gravity sample, take or no take. */
    private var gravityObserver: ((GravitySample) -> Unit)? = null

    /**
     * Whether the sensor updates are running. Only [updateSampling] changes it, under the lock it holds while it
     * starts or stops them.
     */
    private var isSampling = false

    /**
     * Starts sampling for a take. [videoRotationDegrees] is the recorder's rotation and [isFrontCamera] which camera
     * is recording, both read as the take starts: they decide how a gravity reading maps into the recorded picture
     * ([RollTrack.tilt]). [isRecording] is read on every sample, so a sample that arrives after the recorder has
     * stopped — or before it has started — is dropped rather than kept for nothing.
     */
    fun start(videoRotationDegrees: Int, isFrontCamera: Boolean, isRecording: () -> Boolean) {
        if (!sensor.isAvailable) return
        lock.withLock {
            geometry = Geometry(videoRotationDegrees, isFrontCamera)
            this.isRecording = isRecording
            startNanos = null
            lastEnd = null
            samples = mutableListOf()
        }
        updateSampling()
    }

    /** The recorder confirmed it is writing: the file's timeline starts now. */
    fun recordingDidStart() {
        lock.withLock {
            if (geometry != null) startNanos = clockNanos()
        }
    }

    fun stop() {
        lock.withLock {
            geometry = null
            isRecording = null
        }
        updateSampling()
    }

    /**
     * The samples of the take that just ended, on its file's timeline, handed over once: the caller writes them into
     * the finalized file ([RollTrackWriter]).
     */
    fun takeSamples(): List<RollTrackSample> = lock.withLock {
        val taken = samples
        samples = mutableListOf()
        taken
    }

    /**
     * Hands every gravity sample to [observer], on the sensor thread, until it is replaced or cleared with null: with
     * a take or without one.
     */
    fun observeGravity(observer: ((GravitySample) -> Unit)?) {
        if (!sensor.isAvailable) return
        lock.withLock { gravityObserver = observer }
        updateSampling()
    }

    /**
     * Runs the sensor updates while a take or an observer wants them, and stops them when neither does. The lock is
     * held across the start or stop itself: a take ends on the recorder's event thread while the level's observer
     * comes and goes on the main thread, and a stop decided before a start but run after it would leave the updates
     * off with [isSampling] saying on, which nothing afterwards would correct. The sensor handler takes the lock too,
     * but on the sensor thread, never inside the start call.
     */
    private fun updateSampling() {
        lock.withLock {
            val isWanted = geometry != null || gravityObserver != null
            if (isWanted == isSampling) return
            isSampling = isWanted
            if (!isWanted) {
                sensor.stop()
                return
            }
            sensor.start(RollTrack.sampleInterval) { gravity -> deliver(gravity) }
        }
    }

    private fun deliver(gravity: GravitySample) {
        val (observer, isRecording) = lock.withLock { gravityObserver to isRecording }
        observer?.invoke(gravity)
        if (isRecording?.invoke() == true) {
            append(gravity)
        }
    }

    /**
     * One gravity sample, stamped with the clock at delivery — the few milliseconds of sensor latency are nothing
     * next to the window the editor averages over — and pushed later only as far as the previous sample's end.
     */
    private fun append(gravity: GravitySample) {
        val now = clockNanos()
        lock.withLock {
            val geometry = geometry ?: return
            val startNanos = startNanos ?: return
            val tilt = RollTrack.tilt(
                gravityX = gravity.x,
                gravityY = gravity.y,
                videoRotationDegrees = geometry.videoRotationDegrees,
                isFrontCamera = geometry.isFrontCamera,
            ) ?: return
            var start = (now - startNanos) / 1e9
            if (start < 0) return
            val previousEnd = lastEnd
            if (previousEnd != null && start < previousEnd) {
                start = previousEnd
            }
            samples.add(RollTrackSample(time = start, tilt = tilt))
            lastEnd = start + SAMPLE_DURATION
        }
    }

    private companion object {
        /**
         * Each sample's duration as kept, iOS's `RollTrack.sampleDuration` (1/60 s): shorter than the interval so the
         * next sample's start never has to be pushed past its real time when sensor updates arrive late or bunched.
         * In the file a sample stays in force until the next one starts regardless.
         */
        const val SAMPLE_DURATION: TimeInterval = 1.0 / 60
    }
}

/**
 * The device's gravity readings, `CMMotionManager`'s device-motion updates: the sensor on a device, a fake in tests.
 */
interface GravitySensor {
    /** Whether the device has a sensor to read gravity from (`isDeviceMotionAvailable`). */
    val isAvailable: Boolean

    /** Starts delivering readings about every [interval] seconds, on a thread of the sensor's own. */
    fun start(interval: TimeInterval, handler: (GravitySample) -> Unit)

    fun stop()
}

/**
 * Gravity from `SensorManager`: `TYPE_GRAVITY`, the platform's own fusion, or the accelerometer low-passed where a
 * device has no gravity sensor. Readings are converted to iOS's terms ([GravitySample]): Android reports the
 * reaction to gravity in m/s² (an upright phone reads +9.8 on y), iOS gravity itself in g (−1 on y).
 */
class SensorManagerGravitySensor(
    private val context: () -> Context = { AppEnvironment.appContext },
) : GravitySensor {
    private val sensorManager: SensorManager? by lazy { context().getSystemService(SensorManager::class.java) }
    private val gravitySensor: Sensor? by lazy { sensorManager?.getDefaultSensor(Sensor.TYPE_GRAVITY) }
    private val accelerometer: Sensor? by lazy { sensorManager?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) }
    private var thread: HandlerThread? = null
    private var listener: SensorEventListener? = null

    override val isAvailable: Boolean
        get() = gravitySensor != null || accelerometer != null

    override fun start(interval: TimeInterval, handler: (GravitySample) -> Unit) {
        val manager = sensorManager ?: return
        val isGravity = gravitySensor != null
        val sensor = gravitySensor ?: accelerometer ?: return
        stop()
        val sensorThread = HandlerThread("com.hoiekim.turnip.camera.roll").apply { start() }
        val filtered = DoubleArray(3)
        var primed = false
        val sensorListener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) {
                val reading = DoubleArray(3) { event.values[it].toDouble() }
                if (!isGravity) {
                    // The accelerometer carries the phone's own movement too; a low-pass keeps the slow gravity part.
                    if (!primed) {
                        reading.copyInto(filtered)
                        primed = true
                    } else {
                        for (axis in 0..2) {
                            filtered[axis] = LOW_PASS * filtered[axis] + (1 - LOW_PASS) * reading[axis]
                        }
                    }
                    filtered.copyInto(reading)
                }
                handler(
                    GravitySample(
                        x = -reading[0] / SensorManager.STANDARD_GRAVITY,
                        y = -reading[1] / SensorManager.STANDARD_GRAVITY,
                        z = -reading[2] / SensorManager.STANDARD_GRAVITY,
                    ),
                )
            }

            override fun onAccuracyChanged(sensor: Sensor, accuracy: Int) = Unit
        }
        manager.registerListener(
            sensorListener,
            sensor,
            (interval * 1_000_000).toInt(),
            Handler(sensorThread.looper),
        )
        thread = sensorThread
        listener = sensorListener
    }

    override fun stop() {
        listener?.let { sensorManager?.unregisterListener(it) }
        listener = null
        thread?.quitSafely()
        thread = null
    }

    private companion object {
        /** The accelerometer fallback's filter weight on the previous estimate (Android's own sample uses 0.8). */
        const val LOW_PASS = 0.8
    }
}

/** Adds a take's roll samples to its finalized file: [MediaMuxerRollTrackWriter] on the device, a fake in tests. */
fun interface RollTrackWriter {
    /** Adds [samples] to [file] as its roll track. Best-effort: on any failure [file] is left as it was. */
    fun write(samples: List<RollTrackSample>, file: File)
}

/**
 * Remuxes the recorder's MP4 with one more track, the roll: an MP4 timed metadata track (`MediaMuxer`'s
 * `application/` tracks, a `mett` sample entry) whose MIME type is [MIME_TYPE] and whose samples are each one
 * big-endian IEEE 754 double, the tilt, at its time on the file's timeline — the Float64 iOS writes under
 * [RollTrack.identifier]. The video and audio samples are copied as they are, not re-encoded, so the cost is one
 * file copy. The editor's Auto rotate reads the track back (`RollTrack.tilts`).
 */
object MediaMuxerRollTrackWriter : RollTrackWriter {
    /** The roll track's MIME type: what `RollTrack`'s reader matches on Android, where iOS matches the identifier. */
    const val MIME_TYPE: String = "application/com.hoiekim.turnip.roll"

    /** Room for the largest compressed frame a 4K take holds. */
    private const val SAMPLE_BUFFER_BYTES = 8 * 1024 * 1024

    private val logger = TurnipLog("Camera")

    override fun write(samples: List<RollTrackSample>, file: File) {
        if (samples.isEmpty()) return
        val remuxed = File(file.parentFile, file.name + ".roll")
        try {
            remux(file, remuxed, samples)
            if (!remuxed.renameTo(file)) {
                remuxed.delete()
                logger.error("Couldn't replace the take with its roll-track copy")
            }
        } catch (error: Exception) {
            remuxed.delete()
            logger.error("Couldn't write the roll track", error)
        }
    }

    private fun remux(source: File, destination: File, samples: List<RollTrackSample>) {
        val extractor = MediaExtractor()
        var muxer: MediaMuxer? = null
        try {
            extractor.setDataSource(source.path)
            val output = MediaMuxer(destination.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            muxer = output
            val trackMap = IntArray(extractor.trackCount)
            var rotation = 0
            for (index in 0 until extractor.trackCount) {
                val format = extractor.getTrackFormat(index)
                if (format.containsKey(MediaFormat.KEY_ROTATION)) rotation = format.getInteger(MediaFormat.KEY_ROTATION)
                trackMap[index] = output.addTrack(format)
                extractor.selectTrack(index)
            }
            output.setOrientationHint(rotation)
            val rollTrack = output.addTrack(MediaFormat().apply { setString(MediaFormat.KEY_MIME, MIME_TYPE) })
            output.start()

            val buffer = ByteBuffer.allocateDirect(SAMPLE_BUFFER_BYTES)
            val info = MediaCodec.BufferInfo()
            val rollBuffer = ByteBuffer.allocateDirect(Double.SIZE_BYTES).order(ByteOrder.BIG_ENDIAN)
            var nextRoll = 0
            fun writeRoll(upToMicros: Long) {
                while (nextRoll < samples.size) {
                    val sample = samples[nextRoll]
                    val micros = Math.round(sample.time * 1_000_000)
                    if (micros > upToMicros) return
                    rollBuffer.clear()
                    rollBuffer.putDouble(sample.tilt)
                    rollBuffer.flip()
                    info.set(0, Double.SIZE_BYTES, micros, 0)
                    output.writeSampleData(rollTrack, rollBuffer, info)
                    nextRoll += 1
                }
            }
            // Interleaved by time, so the muxer never holds one track back waiting on another.
            while (true) {
                buffer.clear()
                val size = extractor.readSampleData(buffer, 0)
                if (size < 0) break
                val time = extractor.sampleTime
                writeRoll(time)
                val flags = if (extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0) {
                    MediaCodec.BUFFER_FLAG_KEY_FRAME
                } else {
                    0
                }
                info.set(0, size, time, flags)
                output.writeSampleData(trackMap[extractor.sampleTrackIndex], buffer, info)
                extractor.advance()
            }
            writeRoll(Long.MAX_VALUE)
            output.stop()
        } finally {
            muxer?.release()
            extractor.release()
        }
    }
}
