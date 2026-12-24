package com.hoiekim.turnip.camera

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.hoiekim.turnip.foundation.AppDirectories
import com.hoiekim.turnip.foundation.CGFloat
import com.hoiekim.turnip.foundation.CGSize
import com.hoiekim.turnip.foundation.uuidString
import com.hoiekim.turnip.livepose.LivePoseCoverage
import com.hoiekim.turnip.livepose.LivePoseFrameTap
import com.hoiekim.turnip.livepose.LivePoseKeypointRotation
import com.hoiekim.turnip.livepose.LivePoseLogger
import com.hoiekim.turnip.livepose.LivePoseRecording
import com.hoiekim.turnip.livepose.LivePoseSampleChannel
import com.hoiekim.turnip.pose.MultiPoseFrame
import com.hoiekim.turnip.pose.PoseEngine
import com.hoiekim.turnip.pose.PoseEngineLoader
import com.hoiekim.turnip.pose.PoseKeypoint
import com.hoiekim.turnip.pose.VideoFrameSampler
import com.hoiekim.turnip.processing.DetectedClips
import com.hoiekim.turnip.processing.PartialPoseFrames
import com.hoiekim.turnip.processing.ProcessingPipeline
import com.hoiekim.turnip.processing.skeletons
import com.hoiekim.turnip.settings.AnalysisMode
import com.hoiekim.turnip.settings.PersonMode
import com.hoiekim.turnip.settings.TurnipSettings
import com.hoiekim.turnip.settings.TurnipSettingsStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import java.util.UUID

/**
 * A lens choice exposed to the UI as an "0.5x / 1x / 2x"-style pill. [zoomFactor] is the camera zoom factor that
 * activates this physical lens; [label] is the display multiplier derived from it (see
 * [CameraCaptureViewModel.computeLensOptions]).
 */
data class LensOption(
    val label: String,
    val zoomFactor: CGFloat,
    val id: UUID = UUID.randomUUID(),
)

/**
 * One resolution+frame-rate combination pulled from the camera's formats, plus the [CaptureDeviceFormat] needed to
 * actually select it — the option list is built from whatever the connected camera reports rather than a fixed
 * guess, since availability differs per device and per lens. Equal by [id], as on iOS.
 */
class CameraFormatOption(
    val id: String,
    val format: CaptureDeviceFormat,
    val width: Int,
    val height: Int,
    val fps: Int,
) {
    override fun equals(other: Any?): Boolean = other is CameraFormatOption && other.id == id

    override fun hashCode(): Int = id.hashCode()
}

/** [CameraFormatOption]s grouped by resolution, for a two-level "resolution -> fps" menu. */
data class CameraFormatGroup(
    val id: String,
    val label: String,
    val options: List<CameraFormatOption>,
)

/**
 * Backs the camera-recording screen: permission, session lifecycle, recording, and the manual controls (lens/zoom,
 * front/rear flip, resolution/fps, torch, exposure bias). Everything that touches the camera itself goes through
 * [session] ([CameraXCaptureSession] on the device), whose blocking work runs off the caller, so a flip or a format
 * tap never stalls the UI. Main-thread state, read by Compose.
 *
 * Owned by the root for the whole launch, not by the camera screen: the configured session, the loaded pose model
 * and the lens, format and zoom the user picked outlive a close and reopen ([start] only resumes a configured
 * session), and a take still finishing when the camera closes is handed on by a model that is still there to hand
 * it. [close] is for what Swift's `deinit` does.
 */
