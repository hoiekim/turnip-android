package com.hoiekim.turnip.camera

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.util.Range
import androidx.camera.core.Camera
import androidx.camera.core.CameraInfo
import androidx.camera.core.CameraSelector
import androidx.camera.core.CameraState
import androidx.camera.core.DynamicRange
import androidx.camera.core.MirrorMode
import androidx.camera.core.Preview
import androidx.camera.core.UseCase
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.lifecycle.awaitInstance
import androidx.camera.video.FileOutputOptions
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.Recording
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import com.hoiekim.turnip.foundation.AppEnvironment
import com.hoiekim.turnip.livepose.LivePoseFrameTap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.abs
import kotlin.math.roundToInt

/** Which way a camera faces, `AVCaptureDevice.Position`. */
enum class CameraPosition {
    back,
    front,
}

/**
 * Why the camera stopped on its own, iOS's `AVCaptureSession.InterruptionReason`: the camera screen dims the frozen
 * preview and says why while one is set. [other] stands for a reason this build has no words for (Swift's
 * `@unknown default`).
 */
enum class CameraInterruptionReason {
    videoDeviceNotAvailableInBackground,
    audioDeviceInUseByAnotherClient,
    videoDeviceInUseByAnotherClient,
    videoDeviceNotAvailableWithMultipleForegroundApps,
    videoDeviceNotAvailableDueToSystemPressure,
    other,
}

/** One physical lens of a (possibly multi-lens) camera, `AVCaptureDevice.constituentDevices`' role. */
data class CaptureLens(
    /** The camera zoom factor at which this lens takes over. */
    val activationZoomFactor: Double,
    /** Whether this is the normal wide lens, the one the "1x" pill names. */
    val isWideAngle: Boolean,
)

/**
 * One recording format a camera offers, `AVCaptureDevice.Format`'s role: its pixel size (sensor-oriented, landscape)
 * and the frame rates it can run at.
 */
interface CaptureDeviceFormat {
    val width: Int
    val height: Int

    /** Whether frames are the plain 8-bit 4:2:0 video range iOS's menu keeps (no HDR or 10-bit variants). */
    val isVideoRange420: Boolean
    val videoSupportedFrameRateRanges: List<ClosedFloatingPointRange<Double>>
}

/**
 * The camera device the session is using, `AVCaptureDevice`'s role for the camera screen: what it can do and the
 * manual controls. Setters throw when the device refuses (iOS's `lockForConfiguration`).
 */
interface CaptureDevice {
    val position: CameraPosition

    /** A logical camera over more than one lens, whose zoom switches between them. */
    val isVirtualDevice: Boolean

    /** Its lenses, widest first. */
    val constituentLenses: List<CaptureLens>
    val videoZoomFactor: Double
    val minAvailableVideoZoomFactor: Double
    val maxAvailableVideoZoomFactor: Double

    fun setVideoZoomFactor(factor: Double)

    /** Moves the zoom to [factor] at [rate] (a doubling per second, iOS's `ramp(toVideoZoomFactor:withRate:)`). */
    fun ramp(factor: Double, rate: Float)

    val hasTorch: Boolean
    val isTorchAvailable: Boolean

    fun setTorchOn(isOn: Boolean)

    val minExposureTargetBias: Float
    val maxExposureTargetBias: Float

    fun setExposureTargetBias(bias: Float)

    val formats: List<CaptureDeviceFormat>
    val activeFormat: CaptureDeviceFormat?

    /** The frame rate the camera is capturing at, or null when it reports none. */
    val activeFrameRate: Double?
}

/** How a recording ended badly, the error iOS's movie output hands its delegate. */
class RecordingError(
    message: String,
    /**
     * iOS's `AVErrorRecordingSuccessfullyFinishedKey`: the recording was cut short (the camera closed under it, the
     * storage filled) but the file it finalized plays.
     */
    val isRecordingSuccessfullyFinished: Boolean,
) : Exception(message)

/** The recorder's two events, `AVCaptureFileOutputRecordingDelegate`. Called on the main thread. */
interface RecordingDelegate {
    fun didStartRecording(file: File)

    fun didFinishRecording(file: File, error: RecordingError?)
}

/** The session's runtime-error and interruption notifications. Called on the main thread. */
interface CameraSessionObserver {
    fun sessionRuntimeErrorDidOccur(isMediaServicesReset: Boolean, message: String?)

    fun sessionWasInterrupted(reason: CameraInterruptionReason?)

    fun sessionInterruptionEnded()
}