class CameraCaptureViewModel(
    /**
     * Steps 4-6 over the take's live results, built for the sample rate the take was actually armed at (see
     * `armedSampleRate`). Detection itself reads no rate — its signal is a speed and its thresholds are durations —
     * so a take scored live and the same take analyzed from the file detect the same tricks. Injected so the camera
     * can be tested without a real `ProcessingPipeline`; the default is the same detection the Processing screen runs.
     */
    private val makeDetectClips: (Int) -> ClipDetection = { rate ->
        val pipeline = ProcessingPipeline(sampleRate = rate)
        val detection: ClipDetection = { frames, mode, size ->
            pipeline.detect(frames, mode, size, proposer = pipeline.loadProposer())
        }
        detection
    },
    /**
     * Reads the current settings snapshot at the point a setting takes effect (Record tap), rather than once at
     * init — a change made while the camera is already open is picked up by the next recording. Injected so tests can
     * drive both `AnalysisMode` cases without touching stored settings.
     */
    private val settingsProvider: () -> TurnipSettings = { TurnipSettingsStore.shared.current },
    /** The capture session; [CameraXCaptureSession] does nothing with the camera until [start] configures it. */
    val session: CameraCaptureSession = CameraXCaptureSession(),
    private val cameraAuthorization: CameraAuthorization = SystemCameraAuthorization,
    /**
     * Live pose inference alongside recording (docs/LIVE_POSE.md): an analysis use case on the session ahead of the
     * recorder, sampled while the recorder records. Thread-safe on its own.
     */
    val livePoseTap: LivePoseFrameTap = LivePoseFrameTap(),
    /**
     * The take's roll, written into the file (`RollTrack`): sampled between record start and the recorder's finish.
     * What the editor's Auto rotate levels an in-app take by.
     */
    val rollRecorder: RollTrackRecorder = RollTrackRecorder(),
    private val rollTrackWriter: RollTrackWriter = MediaMuxerRollTrackWriter,
    private val loadModel: suspend () -> PoseEngine = { PoseEngineLoader.load() },
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
) : RecordingDelegate, CameraSessionObserver {
    var authorization: CameraAccessState by mutableStateOf(CameraAccessState.NotDetermined)
        private set
    var isRecording: Boolean by mutableStateOf(false)
        private set

    /**
     * True from Stop until the take's live results have finished scoring — one inference in steady state — so the
     * record button cannot start a new take that would cancel them.
     */
    var isFinishingRecording: Boolean by mutableStateOf(false)
        private set
    var errorMessage: String? by mutableStateOf(null)

    /**
     * Receives each finished take. Called from here rather than observed on the screen: the hand-off happens after
     * Stop's drain wait, and the user can have closed the camera by then. A file that finished writing is always
     * handed on, whatever the screen is doing.
     */
    var onFinished: ((CameraRecording) -> Unit)? = null

    var hasCaptureDevice: Boolean by mutableStateOf(false)
        private set
    var lensOptions: List<LensOption> by mutableStateOf(emptyList())
        private set
    var zoomFactor: CGFloat by mutableStateOf(1.0)
        private set
    var isTorchAvailable: Boolean by mutableStateOf(false)
        private set
    var isTorchOn: Boolean by mutableStateOf(false)
        private set

    /**
     * Which way the camera in use faces. Not on iOS, whose preview layer reads the front camera's mirroring off the
     * session; CameraX's preview mirrors the front camera without saying so, and the camera screen's overlay has to
     * mirror the skeleton with it (`CameraPreviewView`).
     */
    var cameraPosition: CameraPosition by mutableStateOf(CameraPosition.back)
        private set

    /**
     * Why the session is interrupted right now (null when it isn't): the preview is frozen while this is set, and
     * the torch is physically off (see [stop]). Set when the camera is taken away, cleared when it comes back; the
     * screen renders it as a scrim.
     */
    var interruptionReason: CameraInterruptionReason? by mutableStateOf(null)
        private set
    // The JVM name keeps the private setter clear of the public `setExposureBias(_:)` action below.
    @set:JvmName("assignExposureBias")
    var exposureBias: Float by mutableStateOf(0f)
        private set
    var exposureBiasRange: ClosedFloatingPointRange<Float> by mutableStateOf(0f..0f)
        private set
    var availableFormats: List<CameraFormatOption> by mutableStateOf(emptyList())
        private set
    var currentFormatLabel: String by mutableStateOf("")
        private set

    /**
     * The poses scored most recently during the current recording, in capture-device coordinates (the unrotated
     * sensor picture, which the preview maps onto the screen for whatever rotation and mirroring it applies):
     * everyone found. Empty when not recording. See docs/LIVE_POSE.md.
     */
    var livePoseSkeletons: List<List<PoseKeypoint>> by mutableStateOf(emptyList())
        private set

    /** Feeds the preview's level indicator from the roll recorder's sensor updates. */
    val levelMonitor: CameraLevelMonitor by lazy { CameraLevelMonitor(rollRecorder) }

    /**
     * Whether the session-lifecycle observer is registered. Set once, when the session is first configured —
     * [start] can run again (resume path) without re-registering.
     */
    private var sessionObserversRegistered = false
    private var isConfigured = false
    private var videoDevice: CaptureDevice? = null

    /**
     * Live-pinch baseline: the zoom factor the camera was at when the current pinch gesture began, so each change (a
     * cumulative magnification since gesture start) multiplies against a fixed base rather than compounding.
     */
    private var pinchBaseZoomFactor: CGFloat? = null

    /**
     * Loaded once, when the camera first starts, and reused across recordings. Null until it loads, or if the bundled
     * model is missing; recordings made meanwhile skip live pose.
     */
    private var poseModel: PoseEngine? = null

    /**
     * The consumer of the last stopped recording while it finishes scoring what was queued. Leaving the camera
     * cancels it; a new take cannot start until it is done.
     */
    private var drainingLivePose: LivePoseRecording? = null

    /** The pixel size the current take's keypoints are normalized against, read at record start. */
    private var liveRenderedPixelSize: CGSize = CGSize.zero

    /**
     * The granularity [armLivePose] last armed the tap with, read again in [finishLivePose] so coverage is checked at
     * the rate the recording was sampled at even if the setting changed mid-recording.
     */
    private var armedSampleRate = VideoFrameSampler.targetSamplesPerSecond

    val formatGroups: List<CameraFormatGroup>
        get() {
            val grouped = availableFormats.groupBy { "${it.width}x${it.height}" }
            return grouped.keys
                .sortedByDescending { key -> grouped[key]?.firstOrNull()?.let { it.width.toLong() * it.height } ?: 0 }
                .mapNotNull { key ->
                    val options = grouped[key]?.sortedBy { it.fps } ?: return@mapNotNull null
                    val first = options.firstOrNull() ?: return@mapNotNull null
                    CameraFormatGroup(id = key, label = "${first.width} × ${first.height}", options = options)
                }
        }

    /**
     * The lens pill that matches the current zoom factor — the highest-activation lens at or below [zoomFactor] is
     * the one currently in effect.
     */
    val activeLensZoomFactor: CGFloat
        get() = lensOptions.filter { it.zoomFactor <= zoomFactor }.maxOfOrNull { it.zoomFactor }
            ?: lensOptions.firstOrNull()?.zoomFactor
            ?: 1.0

    /**
     * Requests camera + microphone access on first launch, then starts the session. Safe to call again — a second
     * call after a prompt just resumes the session.
     */
    suspend fun start() {
        val videoStatus = cameraAuthorization.authorizationStatus(CaptureMediaType.video)
        val audioStatus = cameraAuthorization.authorizationStatus(CaptureMediaType.audio)
        authorization = CameraAccessState(video = videoStatus, audio = audioStatus)
        if (authorization == CameraAccessState.NotDetermined) {
            val grantedVideo = cameraAuthorization.requestAccess(CaptureMediaType.video)
            val grantedAudio = cameraAuthorization.requestAccess(CaptureMediaType.audio)
            authorization = CameraAccessState(
                video = if (grantedVideo) CaptureAuthorizationStatus.authorized else CaptureAuthorizationStatus.denied,
                audio = if (grantedAudio) CaptureAuthorizationStatus.authorized else CaptureAuthorizationStatus.denied,
            )
        }
        if (authorization != CameraAccessState.Authorized) return
        if (isConfigured) {
            resumeRunningSession()
            return
        }
        isConfigured = true
        val device = configureSessionAndStart()
        videoDevice = device
        refreshDeviceCapabilities()
        loadPoseModel()
    }

    /**
     * Also clears [isTorchOn]: the torch physically turns off once the session stops running, so the published state
     * would otherwise claim it's still on.
     */
    fun stop() {
        if (session.isRunning) {
            session.stopRunning()
        }
        isTorchOn = false
        cancelLivePose()
        rollRecorder.stop()
    }

    /** What Swift's `deinit` does: stop listening to the session. The model outlives every screen, so rarely needed. */
    fun close() {
        session.setObserver(null)
        scope.cancel()
    }

    /**
     * Starts the roll track's sampling for the take about to record, with the picture geometry it maps gravity
     * through read now: the recorder's rotation and which camera is up, both of which a camera switch changes between
     * takes. Samples are only kept while the recorder says it is recording.
     */
    private fun armRollTrack() {
        val movieRotation = session.movieRotationDegrees ?: return
        val session = this.session
        rollRecorder.start(
            videoRotationDegrees = movieRotation,
            isFrontCamera = videoDevice?.position == CameraPosition.front,
            isRecording = { session.isRecording },
        )
    }

    fun toggleRecording() {
        if (isRecording) {
            session.stopRecording()
        } else {
            if (isFinishingRecording) return
            // Recording with no camera attached has nothing to record (on iOS it raises an uncatchable exception):
            // refuse instead. The record button is gated on the same readiness, and this is the backstop for any
            // other caller.
            if (!session.hasVideoConnection) return
            val file = AppDirectories.temporary.resolve("$recordingFilenamePrefix${UUID.randomUUID().uuidString}.mp4")
            // Offline mode never arms the tap: `endRecording()` then returns null, `onFinished` hands on
            // `detectedClips: null`, and the take lands on Processing's idle state exactly like a tapped gallery tile
            // (docs/UIUX.md § "Camera").
            if (settingsProvider().analysisMode == AnalysisMode.realTime) {
                armLivePose()
            }
            armRollTrack()
            session.startRecording(file, this)
            isRecording = true
        }
    }

    // region Lens / zoom

    fun selectLens(option: LensOption) {
        if (isRecording) return
        val device = videoDevice ?: return
        try {
            device.ramp(option.zoomFactor, rate = 8f)
            zoomFactor = option.zoomFactor
        } catch (error: Exception) {
            errorMessage = error.message
        }
    }

    /**
     * [magnification] is the pinch gesture's cumulative value since the gesture began (not a per-frame delta), so the
     * base zoom is captured once on first call and every subsequent call multiplies against that same base. Sets the
     * zoom directly rather than ramping, for immediate 1:1 pinch feedback.
     */
    fun pinchChanged(magnification: CGFloat) {
        val device = videoDevice ?: return
        val base = pinchBaseZoomFactor ?: device.videoZoomFactor
        pinchBaseZoomFactor = base
        val minZoom = device.minAvailableVideoZoomFactor
        val maxZoom = minOf(device.maxAvailableVideoZoomFactor, 10.0)
        val target = minOf(maxOf(base * magnification, minZoom), maxZoom)
        try {
            device.setVideoZoomFactor(target)
            zoomFactor = target
        } catch (error: Exception) {
            errorMessage = error.message
        }
    }

    fun pinchEnded() {
        pinchBaseZoomFactor = null
    }

    // endregion

    // region Torch

    fun toggleTorch() {
        applyTorch(!isTorchOn)
    }

    /**
     * Torch state lives on the camera device, not the session, so it doesn't carry over when [switchCamera] installs
     * a different device — callers re-apply the desired state explicitly after a swap.
     */
    private fun applyTorch(isOn: Boolean) {
        val device = videoDevice
        if (device == null || !device.hasTorch || !device.isTorchAvailable) {
            isTorchOn = false
            return
        }
        try {
            device.setTorchOn(isOn)
            isTorchOn = isOn
        } catch (error: Exception) {
            isTorchOn = false
            errorMessage = error.message
        }
    }

    // endregion

    // region Exposure

    fun setExposureBias(value: Float) {
        val device = videoDevice ?: return
        try {
            device.setExposureTargetBias(value)
            exposureBias = value
        } catch (error: Exception) {
            errorMessage = error.message
        }
    }

    /**
     * Exposure bias doesn't carry over meaningfully across a device swap (front/rear or a different physical lens),
     * so the newly installed device is put back to neutral on both the device and the published UI state, rather
     * than just the UI resetting while the hardware keeps whatever bias the old device was holding.
     */
    private fun resetExposureBias(device: CaptureDevice) {
        try {
            device.setExposureTargetBias(0f)
        } catch (error: Exception) {
            errorMessage = error.message
        }
        exposureBias = 0f
    }

    // endregion

    // region Resolution / frame rate

    /**
     * Sets the format and its frame rate together, then restores the zoom factor in effect just before the change
     * (clamped to the new format's range) rather than leaving whatever the change reset it to. The session re-checks
     * that nothing is recording, since this guard can go stale in the gap before it runs.
     */
    fun applyFormat(option: CameraFormatOption) {
        if (isRecording || videoDevice == null) return
        val fps = option.fps
        scope.launch {
            try {
                val restoredZoom = session.applyFormat(option) ?: return@launch
                currentFormatLabel = "${option.width}×${option.height} · ${fps}fps"
                zoomFactor = restoredZoom
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                errorMessage = error.message
            }
        }
    }

    // endregion

    // region Front / rear switch

    fun switchCamera() {
        if (isRecording) return
        val currentDevice = videoDevice ?: return
        val newPosition =
            if (currentDevice.position == CameraPosition.back) CameraPosition.front else CameraPosition.back
        val wasTorchOn = isTorchOn
        scope.launch {
            // Every newly installed device gets the same seeding the very first one got: the session seeds the
            // default format, and the zoom goes to the normal wide lens.
            val newDevice = session.switchDevice(newPosition) ?: return@launch
            seedDefaultZoom(newDevice)
            videoDevice = newDevice
            refreshDeviceCapabilities()
            applyTorch(wasTorchOn)
            resetExposureBias(newDevice)
        }
    }

    // endregion

    // region Session configuration

    private suspend fun resumeRunningSession() {
        if (!session.isRunning) {
            session.startRunning()
        }
    }

    /**
     * One-time session setup: the back camera with the microphone, the live-pose analysis, the recorder, then
     * start — the roll track needs no session wiring on Android ([RollTrackRecorder]). The zoom is seeded to the
     * normal wide lens.
     */
    private suspend fun configureSessionAndStart(): CaptureDevice? {
        val device = session.configureAndStart(livePoseTap)
        device?.let { seedDefaultZoom(it) }
        // Registered once the configuration has committed.
        registerSessionObservers()
        return device
    }

    // endregion

    // region Session lifecycle observers

    /** The session's runtime-error and interruption notifications. Registered once; removed in [close]. */
    private fun registerSessionObservers() {
        if (sessionObserversRegistered) return
        sessionObserversRegistered = true
        session.setObserver(this)
    }

    override fun sessionRuntimeErrorDidOccur(isMediaServicesReset: Boolean, message: String?) {
        scope.launch { handleSessionRuntimeError(isMediaServicesReset, message) }
    }

    override fun sessionWasInterrupted(reason: CameraInterruptionReason?) {
        scope.launch { handleSessionInterruption(reason) }
    }

    override fun sessionInterruptionEnded() {
        scope.launch { handleSessionInterruptionEnded() }
    }

    /**
     * A fatal camera error closes the camera; the recovery is to start it again if it was configured. Any other
     * runtime error has no recovery here, so it surfaces through the existing alert.
     */
    private fun handleSessionRuntimeError(isMediaServicesReset: Boolean, message: String?) {
        if (!isMediaServicesReset || !isConfigured) {
            errorMessage = message
            return
        }
        scope.launch { resumeRunningSession() }
    }

    /**
     * The camera was taken away (another app, a policy): the preview freezes on its last frame, and the torch is
     * physically off even though nothing called [stop], so the published flag clears with it rather than claiming
     * it's still on. The reason stays published until the interruption ends, for the screen's scrim. A recording in
     * progress is left to the recorder, which finalizes the file with an error.
     */
    private fun handleSessionInterruption(reason: CameraInterruptionReason?) {
        interruptionReason = reason
        isTorchOn = false
    }

    /**
     * The interruption ended: clear the scrim and re-read what the camera can do — the interruption may have changed
     * it (another app may hold the torch, a lens may have gone away).
     */
    private fun handleSessionInterruptionEnded() {
        interruptionReason = null
        refreshDeviceCapabilities()
    }

    private fun refreshDeviceCapabilities() {
        val device = videoDevice
        cameraPosition = device?.position ?: CameraPosition.back
        if (device == null) {
            hasCaptureDevice = false
            lensOptions = emptyList()
            zoomFactor = 1.0
            isTorchAvailable = false
            isTorchOn = false
            exposureBias = 0f
            exposureBiasRange = 0f..0f
            availableFormats = emptyList()
            currentFormatLabel = ""
            return
        }
        hasCaptureDevice = true
        lensOptions = computeLensOptions(device)
        zoomFactor = device.videoZoomFactor
        isTorchAvailable = device.hasTorch && device.isTorchAvailable
        exposureBias = 0f
        exposureBiasRange = device.minExposureTargetBias..device.maxExposureTargetBias
        availableFormats = computeFormatOptions(device)
        currentFormatLabel = label(device)
    }

    // endregion

    // region Recording delegate

    override fun didStartRecording(file: File) {
        livePoseTap.recordingDidStart()
        rollRecorder.recordingDidStart()
    }

    override fun didFinishRecording(file: File, error: RecordingError?) {
        rollRecorder.stop()
        val rollSamples = rollRecorder.takeSamples()
        scope.launch {
            isRecording = false
            livePoseSkeletons = emptyList()
            if (error != null) {
                // An interruption (backgrounding, another app taking the camera, the session stopping under the
                // recording) finalizes the file and still reports an error — but the file can be playable anyway.
                // When it is, fall through to the success path instead of reporting a failure and orphaning the
                // file. Otherwise delete the unusable file here: nothing else ever reclaims it.
                if (!error.isRecordingSuccessfullyFinished) {
                    file.delete()
                    errorMessage = error.message
                    livePoseTap.cancel()
                    return@launch
                }
            }
            isFinishingRecording = true
            val rollTrack = async(ioDispatcher) { rollTrackWriter.write(rollSamples, file) }
            val recording = finishLivePose(file)
            rollTrack.await()
            isFinishingRecording = false
            onFinished?.invoke(recording)
        }
    }

    // endregion

    // region Live pose

    /**
     * A missing model is a build problem, not something the user can act on, so it is logged and recording carries
     * on without live pose rather than raising the camera's alert.
     */
    private fun loadPoseModel() {
        if (poseModel != null) return
        scope.launch {
            try {
                poseModel = loadModel()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                LivePoseLogger.logModelLoadFailure(error)
            }
        }
    }

    /**
     * Record was tapped: give this recording its own consumer, wire its results to the overlay, and arm the tap.
     * Results reach the overlay in capture-device coordinates — the recording produces them in the recorded file's
     * orientation, and the recorder's own rotation undone is the sensor picture the preview maps from.
     */
    private fun armLivePose() {
        val poseModel = poseModel ?: return
        val device = videoDevice ?: return
        val dataRotation = session.dataRotationDegrees ?: return
        val movieRotation = session.movieRotationDegrees ?: return
        armedSampleRate = settingsProvider().analysisGranularity
        val rotation = LivePoseKeypointRotation.relativeDegrees(producer = dataRotation, consumer = movieRotation)
        val toDeviceSpace = LivePoseKeypointRotation.relativeDegrees(producer = movieRotation, consumer = 0)
        val sensor = device.activeFormat
        liveRenderedPixelSize = LivePoseCoverage.renderedPixelSize(
            sensorWidth = sensor?.width ?: 0,
            sensorHeight = sensor?.height ?: 0,
            movieRotationDegrees = movieRotation,
        )
        val recording = LivePoseRecording(
            inference = { input -> poseModel.runInference(input) },
            channel = LivePoseSampleChannel(),
            onResult = { result ->
                val skeletons = people.skeletons(result).map { LivePoseKeypointRotation.rotated(it, toDeviceSpace) }
                scope.launch {
                    if (!isRecording) return@launch
                    livePoseSkeletons = skeletons
                }
            },
        )
        livePoseTap.arm(
            recording = recording,
            preparer = poseModel.inputPreparer,
            frameRate = activeFrameRate(device) ?: 30.0,
            rotationDegrees = rotation,
            sampleRate = armedSampleRate,
        )
    }

    /**
     * The recorder finished. Waits for the consumer to score what is still queued — one inference in steady state —
     * logs the recording's metrics (where the acceptance gate in docs/LIVE_POSE.md is read from), and returns the
     * take with its clips, and the scored frames, when live inference covered the whole take. Anything short of that
     * sends the take through Processing: with the frames that were scored when there are any (the camera was left
     * mid-drain, coverage fell short, the model failed partway), so Processing analyzes only what they miss, and with
     * nothing when no live recording ran.
     */
    private suspend fun finishLivePose(file: File): CameraRecording {
        val recording = livePoseTap.endRecording() ?: return CameraRecording(fileURL = file, detectedClips = null)
        drainingLivePose = recording
        val outcome = recording.outcome()
        LivePoseLogger.log(outcome)
        if (drainingLivePose === recording) {
            drainingLivePose = null
        }
        // `armedSampleRate` is what the gate `LivePoseFrameTap.arm` builds was actually configured with — the same
        // granularity the file path samples at — so coverage is checked against the grid the recording actually ran,
        // not the shipped default.
        val interval = 1.0 / armedSampleRate.toDouble()
        if (!LivePoseCoverage.isComplete(outcome, interval)) {
            if (outcome.results.isEmpty) {
                outcome.results.discard()
                return CameraRecording(fileURL = file, detectedClips = null, partialPose = null)
            }
            val partial = PartialPoseFrames(
                store = outcome.results,
                interval = interval,
                renderedPixelSize = liveRenderedPixelSize,
            )
            return CameraRecording(fileURL = file, detectedClips = null, partialPose = partial, livePose = partial)
        }
        val detect = makeDetectClips(armedSampleRate)
        return try {
            val frames = withContext(ioDispatcher) { outcome.results.loadAll() }
            val clips = detect(frames, people, liveRenderedPixelSize)
            // The frames stay on disk until the take is in the gallery and the archive has a copy; the store deletes
            // its file once the recording is let go.
            val livePose = PartialPoseFrames(
                store = outcome.results,
                interval = interval,
                renderedPixelSize = liveRenderedPixelSize,
            )
            CameraRecording(fileURL = file, detectedClips = clips, livePose = livePose)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            // The file is still handed on with no clips and no partial, so Processing analyzes it from scratch; the
            // failure is logged, not shown — a store that cannot be read after a clean drain is a device I/O fault,
            // not a problem with the take.
            LivePoseLogger.logStoreLoadFailure(error)
            outcome.results.discard()
            CameraRecording(fileURL = file, detectedClips = null, partialPose = null)
        }
    }

    private fun cancelLivePose() {
        livePoseTap.cancel()
        drainingLivePose?.cancel(null)
        drainingLivePose = null
        livePoseSkeletons = emptyList()
    }

    // endregion

    /**
     * Steps 4-6 over a take's live frames: everyone found in them, the mode to cut clips for, and the pixel size the
     * keypoints are normalized against.
     */
    typealias ClipDetection = suspend (List<MultiPoseFrame>, PersonMode, CGSize) -> DetectedClips

    companion object {
        /**
         * Whose tricks a take is cut into clips for: everyone the pose model finds, each with clips of their own, as
         * on Processing. The camera offers no choice.
         */
        private val people = PersonMode.everyone

        /**
         * Candidate frame rates to probe each format against, rather than only reading off each range's maximum — a
         * format whose range is (say) 1...30 would otherwise never offer 24fps even though it's a perfectly valid
         * rate within that range.
         */
        private val candidateFrameRates = listOf(24, 25, 30, 50, 60, 120, 240)

        /**
         * Prefix for the file a recording writes to in the temporary directory, so the launch sweep
         * (`PhotoVideoResolver`) recognizes an orphaned take; mirrors
         * `PhotoVideoResolver.temporaryExportFilenamePrefix`.
         */
        const val recordingFilenamePrefix: String = "turnip-recording-"

        /**
         * A fresh multi-lens camera opens on its normal wide lens on Android already (zoom 1); this keeps iOS's
         * explicit seeding — to whatever factor [computeLensOptions] says activates the lens labelled "1x" — so a
         * device that opens elsewhere still lands on 1x rather than its widest lens.
         */
        private fun seedDefaultZoom(device: CaptureDevice) {
            val target = defaultZoomFactor(device)
            if (target == device.videoZoomFactor) return
            try {
                device.setVideoZoomFactor(target)
            } catch (_: Exception) {
            }
        }

        private fun defaultZoomFactor(device: CaptureDevice): CGFloat =
            computeLensOptions(device).firstOrNull { it.label == "1x" }?.zoomFactor ?: 1.0

        /**
         * Derives displayed lens multipliers ("0.5x/1x/2x") from the zoom factors at which each constituent lens of a
         * multi-lens camera takes over. The displayed "1x" always means the normal wide lens, whichever factor that
         * lens activates at — every other lens's label is its own activation factor divided by that baseline.
         */
        fun computeLensOptions(device: CaptureDevice): List<LensOption> {
            if (!device.isVirtualDevice) return listOf(LensOption(label = "1x", zoomFactor = 1.0))
            val constituents = device.constituentLenses
            if (constituents.isEmpty()) return listOf(LensOption(label = "1x", zoomFactor = 1.0))
            val rawFactors = constituents.map { it.activationZoomFactor }
            val wideIndex = constituents.indexOfFirst { it.isWideAngle }.takeIf { it >= 0 } ?: 0
            val baseline = rawFactors[wideIndex]
            return rawFactors.map { raw ->
                val multiplier = if (baseline > 0) raw / baseline else raw
                LensOption(label = formatMultiplier(multiplier), zoomFactor = raw)
            }
        }

        fun formatMultiplier(value: CGFloat): String {
            if (value % 1.0 == 0.0) {
                return "${value.toInt()}x"
            }
            return String.format(Locale.US, "%.1fx", value)
        }

        /**
         * Built from the camera's formats rather than a fixed list — cameras expose very different resolution/fps
         * combinations, so hardcoding "720p/1080p/4K x 24/30/60" would silently claim options the connected camera
         * doesn't actually support (or omit ones it does). Restricted to plain 16:9 video-range formats.
         */
        fun computeFormatOptions(device: CaptureDevice): List<CameraFormatOption> {
            val seenIDs = mutableSetOf<String>()
            val options = mutableListOf<CameraFormatOption>()
            for (format in device.formats) {
                if (!format.isVideoRange420) continue
                if (format.width <= 0 || format.height <= 0 || format.width * 9 != format.height * 16) continue
                for (fps in candidateFrameRates) {
                    val supported = format.videoSupportedFrameRateRanges.any { range ->
                        fps.toDouble() >= range.start - 0.01 && fps.toDouble() <= range.endInclusive + 0.01
                    }
                    if (!supported) continue
                    val id = "${format.width}x${format.height}@$fps"
                    if (!seenIDs.add(id)) continue
                    options.add(
                        CameraFormatOption(
                            id = id,
                            format = format,
                            width = format.width,
                            height = format.height,
                            fps = fps,
                        ),
                    )
                }
            }
            return options
        }

        /** Swift's `label(forActiveFormatOf:)`. */
        private fun label(device: CaptureDevice): String {
            val format = device.activeFormat ?: return ""
            val frameRate = activeFrameRate(device) ?: return "${format.width}×${format.height}"
            return "${format.width}×${format.height} · ${Math.round(frameRate)}fps"
        }

        /** The frame rate the camera is capturing at; null when it reports none. */
        private fun activeFrameRate(device: CaptureDevice): Double? = device.activeFrameRate
    }
}