/**
 * The capture session behind the camera screen, iOS's `AVCaptureSession` with its movie output: CameraX on the
 * device ([CameraXCaptureSession]), a fake in tests. Configuration is kept across stop and start, as an
 * `AVCaptureSession`'s is.
 */
interface CameraCaptureSession {
    val isRunning: Boolean

    /**
     * One-time setup: the best back camera with the microphone, the live-pose analysis ahead of the recorder, a plain
     * 1080p30 format seeded; then starts running. Returns the camera, or null when there is none.
     */
    suspend fun configureAndStart(livePoseTap: LivePoseFrameTap): CaptureDevice?

    suspend fun startRunning()

    fun stopRunning()

    /**
     * Swaps to the best camera at [position], seeded with the default format; null when there is none or it could
     * not be installed (the current one stays), or while recording.
     */
    suspend fun switchDevice(position: CameraPosition): CaptureDevice?

    /**
     * Sets [option]'s format and frame rate, keeping the zoom in effect (clamped to what the format allows); returns
     * that zoom, or null while recording. Throws when the camera refuses the format.
     */
    suspend fun applyFormat(option: CameraFormatOption): Double?

    /** Whether the recorder is attached to a camera, iOS's `movieOutput.connection(with: .video) != nil`. */
    val hasVideoConnection: Boolean

    /** Whether the recorder is recording (from the start request until it finalizes). */
    val isRecording: Boolean

    fun startRecording(file: File, delegate: RecordingDelegate)

    fun stopRecording()

    /**
     * Clockwise degrees the recorder turns the picture by (written as the file's rotation), in iOS's
     * `videoRotationAngle` terms; null without a connection.
     */
    val movieRotationDegrees: Int?

    /** The same for the live-pose analysis frames, which arrive unrotated: 0 when attached, null otherwise. */
    val dataRotationDegrees: Int?

    fun setObserver(observer: CameraSessionObserver?)

    /** Where the preview draws (`PreviewView.surfaceProvider`), set by the camera preview. */
    var previewSurfaceProvider: Preview.SurfaceProvider?
}

/**
 * [CameraCaptureSession] over CameraX: a [Preview], the live-pose tap's `ImageAnalysis` and a
 * `VideoCapture<Recorder>` bound to a lifecycle of the session's own, which [startRunning] and [stopRunning] move
 * between resumed and created — CameraX opens and closes the camera with it and keeps the use cases bound, as
 * `startRunning`/`stopRunning` keep an `AVCaptureSession`'s configuration. CameraX is driven from the main thread.
 * Takes record to a file in app storage (never the gallery: a take is a draft until Save Clips).
 */
class CameraXCaptureSession(
    private val context: () -> Context = { AppEnvironment.appContext },
) : CameraCaptureSession {
    private val lifecycleOwner = SessionLifecycleOwner()
    private val mainScope by lazy { CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate) }
    private var provider: ProcessCameraProvider? = null
    private var tap: LivePoseFrameTap? = null
    /**
     * 16:9, as every recording format the camera screen offers is and as the live-pose analysis is: CameraX's preview
     * defaults to 4:3, which would show more of the scene than the take records, and the overlay drawn in analysis
     * coordinates would land off the athlete.
     */
    private val preview: Preview by lazy {
        Preview.Builder()
            .setResolutionSelector(
                ResolutionSelector.Builder()
                    .setAspectRatioStrategy(AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY)
                    .build(),
            )
            .build()
    }
    private var videoCapture: VideoCapture<Recorder>? = null
    private var camera: Camera? = null
    private var selector: CameraSelector? = null
    private var selectedFormat: CameraXFormat? = null
    private var selectedFrameRate = DEFAULT_FRAME_RATE
    private var recording: Recording? = null
    private var observer: CameraSessionObserver? = null
    private var isInterrupted = false
    private var needsRebind = false

    @Volatile
    override var isRecording: Boolean = false
        private set

    override val isRunning: Boolean
        get() = lifecycleOwner.isResumed

    override var previewSurfaceProvider: Preview.SurfaceProvider? = null
        set(value) {
            field = value
            mainScope.launch { preview.setSurfaceProvider(value) }
        }

    override val hasVideoConnection: Boolean
        get() = camera != null && videoCapture != null

    override val movieRotationDegrees: Int?
        get() {
            val camera = camera ?: return null
            val capture = videoCapture ?: return null
            return camera.cameraInfo.getSensorRotationDegrees(capture.targetRotation)
        }

    override val dataRotationDegrees: Int?
        get() = if (camera != null && tap != null) 0 else null

    override suspend fun configureAndStart(livePoseTap: LivePoseFrameTap): CaptureDevice? =
        withContext(Dispatchers.Main) {
            val provider = ProcessCameraProvider.awaitInstance(context())
            this@CameraXCaptureSession.provider = provider
            tap = livePoseTap
            val device = install(CameraPosition.back)
            lifecycleOwner.resume()
            device
        }

    override suspend fun startRunning() = withContext(Dispatchers.Main) {
        if (needsRebind) {
            needsRebind = false
            selector?.let { current -> rebind(current, selectedFormat, selectedFrameRate) }
        }
        lifecycleOwner.resume()
    }

    override fun stopRunning() {
        mainScope.launch { lifecycleOwner.stop() }
    }

    override suspend fun switchDevice(position: CameraPosition): CaptureDevice? = withContext(Dispatchers.Main) {
        if (isRecording) return@withContext null
        install(position)
    }

    override suspend fun applyFormat(option: CameraFormatOption): Double? = withContext(Dispatchers.Main) {
        if (isRecording) return@withContext null
        val current = selector ?: return@withContext null
        val format = option.format as? CameraXFormat ?: return@withContext null
        val previousZoom = camera?.cameraInfo?.zoomState?.value?.zoomRatio?.toDouble() ?: 1.0
        rebind(current, format, option.fps)
        val zoom = camera?.cameraInfo?.zoomState?.value
        val restored = if (zoom == null) {
            previousZoom
        } else {
            minOf(maxOf(previousZoom, zoom.minZoomRatio.toDouble()), zoom.maxZoomRatio.toDouble())
        }
        camera?.cameraControl?.setZoomRatio(restored.toFloat())
        restored
    }

    @SuppressLint("MissingPermission") // Audio is enabled only once RECORD_AUDIO is granted.
    override fun startRecording(file: File, delegate: RecordingDelegate) {
        val recorder = videoCapture?.output ?: return
        val context = context()
        var pending = recorder.prepareRecording(context, FileOutputOptions.Builder(file).build())
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        ) {
            pending = pending.withAudioEnabled()
        }
        isRecording = true
        recording = pending.start(ContextCompat.getMainExecutor(context)) { event ->
            when (event) {
                is VideoRecordEvent.Start -> delegate.didStartRecording(file)
                is VideoRecordEvent.Finalize -> {
                    isRecording = false
                    recording = null
                    delegate.didFinishRecording(file, recordingError(event))
                }
                else -> Unit
            }
        }
    }

    override fun stopRecording() {
        recording?.stop()
    }

    override fun setObserver(observer: CameraSessionObserver?) {
        this.observer = observer
    }

    /** Binds the best camera at [position] with the default format; the old camera stays when it can't. */
    private fun install(position: CameraPosition): CaptureDevice? {
        val provider = provider ?: return null
        val candidate = when (position) {
            CameraPosition.back -> CameraSelector.DEFAULT_BACK_CAMERA
            CameraPosition.front -> CameraSelector.DEFAULT_FRONT_CAMERA
        }
        val available = try {
            provider.hasCamera(candidate)
        } catch (_: Exception) {
            false
        }
        if (!available) return null
        val previous = selector
        return try {
            rebind(candidate, defaultFormat(candidate), DEFAULT_FRAME_RATE)
            camera?.let { CameraXDevice(it, position, formats(it.cameraInfo), selectedFormat, selectedFrameRate) }
        } catch (_: Exception) {
            if (previous != null) {
                runCatching { rebind(previous, selectedFormat, selectedFrameRate) }
            }
            null
        }
    }

    /**
     * (Re)binds the preview, the analysis and a recorder for [format] at [frameRate] to [cameraSelector]. The
     * analysis goes in ahead of the recorder, as the data output goes in ahead of the movie output on iOS. The saved
     * file is never mirrored, whichever camera shot it, so clips read the right way round; the preview mirrors the
     * front camera on its own.
     */
    private fun rebind(cameraSelector: CameraSelector, format: CameraXFormat?, frameRate: Int) {
        val provider = provider ?: return
        val qualitySelector = format?.let { QualitySelector.from(it.quality) } ?: Recorder.DEFAULT_QUALITY_SELECTOR
        val capture = VideoCapture.Builder(Recorder.Builder().setQualitySelector(qualitySelector).build())
            .setMirrorMode(MirrorMode.MIRROR_MODE_OFF)
            .setTargetFrameRate(Range(frameRate, frameRate))
            .build()
        val useCases = listOfNotNull<UseCase>(preview, tap?.output, capture)
        provider.unbindAll()
        val bound = provider.bindToLifecycle(lifecycleOwner, cameraSelector, *useCases.toTypedArray())
        camera = bound
        videoCapture = capture
        selector = cameraSelector
        selectedFormat = format
        selectedFrameRate = frameRate
        bound.cameraInfo.cameraState.removeObservers(lifecycleOwner)
        bound.cameraInfo.cameraState.observe(lifecycleOwner) { state -> cameraStateDidChange(state) }
    }

    /** 1920×1080 at 30 when the camera offers it, so the first take after launch has a predictable shape. */
    private fun defaultFormat(cameraSelector: CameraSelector): CameraXFormat? {
        val info = try {
            provider?.getCameraInfo(cameraSelector)
        } catch (_: IllegalArgumentException) {
            null
        } ?: return null
        return formats(info).firstOrNull { format ->
            format.width == 1920 && format.height == 1080 &&
                format.videoSupportedFrameRateRanges.any { it.start <= DEFAULT_FRAME_RATE && it.endInclusive >= 30 }
        }
    }

    /** The recorder's SDR qualities, each with its size and the camera's frame-rate ranges. */
    private fun formats(info: CameraInfo): List<CameraXFormat> {
        val capabilities = Recorder.getVideoCapabilities(info)
        val ranges = info.supportedFrameRateRanges.map { it.lower.toDouble()..it.upper.toDouble() }
        return capabilities.getSupportedQualities(DynamicRange.SDR).mapNotNull { quality ->
            // The public lookup, which answers for SDR, the range asked for here.
            val size = QualitySelector.getResolution(info, quality) ?: return@mapNotNull null
            CameraXFormat(quality, maxOf(size.width, size.height), minOf(size.width, size.height), ranges)
        }
    }

    /**
     * CameraX's camera state in iOS's session terms: another app holding the camera, or a policy or Do Not Disturb
     * keeping it closed, is an interruption; a fatal camera error is the media-services reset whose recovery is to
     * start again; a camera removed or a stream it can't configure is a runtime error with no recovery. CameraX
     * retries a recoverable error on its own.
     */
    private fun cameraStateDidChange(state: CameraState) {
        val error = state.error
        val observer = observer
        when (error?.code) {
            CameraState.ERROR_CAMERA_IN_USE, CameraState.ERROR_MAX_CAMERAS_IN_USE -> {
                isInterrupted = true
                observer?.sessionWasInterrupted(CameraInterruptionReason.videoDeviceInUseByAnotherClient)
            }
            CameraState.ERROR_CAMERA_DISABLED, CameraState.ERROR_DO_NOT_DISTURB_MODE_ENABLED -> {
                isInterrupted = true
                observer?.sessionWasInterrupted(CameraInterruptionReason.other)
            }
            CameraState.ERROR_CAMERA_FATAL_ERROR -> {
                needsRebind = true
                observer?.sessionRuntimeErrorDidOccur(isMediaServicesReset = true, message = null)
            }
            CameraState.ERROR_CAMERA_REMOVED ->
                observer?.sessionRuntimeErrorDidOccur(false, "The camera was disconnected.")
            CameraState.ERROR_STREAM_CONFIG ->
                observer?.sessionRuntimeErrorDidOccur(false, "The camera couldn't be set up for this format.")
            else -> if (state.type == CameraState.Type.OPEN && isInterrupted) {
                isInterrupted = false
                observer?.sessionInterruptionEnded()
            }
        }
    }

    private fun recordingError(event: VideoRecordEvent.Finalize): RecordingError? {
        if (!event.hasError()) return null
        val playable = when (event.error) {
            VideoRecordEvent.Finalize.ERROR_FILE_SIZE_LIMIT_REACHED,
            VideoRecordEvent.Finalize.ERROR_DURATION_LIMIT_REACHED,
            VideoRecordEvent.Finalize.ERROR_INSUFFICIENT_STORAGE,
            VideoRecordEvent.Finalize.ERROR_SOURCE_INACTIVE,
            VideoRecordEvent.Finalize.ERROR_RECORDING_GARBAGE_COLLECTED,
            -> true
            else -> false
        }
        val message = when (event.error) {
            VideoRecordEvent.Finalize.ERROR_INSUFFICIENT_STORAGE -> "There isn't enough storage to keep recording."
            VideoRecordEvent.Finalize.ERROR_NO_VALID_DATA -> "The recording stopped before anything was recorded."
            VideoRecordEvent.Finalize.ERROR_ENCODING_FAILED -> "The video couldn't be encoded."
            else -> event.cause?.message ?: "The recording stopped unexpectedly."
        }
        return RecordingError(message, isRecordingSuccessfullyFinished = playable)
    }

    private companion object {
        const val DEFAULT_FRAME_RATE = 30
    }
}

/** A CameraX recording quality as a [CaptureDeviceFormat]. */
private data class CameraXFormat(
    val quality: Quality,
    override val width: Int,
    override val height: Int,
    override val videoSupportedFrameRateRanges: List<ClosedFloatingPointRange<Double>>,
) : CaptureDeviceFormat {
    override val isVideoRange420: Boolean get() = true
}

/** A bound CameraX camera as a [CaptureDevice]. */
private class CameraXDevice(
    private val camera: Camera,
    override val position: CameraPosition,
    override val formats: List<CaptureDeviceFormat>,
    override val activeFormat: CaptureDeviceFormat?,
    frameRate: Int,
) : CaptureDevice {
    private val info: CameraInfo get() = camera.cameraInfo

    /**
     * Each physical lens's intrinsic zoom ratio, relative to the default (wide) lens, widest first. A camera that can't
     * say reports 1, the wide lens's own ratio, so lenses that don't know collapse into the one wide lens.
     */
    private val lensRatios: List<Double> by lazy {
        val zoom = info.zoomState.value
        info.physicalCameraInfos
            .map { it.intrinsicZoomRatio.toDouble() }
            .filter { it > 0 }
            .filter { zoom == null || (it >= zoom.minZoomRatio - EPSILON && it <= zoom.maxZoomRatio + EPSILON) }
            .distinctBy { (it * 100).roundToInt() }
            .sorted()
    }

    override val isVirtualDevice: Boolean get() = lensRatios.size > 1

    override val constituentLenses: List<CaptureLens>
        get() {
            val wide = lensRatios.minByOrNull { abs(it - 1.0) }
            return lensRatios.map { CaptureLens(activationZoomFactor = it, isWideAngle = it == wide) }
        }

    override val videoZoomFactor: Double get() = info.zoomState.value?.zoomRatio?.toDouble() ?: 1.0
    override val minAvailableVideoZoomFactor: Double get() = info.zoomState.value?.minZoomRatio?.toDouble() ?: 1.0
    override val maxAvailableVideoZoomFactor: Double get() = info.zoomState.value?.maxZoomRatio?.toDouble() ?: 1.0

    override fun setVideoZoomFactor(factor: Double) {
        camera.cameraControl.setZoomRatio(factor.toFloat())
    }

    override fun ramp(factor: Double, rate: Float) {
        camera.cameraControl.setZoomRatio(factor.toFloat())
    }

    override val hasTorch: Boolean get() = info.hasFlashUnit()
    override val isTorchAvailable: Boolean get() = info.hasFlashUnit()

    override fun setTorchOn(isOn: Boolean) {
        camera.cameraControl.enableTorch(isOn)
    }

    private val exposureStep: Float
        get() = info.exposureState.exposureCompensationStep.toFloat()

    override val minExposureTargetBias: Float
        get() = if (info.exposureState.isExposureCompensationSupported) {
            info.exposureState.exposureCompensationRange.lower * exposureStep
        } else {
            0f
        }

    override val maxExposureTargetBias: Float
        get() = if (info.exposureState.isExposureCompensationSupported) {
            info.exposureState.exposureCompensationRange.upper * exposureStep
        } else {
            0f
        }

    override fun setExposureTargetBias(bias: Float) {
        val state = info.exposureState
        if (!state.isExposureCompensationSupported || exposureStep <= 0f) return
        val index = (bias / exposureStep).roundToInt()
            .coerceIn(state.exposureCompensationRange.lower, state.exposureCompensationRange.upper)
        camera.cameraControl.setExposureCompensationIndex(index)
    }

    override val activeFrameRate: Double? = frameRate.toDouble().takeIf { it > 0 }

    private companion object {
        const val EPSILON = 0.01
    }
}

/**
 * The lifecycle the session binds CameraX to, moved by the session alone: resumed while running, created while
 * stopped. Created on the main thread, as a `LifecycleRegistry` must be driven.
 */
private class SessionLifecycleOwner : LifecycleOwner {
    /** Made on first use, which is on the main thread (binding, resuming, stopping). */
    private val registry: LifecycleRegistry by lazy {
        LifecycleRegistry(this).apply { currentState = Lifecycle.State.CREATED }
    }

    override val lifecycle: Lifecycle get() = registry

    /** Readable from any thread, unlike the registry. */
    @Volatile
    var isResumed: Boolean = false
        private set

    fun resume() {
        registry.currentState = Lifecycle.State.RESUMED
        isResumed = true
    }

    fun stop() {
        registry.currentState = Lifecycle.State.CREATED
        isResumed = false
    }
}
