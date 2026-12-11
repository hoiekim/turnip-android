package com.hoiekim.turnip.clipeditor

import android.provider.Settings
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.hoiekim.turnip.designsystem.AccessibilityAnnouncing
import com.hoiekim.turnip.designsystem.postAccessibilityAnnouncement
import com.hoiekim.turnip.foundation.AppEnvironment
import com.hoiekim.turnip.foundation.CGAffineTransform
import com.hoiekim.turnip.foundation.CGFloat
import com.hoiekim.turnip.foundation.CGPoint
import com.hoiekim.turnip.foundation.CGRect
import com.hoiekim.turnip.foundation.CGSize
import com.hoiekim.turnip.foundation.TimeInterval
import com.hoiekim.turnip.media.VideoFrameTimes
import com.hoiekim.turnip.media.VideoTrackGeometry
import com.hoiekim.turnip.media.mayAutoplayVideoLoops
import com.hoiekim.turnip.pose.PoseFrameResult
import com.hoiekim.turnip.trickdetection.ClipDurationFormatter
import com.hoiekim.turnip.trickdetection.CropMargin
import com.hoiekim.turnip.trickdetection.CropPathCalculator
import com.hoiekim.turnip.trickdetection.CropRectCalculator
import com.hoiekim.turnip.trickdetection.NormalizedRect
import com.hoiekim.turnip.trickdetection.TrickWindow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.withSign
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * How far one press of the editor's crop accessibility actions moves the framing. A gesture supplies a continuous
 * delta; an action has to choose a step. These are coarse enough to reach a corner in a few presses and fine enough
 * to settle on a framing.
 */
object CropAdjustmentStep {
    const val zoomFactor: CGFloat = 1.25
    const val rotationRadians: Double = PI / 36

    /**
     * A twentieth of the video's own width or height, so a press moves the same fraction of the picture whatever
     * size the preview is drawn at.
     */
    const val offsetFraction: CGFloat = 0.05

    /** How far one Make crop wider or Make crop taller stretches the marker's side. */
    const val reshapeFactor: CGFloat = 1.25
}

/**
 * The crop area's framing at the playhead in words, its accessibility value: what a TalkBack user's zoom and rotate
 * actions changed, and what a pinch or turn left behind. Each part is measured the way its action steps it — the
 * zoom against the clip's own crop, the turn in whole degrees ([CropAdjustmentStep]).
 */
object CropAdjustmentDescription {
    fun text(scale: CGFloat, rotationRadians: Double): String {
        val zoom = swiftRounded(scale * 100).toInt()
        val degrees = swiftRounded(rotationRadians * 180 / PI).toInt()
        val turn = when {
            degrees > 0 -> "turned $degrees° clockwise"
            degrees < 0 -> "turned ${-degrees}° counterclockwise"
            else -> "not turned"
        }
        return "Zoom $zoom%, $turn"
    }
}

/**
 * What a tap on one of the editor's framing buttons left on screen, said under the buttons for a moment
 * ([ClipEditorViewModel.framingTip]): each button shows its state by color alone.
 */
sealed class FramingTip {
    data class AutoFollow(val isOn: Boolean) : FramingTip()

    /** A clip without pose analysis's Reset follow, which has no Auto follow to turn on. */
    data object FollowReset : FramingTip()

    data class AutoRotate(val isOn: Boolean) : FramingTip()

    val message: String
        get() = when (this) {
            is AutoFollow -> if (isOn) "Auto-follow on" else "Auto-follow off"
            FollowReset -> "Follow reset"
            is AutoRotate -> if (isOn) "Auto-rotate on" else "Auto-rotate off"
        }
}

/**
 * What Auto rotate levels by (`ClipEditorViewModel.LevelingRotation` on iOS): [ClipLeveler] in the app (the take's
 * roll track, else the picture's horizon), a canned answer in tests. Called with the asset's URI and the window.
 */
typealias LevelingRotation = suspend (asset: String, window: TrickWindow) -> Double?

/**
 * The clip editor's state (`docs/UIUX.md` § "Clip Detail / Editor").
 *
 * Holds the draft trim window, the crop rect the clip opened with, and the follow crop that moves the framing with
 * the athlete over it (Auto follow's keyframes, the user's drags, pinches and turns at the playhead, and Auto
 * rotate's turn); the view commits [result] on back-navigation (the back chevron or system Back) — no separate save
 * step, per the design doc. The crop rect never moves on its own: it is the anchor the marker is laid out from and
 * sets the crop's size. A trim moves no keyframe the user set — a handle drag is a trim, not a re-crop — and
 * re-tracks only a follow crop that is still all Auto follow's. Playback loops the draft window; dragging a handle
 * pauses and seeks to the handle so the preview shows the frame being trimmed to.
 *
 * Main-thread throughout: the player, its time observer, and the draft state all live on the main thread. The
 * player and the file's media info come through [EditorPlayer] and [EditorMedia] (ExoPlayer and `MediaExtractor` in
 * the app), so the JVM tests fake them. Where iOS animates a change with `withAnimation`, the state changes here
 * and the view animates it: a change of [previewPan]'s weights always over [fitAnimation], a framing tip coming
 * and going over [framingTipAnimation], the notices with their own transitions.
 */
class ClipEditorViewModel(
    private val source: ClipEditorSource,
    private val calculator: CropRectCalculator = CropRectCalculator(),
    private val levelingRotation: LevelingRotation = { asset, window -> ClipLeveler.levelingRotation(asset, window) },
    private val mayAutoplayLoops: () -> Boolean = {
        mayAutoplayVideoLoops(
            // Android has no setting of its own for auto-playing video previews.
            isVideoAutoplayEnabled = true,
            isReduceMotionEnabled = isRemoveAnimationsEnabled(),
        )
    },
    private val announce: AccessibilityAnnouncing = ::postAccessibilityAnnouncement,
    /**
     * The player the view renders. Created up front so the editor's video surface (the editor's stage and a
     * presenter's flying card) always has a player to render; the item is attached in [prepare] or [holdPlayback].
     */
    val player: EditorPlayer = ExoEditorPlayer(),
    private val media: EditorMedia = DeviceEditorMedia,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
) {
    /** The crop area's stage geometry: the displayed (upright) frame size plus the crop rect mapped into it. */
    data class PreviewOverlay(val videoSize: CGSize, val cropRect: CGRect)

    var window: TrickWindow by mutableStateOf(source.window)
        private set

    /**
     * The crop rect the clip opened with — the pipeline's, or the full frame for a clip added by hand. Fixed for the
     * editor's life: the marker is laid out so this rect fills it, and every change to the framing is carried by
     * [followCrop].
     */
    val cropRect: NormalizedRect = source.cropRect

    var duration: TimeInterval? by mutableStateOf(null)
        private set
    var playbackTime: TimeInterval by mutableStateOf(0.0)
        private set
    var isPlaying: Boolean by mutableStateOf(false)
        private set
    var isMuted: Boolean by mutableStateOf(false)
        private set

    /**
     * Set when [prepare] can't load the asset: the view swaps the loading spinner for an error message instead of
     * spinning forever.
     */
    var failedToLoad: Boolean by mutableStateOf(false)
        private set

    /**
     * True while Auto rotate is sampling the window's frames for a horizon: the button shows a spinner and a second
     * tap is ignored until the first detection lands.
     */
    var isDetectingHorizon: Boolean by mutableStateOf(false)
        private set

    /**
     * Set when Auto rotate found no horizon in the window, so the view can say so — a button whose tap changes
     * nothing reads as broken. Cleared by the notice itself, or by the next tap on a framing button
     * ([toggleAutoFollow], [toggleAutoRotate]).
     */
    var isShowingNoHorizonNotice: Boolean by mutableStateOf(false)

    /**
     * True while the last Auto rotate's turn is what's on screen — the button reads on, and a tap is Reset rotate,
     * which returns the video to its original, unrotated orientation. Cleared by the reset itself and by any change
     * by hand to the framing, since the fit is then no longer what's on screen.
     */
    var isAutoRotateApplied: Boolean by mutableStateOf(false)
        private set

    private var followCropState: FollowCrop? by mutableStateOf(source.followCrop)

    /**
     * The clip's framing (`docs/UIUX.md` § "Clip Detail / Editor"): the clip's own, or, for one that opened without
     * one, `null` until media info has loaded and Auto follow's (or the whole frame's) is worked out. The preview
     * draws it frame by frame through [followPan].
     */
    var followCrop: FollowCrop?
        get() = followCropState
        private set(value) {
            followCropState = value
            rebuildFollowPan()
        }

    private var followPanState: FollowPan? by mutableStateOf(null)

    /** The follow crop's center, zoom and turn, one step per source frame, for the preview to play. */
    var followPan: FollowPan?
        get() = followPanState
        private set(value) {
            followPanState = value
            updatePreviewPan()
        }

    /**
     * What the preview draws the picture with: the pan it draws now under the current generation (none before the
     * follow crop is in hand), and the weights of every generation still on screen. An ease ([easePan]) gives the
     * new pan a new generation and moves the weights onto it, which the view animates over [fitAnimation]; any
     * other change replaces the current generation's pan.
     */
    var previewPan: PreviewPanBlend by mutableStateOf(
        PreviewPanBlend(pans = emptyMap(), weights = PreviewPanWeights(mapOf(0 to 1.0))),
    )
        private set
    private var previewGeneration = 0

    /** When each earlier generation was eased away from: its pan is kept until no ease can still be drawing it. */
    private val supersededPreviewGenerations = mutableMapOf<Int, Double>()

    /** The editor's frames, for the views that show them. */
    val previewFrames = PreviewFrames()

    /**
     * Set when Auto follow found nothing that moves, so the view can say why the crop holds still. Cleared by the
     * notice itself, or by the next tap on a framing button.
     */
    var isShowingNothingToFollowNotice: Boolean by mutableStateOf(false)

    /**
     * What the last tap on a framing button turned on or off, once its result is on screen — Auto rotate's once its
     * detection lands — for [framingTipDuration]. Spoken to TalkBack as it appears. `null` where a notice says what
     * happened instead.
     */
    var framingTip: FramingTip? by mutableStateOf(null)
        private set

    /** Takes [framingTip] down when its time is up; a newer tip restarts it. */
    private var framingTipTask: Job? = null

    private val autoFollower = AutoFollow(
        pathCalculator = CropPathCalculator(rectCalculator = calculator.with(margin = CropMargin.follow)),
        aspectRatio = calculator.targetAspectRatio.toDouble(),
    )

    /** [followFrames]' last answer, and the frame size it was worked out for. */
    private var followFramesCache: Pair<CGSize, List<PoseFrameResult>>? = null

    /**
     * Auto follow's crop for the window the editor opened with, when the clip opened without one of its own. Still
     * that crop at the close, the clip goes back without one.
     */
    private var openingFollowCrop: FollowCrop? = null
    private var nominalFrameRate: Double = 30.0

    /** The source's real frame times around the window, once read. */
    private var frameTimes: VideoFrameTimes? = null
    private var frameTimesTask: Job? = null
    private var timeObserver: AutoCloseable? = null

    /**
     * The item's end-of-playback observer: a window ending at the asset's end plays the item out, which pauses the
     * player on its own, and the periodic tick's loop-back seek alone would land on a paused player — the preview
     * would stop at the end of the clip instead of looping.
     */
    private var didPlayToEndObserver: AutoCloseable? = null

    /**
     * The source track's encoded size and orientation, once media info has loaded. Snapshot state, unlike iOS's
     * unpublished property, so a composable that reads [previewOverlay] alone still sees it arrive.
     */
    var trackGeometry: VideoTrackGeometry? by mutableStateOf(null)
        private set

    /**
     * The in-flight Auto rotate detection, kept so [teardown] can cancel it: the decode outlives a closed editor
     * otherwise.
     */
    private var horizonTask: Job? = null

    /**
     * True while a handle drag is in flight. The drag's programmatic seek lands exactly on the moved handle, and
     * without this guard the periodic time observer would read that jump as the loop point and bounce the preview
     * back to the window start.
     *
     * Set by [trimStart]/[trimEnd] and normally cleared by [finishTrim], but a cancelled gesture never reports its
     * end, so the latch is also cleared defensively whenever the preview loop is (re)armed ([prepare]/
     * [startPreview]) or the view goes away ([teardown]): a stranded `true` would pause playback forever and let the
     * preview run past the end handle.
     *
     * Readable so tests can assert the latch transitions ([trimEnd] sets it, [finishTrim] clears it).
     */
    var isTrimming: Boolean = false
        private set

    /**
     * `false` while a presenter is holding playback for its opening flight — see [holdPlayback]. [prepare] then arms
     * the player without seeking or playing, and [releasePlayback] starts the loop once the flight has landed.
     */
    private var isPlaybackReleased = true

    /**
     * True while a presenter is scrubbing the player for an expansion flight. The periodic observer's loop-back is
     * suppressed meanwhile, the same way it is for a handle drag: a scrub landing near the window's end would
     * otherwise bounce back to the start the moment it got there.
     */
    private var isPresenterScrubbing = false

    /**
     * The committed edits, in the shape the clip list applies to its item.
     *
     * A clip that opened without a follow crop goes back without one only while both the crop and the window are as
     * it opened: the Clip List works an unset crop out for the clip's window, zoom included, and a trimmed window
     * would get a new zoom there.
     */
    val result: ClipEditorResult
        get() {
            val openedWindow = duration?.let { clamped(source.window, it) } ?: source.window
            val isAsOpened = openingFollowCrop != null && followCrop == openingFollowCrop && window == openedWindow
            return ClipEditorResult(
                window = window,
                cropRect = cropRect,
                followCrop = if (isAsOpened) null else followCrop,
            )
        }

    /**
     * "2.4s"-style duration of the draft window, via the one shared clip-duration formatter — the same window must
     * read the same in the editor and on the clip list's tile.
     */
    val durationLabel: String get() = ClipDurationFormatter.string(window.endTime - window.startTime)

    /**
     * The timeline's visible range: the whole source video, so its position always reads as "roughly this part of
     * the video," matching the clip list's tiles (`docs/UIUX.md` § "Clip Detail / Editor"). This trades away handle
     * precision on a long video — the trim slider's vertical drag-to-slow gesture is the mitigation. `null` until the
     * duration loads.
     */
    val visibleRange: ClosedFloatingPointRange<TimeInterval>?
        get() {
            val duration = duration ?: return null
            if (!(duration > 0)) return null
            return 0.0..duration
        }

    /**
     * The crop marker's aspect ratio (width over height): the follow crop's own shape ([FollowCrop.aspectRatio]),
     * which the corner handles reshape, or the calculator's target — the shape every rect it produces has in pixels
     * — before the clip has a follow crop. The video maps onto the marker by one uniform scale either way
     * ([ClipEditorStage]).
     */
    val targetAspectRatio: CGFloat get() = followCrop?.aspectRatio ?: calculator.targetAspectRatio.toDouble()

    /**
     * The crop area's accessibility value ([CropAdjustmentDescription]): the follow crop's zoom and turn at the
     * playhead, or none before the clip has one.
     */
    val cropAdjustmentDescription: String
        get() {
            val framing = followCrop?.path?.framing(playbackTime)
            return CropAdjustmentDescription.text(
                scale = framing?.scale ?: 1.0,
                rotationRadians = framing?.rotationRadians ?: 0.0,
            )
        }

    /**
     * The stage geometry in one value: the displayed (upright) frame size plus the crop rect mapped into that space.
     * `null` until media info loads; the view lays the video out under the marker from it.
     */
    val previewOverlay: PreviewOverlay?
        get() {
            val trackGeometry = trackGeometry ?: return null
            val crop = trackGeometry.displayedCropRect(cropRect) ?: return null
            return PreviewOverlay(videoSize = trackGeometry.displayedSize, cropRect = crop)
        }

    /**
     * Loads the asset's duration and frame geometry, then starts the preview loop. Called from the view's launched
     * effect; safe to call again — re-appearing re-arms the loop.
     */
    suspend fun prepare() {
        // A cancelled drag never clears the latch (its end never fires), so reset it here: `prepare()` always
        // re-arms the loop on success, and the loop must resume loop-back behavior rather than inheriting a stale
        // suppression.
        isTrimming = false
        val info = media.mediaInfo(source.asset)
        if (info == null || !(info.duration >= 0) || !(info.naturalSize.width > 0 && info.naturalSize.height > 0)) {
            failedToLoad = true
            return
        }
        setMediaInfo(
            duration = info.duration,
            naturalSize = info.naturalSize,
            preferredTransform = info.preferredTransform,
            frameRate = if (info.frameRate > 0) info.frameRate else 30.0,
        )
        if (isPlaybackReleased) {
            startPreview()
        } else {
            armPlayer()
        }
    }

    /** The frame the player is currently showing, in asset time. */
    val currentTime: TimeInterval get() = player.currentTime ?: window.startTime

    /**
     * Holds the preview loop back for a presenter's opening flight: attaches the player item if needed, pauses, and
     * seeks exactly to `time` — the frame the flight starts on — without starting the loop. [prepare] running
     * afterwards leaves playback held too; [releasePlayback] is what starts it. Returns once the seek has completed,
     * so the caller knows the player can show that frame.
     */
    suspend fun holdPlayback(time: TimeInterval) {
        isPlaybackReleased = false
        isPresenterScrubbing = true
        armPlayer()
        player.pause()
        scrub(time)
    }

    /**
     * Ends [holdPlayback]'s hold: starts the preview loop from the window's start if media info has loaded, or lets
     * [prepare] start it when it does.
     */
    fun releasePlayback() {
        isPlaybackReleased = true
        isPresenterScrubbing = false
        if (duration != null) {
            startPreview()
        }
    }

    /**
     * Pauses the preview for a presenter's closing flight or interactive dismiss, keeping [isPlaying] (the user's
     * intent) as it was, and returns the frame the scrub starts from. Safe to call again mid-scrub: it just reports
     * the current frame.
     */
    fun beginPresenterScrub(): TimeInterval {
        isPresenterScrubbing = true
        player.pause()
        return currentTime
    }

    /**
     * Ends a presenter scrub that didn't close the editor after all (a cancelled dismiss drag): resumes playback if
     * the user hadn't paused it.
     */
    fun endPresenterScrub() {
        isPresenterScrubbing = false
        if (isPlaying) {
            player.play()
        }
    }

    /** Seeks exactly to `time` and returns once the player has that frame. */
    suspend fun scrub(time: TimeInterval) {
        player.seekAndWait(time)
        playbackTime = time
    }

    /**
     * Stops playback and drops the time observer. Called when the view disappears. Also clears the trim latch: if
     * the disappearing view was mid-drag, the gesture's end never fired, and re-appearing must re-arm a clean loop
     * via [prepare].
     */
    fun teardown() {
        isTrimming = false
        horizonTask?.cancel()
        horizonTask = null
        isDetectingHorizon = false
        framingTipTask?.cancel()
        framingTipTask = null
        framingTip = null
        frameTimesTask?.cancel()
        frameTimesTask = null
        timeObserver?.close()
        timeObserver = null
        didPlayToEndObserver?.close()
        didPlayToEndObserver = null
        player.pause()
    }

    /**
     * [teardown], then lets go of the player, the preview's frames and the view model's work for good: the screen has
     * closed.
     */
    fun close() {
        teardown()
        scope.cancel()
        player.release()
        previewFrames.release()
    }

    /**
     * Zooms the playhead's keyframe by `delta` ([setFollowKeyframe]): TalkBack's Zoom in and Zoom out, which step
     * what a pinch does.
     */
    fun applyCropScale(delta: CGFloat) {
        if (!(delta.isFinite() && delta > 0 && delta != 1.0)) return
        setFollowKeyframe(factor = delta)
    }

    /**
     * Turns the playhead's keyframe by `deltaRadians` ([setFollowKeyframe]): TalkBack's Rotate clockwise and Rotate
     * counterclockwise, which step what a two-finger turn does.
     */
    fun applyCropRotation(deltaRadians: Double) {
        if (!(deltaRadians.isFinite() && deltaRadians != 0.0)) return
        setFollowKeyframe(radians = deltaRadians)
    }

    /**
     * A change by hand to the framing takes it over from Auto rotate: its turn is no longer what's on screen, so its
     * toggle turns off. Called only for a change that actually changed something — a pinch that ends where it
     * started is not an edit. Auto follow's own toggle reads the follow crop ([isAutoFollowApplied]).
     */
    private fun clearAutoRotate() {
        isAutoRotateApplied = false
    }

    /**
     * "Reset rotate": returns the video to its original, unrotated orientation, moving there the same way the turn
     * moved. Positions and zoom stay. The button then reads off, offering Auto rotate again.
     */
    fun resetRotate() {
        if (!isAutoRotateApplied) return
        isAutoRotateApplied = false
        easePan { setRotation(0.0) }
    }

    /** Turns every keyframe of the follow crop ([FollowCrop.settingRotation]). */
    private fun setRotation(radians: Double) {
        val followCrop = followCrop ?: return
        this.followCrop = followCrop.settingRotation(radians)
    }

    /**
     * The "Auto rotate" action: levels the clip by the take's own roll track when it has one, else by the horizon
     * read off frames sampled across the draft window ([ClipLeveler]). Replaces the rotation rather than adding to it
     * — the roll is measured on the source, not on the rotated preview. Positions and zoom stay as they are; Auto
     * follow refits them if the turn carries a limb out of the marker. One detection at a time: a tap while one is
     * running is ignored, and [teardown] cancels it. Finding nothing to level by raises the notice and changes
     * nothing; finding a rotation turns the video to level over [fitAnimation] rather than cutting to it, and the
     * button turns on and says so ([framingTip]).
     */
    fun autoRotate() {
        if (isDetectingHorizon || duration == null) return
        isDetectingHorizon = true
        val asset = source.asset
        val window = window
        val levelingRotation = levelingRotation
        horizonTask = scope.launch {
            val rotation = try {
                levelingRotation(asset, window)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }
            ensureActive()
            isDetectingHorizon = false
            if (rotation != null) {
                easePan { setRotation(rotation) }
                isAutoRotateApplied = true
                showFramingTip(FramingTip.AutoRotate(isOn = true))
            } else {
                isShowingNoHorizonNotice = true
            }
        }
    }

    // Framing buttons

    /**
     * The Auto follow button's tap. It is a toggle where the clip has pose analysis: Reset follow while Auto follow's
     * crop is on screen, Auto follow otherwise. Without pose analysis it is Reset follow alone. Says what it left on
     * screen ([framingTip]) unless "Nothing to follow" says it instead.
     */
    fun toggleAutoFollow() {
        clearFramingFeedback()
        if (!supportsAutoFollow) {
            resetFollow()
            showFramingTip(FramingTip.FollowReset)
            return
        }
        if (isAutoFollowApplied) {
            resetFollow()
        } else {
            autoFollow()
        }
        if (isShowingNothingToFollowNotice) return
        showFramingTip(FramingTip.AutoFollow(isOn = isAutoFollowApplied))
    }

    /**
     * The Auto rotate button's tap: Reset rotate while Auto rotate's turn is on screen, Auto rotate otherwise, which
     * says so once its detection lands ([autoRotate]) — or raises "No horizon found" instead. A tap while a detection
     * runs is ignored.
     */
    fun toggleAutoRotate() {
        if (isDetectingHorizon) return
        clearFramingFeedback()
        if (isAutoRotateApplied) {
            resetRotate()
            showFramingTip(FramingTip.AutoRotate(isOn = false))
        } else {
            autoRotate()
        }
    }

    /**
     * A framing button's tap answers for itself: whatever an earlier tap left under the buttons, its tip or a notice,
     * goes.
     */
    private fun clearFramingFeedback() {
        framingTipTask?.cancel()
        framingTipTask = null
        framingTip = null
        isShowingNoHorizonNotice = false
        isShowingNothingToFollowNotice = false
    }

    /**
     * Puts `tip` under the framing buttons for [framingTipDuration], and speaks it: it is gone before TalkBack could
     * reach it.
     */
    private fun showFramingTip(tip: FramingTip) {
        announce(tip.message)
        framingTip = tip
        framingTipTask?.cancel()
        framingTipTask = scope.launch {
            delay((framingTipDuration * 1000).toLong())
            framingTip = null
        }
    }

    // Follow mode

    /**
     * Whether Auto follow has anything to fit: the clip came with pose analysis. A clip of a video that skipped
     * analysis ("Clip it" on Processing) never does, so it gets Reset follow alone — an Auto follow whose tap could
     * never change anything reads as broken.
     */
    val supportsAutoFollow: Boolean get() = source.poseFrames.isNotEmpty()

    /**
     * True while the follow crop on screen is exactly what Auto follow wrote: its button reads on, and a tap is Reset
     * follow.
     */
    val isAutoFollowApplied: Boolean get() = followCrop?.isAutoFollow == true

    /**
     * Whether the follow crop shows anything but Reset follow's whole frame — a keyframe or a resting framing at
     * another position or zoom — which a turn alone doesn't count as: what enables a clip without pose analysis's
     * Reset follow.
     */
    val isFollowAdjusted: Boolean
        get() {
            val followCrop = followCrop ?: return false
            val overlay = previewOverlay ?: return false
            val whole = FollowCrop.wholeFrame(
                cropRect = overlay.cropRect,
                videoSize = overlay.videoSize,
                rotationRadians = 0.0,
                aspectRatio = targetAspectRatio,
            ).resting
            fun differs(framing: FollowFraming): Boolean =
                abs(framing.scale - whole.scale) > 1e-6 * whole.scale ||
                    hypot(framing.center.x - whole.center.x, framing.center.y - whole.center.y) > 1e-6
            return differs(followCrop.resting) || followCrop.keyframes.any { differs(it.framing) }
        }

    /**
     * "Auto follow": frames the athlete through the window at the turn the crop has at the playhead — the pipeline's
     * follow path reduced to a few keyframes ([AutoFollow]), each zoomed to the room the athlete needs around then.
     * Keeps the turn and replaces the zoom and every keyframe, the user's too. The picture moves to the new path at
     * the playhead over [fitAnimation] and then follows it. A path that never moves frames the athlete with one
     * framing, a keyframe mid-window and one at each end more than a second from it, and raises "Nothing to follow";
     * a window with nothing located changes nothing but the notice.
     */
    fun autoFollow() {
        if (!supportsAutoFollow) return
        val overlay = previewOverlay ?: return
        val rotation = followRotationAtPlayhead
        val fit = autoFollower.shaped(targetAspectRatio).fit(
            frames = framesInWindow,
            cropRect = overlay.cropRect,
            videoSize = overlay.videoSize,
            rotationRadians = rotation,
            window = window,
        )
        if (fit == null) {
            isShowingNothingToFollowNotice = true
            return
        }
        easePan { followCrop = fit.crop }
        if (!fit.moves) {
            isShowingNothingToFollowNotice = true
        }
    }

    /**
     * "Reset follow": the whole source frame centered in the marker with no keyframes, so the crop holds still, at
     * the current turn. Moves there the way Auto follow moves.
     */
    fun resetFollow() {
        val overlay = previewOverlay ?: return
        if (!(isAutoFollowApplied || isFollowAdjusted)) return
        val rotation = followRotationAtPlayhead
        easePan {
            followCrop = FollowCrop.wholeFrame(
                cropRect = overlay.cropRect,
                videoSize = overlay.videoSize,
                rotationRadians = rotation,
                aspectRatio = targetAspectRatio,
            )
        }
    }

    /**
     * The follow crop's turn at the playhead, or none before the clip has one: the one turn Auto follow and Reset
     * follow keep.
     */
    private val followRotationAtPlayhead: Double
        get() = followCrop?.path?.framing(currentTime)?.rotationRadians ?: 0.0

    /**
     * Makes the pan change `change` makes ease in from where the picture is instead of cutting to it: the pan drawn
     * now keeps its generation, the changed one gets a new one, and the weights move onto it, which the view animates
     * over [fitAnimation] so the ease of the pan, the zoom and the turn step together ([PreviewPanWeights]).
     */
    private fun easePan(change: () -> Unit) {
        val from = previewGeneration
        previewGeneration += 1
        previewPan = previewPan.copy(pans = previewPan.pans.setting(previewGeneration, previewPan.pans[from]))
        change()
        if (previewPan.pans[previewGeneration] == previewPan.pans[from]) {
            previewPan = previewPan.copy(pans = previewPan.pans - previewGeneration)
            previewGeneration = from
            return
        }
        val now = System.nanoTime() / 1e9
        supersededPreviewGenerations[from] = now
        for ((generation, time) in supersededPreviewGenerations.toMap()) {
            if (now - time > fitDuration + 1) {
                previewPan = previewPan.copy(pans = previewPan.pans - generation)
                supersededPreviewGenerations.remove(generation)
            }
        }
        previewPan = previewPan.copy(weights = PreviewPanWeights(mapOf(previewGeneration to 1.0)))
    }

    /**
     * Puts the pan the preview should draw now on the current generation: a change that doesn't ease of its own cuts
     * to it, or, mid-ease, becomes what the ease is heading for.
     */
    private fun updatePreviewPan() {
        if (previewPan.pans[previewGeneration] == followPan) return
        previewPan = previewPan.copy(pans = previewPan.pans.setting(previewGeneration, followPan))
    }

    /** The follow crop's keyframes, for the lane: in time order. */
    val followKeyframes: List<FollowKeyframe> get() = followCrop?.keyframes ?: emptyList()

    /**
     * The follow lane's scrub: pauses playback — the clip stays where the lane left it until Play — and seeks
     * exactly to `time`, kept inside the window. The periodic tick's loop-back stays off while paused, so a scrub to
     * the window's end doesn't bounce to its start.
     */
    fun scrubFollowLane(time: TimeInterval) {
        if (duration == null) return
        if (isPlaying) {
            player.pause()
            isPlaying = false
        }
        seek(min(max(time, window.startTime), window.endTime))
    }

    // Keyframes by hand

    /** The keyframe within [keyframeReach] of the playhead, the nearest one if several are. */
    val keyframeAtPlayhead: FollowKeyframe?
        get() {
            val time = currentTime
            return followKeyframes
                .filter { abs(it.time - time) <= keyframeReach }
                .minByOrNull { abs(it.time - time) }
        }

    /**
     * Touch-down on the crop area: the gesture sets the framing at this moment, so the clip stops here and stays
     * stopped on release, until Play.
     */
    fun beginFollowTouch() {
        if (!isPlaying) return
        player.pause()
        isPlaying = false
    }

    /**
     * One gesture on the crop area, committed as the fingers lift: its drag's `translation` (in on-screen points, at
     * `previewScale` points per displayed pixel — [ClipEditorStage.VideoPlacement.pointsPerDisplayedPixel]), its
     * pinch's `scale` and its turn's `rotation`, all written into the playhead's keyframe at once
     * ([setFollowKeyframe]).
     */
    fun applyFollowGesture(translation: CGSize, previewScale: CGFloat, scale: CGFloat, rotation: Double) {
        if (!(previewScale.isFinite() && previewScale > 0)) return
        setFollowKeyframe(
            delta = CGSize(translation.width / previewScale, translation.height / previewScale),
            factor = scale,
            radians = rotation,
        )
    }

    /**
     * Places the video at the playhead's moment, `delta` further across the screen in displayed pixels — what
     * TalkBack's moves step ([setFollowKeyframe]).
     */
    fun moveFollow(delta: CGSize) {
        setFollowKeyframe(delta = delta)
    }

    /**
     * Sets the framing at the playhead's moment: the video `delta` further across the screen (in displayed pixels,
     * after the zoom and turn), zoomed by `factor` and turned by `radians` more. A drag, a pinch and a turn all write
     * it, and one two-finger gesture writes all three at once. Within [keyframeReach] of a keyframe it changes that
     * keyframe; anywhere else it adds one that starts from where the curves already are, so the picture at the
     * playhead is exactly where the fingers left it. The zoom stays within [scaleRange]. Any keyframe change turns
     * Auto follow off.
     */
    fun setFollowKeyframe(delta: CGSize = CGSize.zero, factor: CGFloat = 1.0, radians: Double = 0.0) {
        val followCrop = followCrop ?: return
        val isFinite = delta.width.isFinite() && delta.height.isFinite() && factor.isFinite() && radians.isFinite()
        if (!(isFinite && factor > 0)) return
        if (!(delta.width != 0.0 || delta.height != 0.0 || factor != 1.0 || radians != 0.0)) return
        val time = currentTime
        val keyframes = followCrop.keyframes.toMutableList()
        val nearest = keyframeAtPlayhead
        val found = nearest?.let { keyframes.indexOf(it) } ?: -1
        val index = if (found >= 0) {
            found
        } else {
            keyframes.add(FollowKeyframe(time = time, framing = followCrop.path.framing(time)))
            keyframes.sortBy { it.time }
            keyframes.indexOfLast { it.time == time }.takeIf { it >= 0 } ?: (keyframes.size - 1)
        }
        val keyframe = keyframes[index]
        val scale = clampedScale(keyframe.scale * factor)
        val rotationRadians = keyframe.rotationRadians + radians
        // The video moved `delta` on screen, after the new zoom and turn: the source point at the marker's center
        // moved the other way by that much undone.
        val unturned = CGPoint(delta.width, delta.height).applying(CGAffineTransform.rotation(-rotationRadians))
        keyframes[index] = keyframe.copy(
            scale = scale,
            rotationRadians = rotationRadians,
            center = CGPoint(keyframe.center.x - unturned.x / scale, keyframe.center.y - unturned.y / scale),
        )
        clearAutoRotate()
        this.followCrop = followCrop.copy(keyframes = keyframes, isAutoFollow = false)
    }

    /**
     * "Apply zoom and turn to all keyframes": every keyframe takes `keyframe`'s zoom and turn and keeps its own
     * position, the one way to make the whole clip tighter, wider or more level at once. It is the user's change, so
     * every keyframe it changes fills in, and the picture moves there over [fitAnimation].
     */
    fun applyZoomAndTurnToAllKeyframes(keyframe: FollowKeyframe) {
        applyZoomAndTurnToAllKeyframes(scale = keyframe.scale, rotationRadians = keyframe.rotationRadians)
    }

    /** The crop area's TalkBack "Apply zoom and turn to all keyframes": the zoom and turn at the playhead. */
    fun applyZoomAndTurnAtPlayheadToAllKeyframes() {
        val framing = followCrop?.path?.framing(currentTime) ?: return
        applyZoomAndTurnToAllKeyframes(scale = framing.scale, rotationRadians = framing.rotationRadians)
    }

    private fun applyZoomAndTurnToAllKeyframes(scale: CGFloat, rotationRadians: Double) {
        val followCrop = followCrop ?: return
        if (followCrop.keyframes.isEmpty()) return
        var crop = followCrop.copy(
            keyframes = followCrop.keyframes.map { it.copy(scale = scale, rotationRadians = rotationRadians) },
        )
        if (crop == followCrop) return
        crop = crop.copy(isAutoFollow = false)
        clearAutoRotate()
        easePan { this.followCrop = crop }
    }

    /**
     * Reshapes the crop by hand: the marker, `marker` on screen at `previewScale` points per displayed pixel, was
     * dragged by a corner to `drawn`. The clip takes `drawn`'s shape, kept within [ClipEditorStage.aspectRatioRange],
     * and every keyframe and the resting framing are zoomed and moved so that what `drawn` held is what the marker
     * holds at its new shape, wherever the marker then settles: the picture under the corners doesn't jump on
     * release. Exact at each keyframe; between them the position and the zoom ease on their own curves as they always
     * do. A framing's zoom stays within [scaleRange], which only a reshape that pushes far past it gives up the match
     * for. The user's change, like a pinch: diamonds fill, Auto follow is offered again for the new shape, and the
     * picture eases over [fitAnimation]. Every keyframe becomes the user's own: Auto follow's values beside it were
     * fitted to the old shape's box, so restoring them could reach past the frame, and removing a keyframe after a
     * reshape deletes it.
     */
    fun resizeCrop(marker: CGRect, drawn: CGRect, previewScale: CGFloat) {
        val followCrop = followCrop ?: return
        val overlay = previewOverlay ?: return
        if (!(previewScale.isFinite() && previewScale > 0)) return
        if (!(marker.width > 0 && marker.height > 0 && drawn.width > 0 && drawn.height > 0)) return
        if (!(drawn.width.isFinite() && drawn.height.isFinite())) return
        // Past the shapes allowed, the drawn rectangle gives up its longer side about its center.
        val shaped = ClipEditorStage.clampedShape(drawn)
        val ratio = shaped.width / shaped.height
        val box = markerBox(overlay.cropRect, followCrop.aspectRatio)
        val reshaped = markerBox(overlay.cropRect, ratio)
        if (!(box.width > 0 && reshaped.width > 0)) return
        // On screen, `drawn` showed `drawn.width / (previewScale · s)` displayed pixels across at a zoom of `s`; the
        // settled marker shows `reshaped.width / s'` across, the whole box at the new shape. `previewScale` is the
        // old marker's width over the old box's.
        val zoom = marker.width / shaped.width * reshaped.width / box.width
        val shift = CGPoint((shaped.midX - marker.midX) / previewScale, (shaped.midY - marker.midY) / previewScale)
        fun reframed(framing: FollowFraming): FollowFraming {
            // The source point under `drawn`'s center moves to the marker's: `shift` on screen, in displayed pixels,
            // undone by the framing's turn and zoom.
            val unturned = shift.applying(CGAffineTransform.rotation(-framing.rotationRadians))
            return FollowFraming(
                center = CGPoint(
                    framing.center.x + unturned.x / framing.scale,
                    framing.center.y + unturned.y / framing.scale,
                ),
                scale = clampedScale(framing.scale * zoom),
                rotationRadians = framing.rotationRadians,
            )
        }
        var crop = followCrop.copy(
            keyframes = followCrop.keyframes.map {
                it.withFraming(reframed(it.framing))
                    .copy(autoCenter = null, autoScale = null, autoRotationRadians = null)
            },
            resting = reframed(followCrop.resting),
            aspectRatio = ratio,
        )
        if (crop == followCrop) return
        crop = crop.copy(isAutoFollow = false)
        easePan { this.followCrop = crop }
    }

    /**
     * The lane's trailing button: adds a keyframe at the playhead where the curves already are — the picture doesn't
     * move — or, with one within [keyframeReach], removes that one.
     */
    fun toggleKeyframeAtPlayhead() {
        val keyframe = keyframeAtPlayhead
        if (keyframe != null) {
            removeKeyframe(keyframe)
        } else {
            addKeyframeAtPlayhead()
        }
    }

    fun addKeyframeAtPlayhead() {
        val followCrop = followCrop ?: return
        if (keyframeAtPlayhead != null) return
        val time = currentTime
        val keyframes = (followCrop.keyframes + FollowKeyframe(time = time, framing = followCrop.path.framing(time)))
            .sortedBy { it.time }
        clearAutoRotate()
        this.followCrop = followCrop.copy(keyframes = keyframes, isAutoFollow = false)
    }

    /**
     * Removes `keyframe`: one Auto follow wrote and the user changed goes back to Auto follow's position, zoom and
     * turn, hollow again; any other is deleted. The picture moves to the new curve the way an automatic change does,
     * since the curve at the playhead can change.
     */
    fun removeKeyframe(keyframe: FollowKeyframe) {
        val followCrop = followCrop ?: return
        val index = followCrop.keyframes.indexOf(keyframe)
        if (index < 0) return
        val keyframes = followCrop.keyframes.toMutableList()
        val auto = keyframe.autoFraming
        if (auto != null && auto != keyframe.framing) {
            keyframes[index] = keyframes[index].withFraming(auto)
        } else {
            keyframes.removeAt(index)
        }
        val crop = followCrop.copy(keyframes = keyframes, isAutoFollow = false)
        clearAutoRotate()
        easePan { this.followCrop = crop }
    }

    /**
     * TalkBack's Previous keyframe and Next keyframe: the playhead jumps to the nearest keyframe before or after it,
     * pausing, as a tap on its diamond does.
     */
    fun seekToKeyframe(after: Boolean) {
        val time = currentTime
        val inWindow = followKeyframes.filter { it.time >= window.startTime && it.time <= window.endTime }
        val target = if (after) {
            inWindow.firstOrNull { it.time > time + 0.001 }
        } else {
            inWindow.lastOrNull { it.time < time - 0.001 }
        } ?: return
        scrubFollowLane(target.time)
    }

    /**
     * Rebuilds the preview's pan from the follow crop and the source's frame times, reading the real times for the
     * span the crop moves over when they aren't in hand yet; until then the frames are on the track's nominal grid.
     */
    private fun rebuildFollowPan() {
        val followCrop = followCrop
        val overlay = previewOverlay
        if (followCrop == null || overlay == null) {
            followPan = null
            return
        }
        val cropCenter = CGPoint(overlay.cropRect.midX, overlay.cropRect.midY)
        val span = followCrop.path.movingSpan
        if (span == null) {
            followPan = FollowPan(crop = followCrop, cropCenter = cropCenter, frames = emptyList())
            return
        }
        val known = frameTimes?.frames(span)
        val frames = known ?: VideoFrameTimes.nominalFrames(span, frameRate = nominalFrameRate)
        followPan = FollowPan(crop = followCrop, cropCenter = cropCenter, frames = frames)
        if (known == null) {
            loadFrameTimes(span)
        }
    }

    private fun loadFrameTimes(span: ClosedFloatingPointRange<TimeInterval>) {
        if (frameTimesTask != null) return
        val lower = min(span.start, window.startTime) - 1
        val upper = max(span.endInclusive, window.endTime) + 1
        val asset = source.asset
        frameTimesTask = scope.launch {
            val times = media.frameTimes(asset, lower..upper)
            ensureActive()
            frameTimesTask = null
            if (times == null) return@launch
            frameTimes = times
            rebuildFollowPan()
        }
    }

    /** The custom play/pause control, standing in for the default player chrome this editor doesn't show. */
    fun togglePlayback() {
        if (isPlaying) {
            player.pause()
        } else {
            player.play()
        }
        isPlaying = !isPlaying
    }

    /** The custom mute control, standing in for the default player chrome this editor doesn't show. */
    fun toggleMute() {
        isMuted = !isMuted
        player.isMuted = isMuted
    }

    /**
     * Drags the start handle to `time`, clamped into `[0, end - minimumClipDuration]`. Pauses and seeks to the handle
     * so the preview shows the frame being trimmed to. A no-op until [prepare] has loaded the duration.
     */
    fun trimStart(time: TimeInterval) {
        if (duration == null) return
        val newWindow = trimmedStart(window, time)
        if (newWindow == window) return
        isTrimming = true
        player.pause()
        window = newWindow
        seek(newWindow.startTime)
    }

    /**
     * Drags the end handle to `time`, clamped into `[start + minimumClipDuration, duration]`. Same pause-and-seek
     * behavior as the start handle.
     */
    fun trimEnd(time: TimeInterval) {
        val duration = duration ?: return
        val newWindow = trimmedEnd(window, time, duration)
        if (newWindow == window) return
        isTrimming = true
        player.pause()
        window = newWindow
        seek(newWindow.endTime)
    }

    /**
     * Called when a handle drag ends: resumes the preview loop from the new start, unless the user had manually
     * paused — dragging a handle must not overrule Pause.
     *
     * A follow crop still all Auto follow's — every keyframe as Auto follow wrote it — re-tracks the new window,
     * positions and zoom, at the same turn, moving there the way Auto follow does. A keyframe the user set never
     * moves on a trim.
     */
    fun finishTrim() {
        isTrimming = false
        retrackFollowCrop()
        seek(window.startTime)
        if (isPlaying) {
            player.play()
        }
    }

    private fun retrackFollowCrop() {
        if (!supportsAutoFollow) return
        val followCrop = followCrop ?: return
        if (!followCrop.isUntouchedAutoFollow) return
        val overlay = previewOverlay ?: return
        val fit = autoFollower.shaped(followCrop.aspectRatio).fit(
            frames = framesInWindow,
            cropRect = overlay.cropRect,
            videoSize = overlay.videoSize,
            rotationRadians = followRotationAtPlayhead,
            window = window,
        ) ?: return
        val retracked = fit.crop.copy(isAutoFollow = followCrop.isAutoFollow)
        if (retracked == followCrop) return
        easePan { this.followCrop = retracked }
    }

    /**
     * Applies loaded media info: clamps the draft window into the asset — the detected window's trailing buffer can
     * overshoot the duration. Public so tests can drive the trim math without an asset.
     *
     * A clip that opens without a follow crop of its own gets Auto follow's for the window here, in the same update
     * that first lays the video out, so the picture never shows another framing first.
     */
    fun setMediaInfo(
        duration: TimeInterval,
        naturalSize: CGSize,
        preferredTransform: CGAffineTransform,
        frameRate: Double = 30.0,
    ) {
        this.duration = duration
        nominalFrameRate = frameRate
        trackGeometry = VideoTrackGeometry(naturalSize = naturalSize, preferredTransform = preferredTransform)
        window = clamped(window, duration)
        val overlay = previewOverlay
        if (followCrop == null && overlay != null) {
            val opening = autoFollower.defaultCrop(
                poseFrames = followFrames(overlay.videoSize),
                window = window,
                cropRect = overlay.cropRect,
                videoSize = overlay.videoSize,
            )
            openingFollowCrop = opening
            followCrop = opening
        }
        rebuildFollowPan()
    }

    /** The sampled pose frames inside the draft window: what Auto follow fits. */
    private val framesInWindow: List<PoseFrameResult>
        get() = followFrames(previewOverlay?.videoSize ?: CGSize.zero).filter {
            it.timestamp >= window.startTime && it.timestamp <= window.endTime
        }

    /**
     * The clip's pose with the frames its person's track has nothing for filled in from the take's other poses
     * ([FollowPose]), worked out once per frame size.
     */
    private fun followFrames(videoSize: CGSize): List<PoseFrameResult> {
        val cached = followFramesCache
        if (cached != null && cached.first == videoSize) return cached.second
        val frames = FollowPose.frames(
            own = source.poseFrames,
            others = source.otherPoses,
            renderedPixelSize = videoSize,
        )
        followFramesCache = Pair(videoSize, frames)
        return frames
    }

    /**
     * (Re)starts the preview loop over the draft window. Clears the trim latch first: the loop-back guard is only
     * meaningful during an active drag, and re-arming the loop always starts from a non-dragging state.
     *
     * Public, like [isTrimming] above, so the auto-play gate is assertable: the only other way in is [prepare], which
     * needs a loadable asset.
     */
    fun startPreview() {
        isTrimming = false
        armPlayer()
        seek(window.startTime)
        // The preview parks on the window's first frame instead of looping when the system says not to auto-play;
        // Play then starts it on request.
        if (!mayAutoplayLoops()) return
        player.play()
        isPlaying = true
    }

    /**
     * Attaches the asset's item, with the frame timing the preview draws with ([PreviewFrames]), the periodic
     * observer and the end-of-item observer, once each — everything the preview loop needs short of seeking and
     * playing.
     */
    private fun armPlayer() {
        if (!player.hasItem) {
            player.replaceCurrentItem(source.asset)
            previewFrames.attach(player)
        }
        if (timeObserver == null) {
            timeObserver = player.addPeriodicTimeObserver(1.0 / 15.0) { time -> tick(time) }
        }
        if (didPlayToEndObserver == null) {
            didPlayToEndObserver = player.addDidPlayToEndObserver { tick(window.endTime) }
        }
    }

    /**
     * One preview tick: follows the playhead and loops the draft window. The loop-back is suppressed while a handle
     * drag is in flight — the drag's seek lands exactly on the moved handle, which would otherwise read as the loop
     * point and bounce the preview back to the window start.
     */
    private fun tick(time: TimeInterval) {
        playbackTime = time
        if (isPlaying && shouldLoopBack(time, window, isTrimming = isTrimming || isPresenterScrubbing)) {
            loopBack()
        }
    }

    /**
     * Returns the preview to the window's start and keeps it playing. The player pauses itself when the item plays
     * out — a window ending at the asset's end gets there — so a seek alone would leave the preview stopped on the
     * first frame; [isPlaying] is the user's intent, and the player follows it.
     */
    private fun loopBack() {
        seek(window.startTime)
        if (isPlaying && player.rate == 0.0) {
            player.play()
        }
    }

    private fun seek(time: TimeInterval) {
        player.seek(time)
        playbackTime = time
    }

    companion object {
        /**
         * The shortest clip the trim handles can produce. Below this the export would be a flicker of a few frames;
         * the handles stop instead of crossing.
         */
        const val minimumClipDuration: TimeInterval = 0.5

        const val framingTipDuration: TimeInterval = 1.5

        /**
         * A keyframe's zoom is clamped here, and the automatic fits' zoom too, so neither can shrink the video to a
         * sliver or blow it up past usefulness.
         */
        val scaleRange: ClosedFloatingPointRange<CGFloat> = 0.2..8.0

        const val fitDuration: TimeInterval = 0.4

        /**
         * How Auto follow, Reset follow and Auto rotate move the video to their result: along the same position,
         * zoom and turn the fingers drive, over this curve (SwiftUI's `.easeInOut`), so the user sees what changed
         * and from where (`docs/UIUX.md` § "An automatic change moves, it never cuts").
         */
        val fitAnimation: AnimationSpec<Float> =
            tween(durationMillis = (fitDuration * 1000).toInt(), easing = CubicBezierEasing(0.42f, 0f, 0.58f, 1f))

        /** How a framing tip comes and goes (SwiftUI's `.easeOut(duration: 0.2)`). */
        val framingTipAnimation: AnimationSpec<Float> =
            tween(durationMillis = 200, easing = CubicBezierEasing(0f, 0f, 0.58f, 1f))

        /**
         * How near the playhead a keyframe has to be for a drag, the lane's button or Remove keyframe to act on it
         * rather than add one.
         */
        const val keyframeReach: TimeInterval = 0.1

        /**
         * The adjustment that frames `normalizedKeypoints` in the marker at `rotationRadians`, or `null` when there is
         * nothing to frame: Auto follow's one framing for an athlete who stays put ([AutoFollow]). Pure, so the fit
         * is unit-testable without a player; the rotated case is the discriminating one.
         *
         * The marker shows the video turned by the rotation about the crop rect's center, so the fit runs in that
         * turned space: each keypoint is rotated about the center, the same calculator that produced the pipeline's
         * rects frames the rotated set (minus its slide back into the frame — [containedInFrame] does that, for any
         * rotation), the rect is moved and if need be shrunk to lie inside the video, and the result is expressed as
         * what scale and offset land it on the marker: the marker spans [markerBox] in displayed pixels, so the scale
         * is the two widths' ratio, and the offset moves the rect's center onto the marker's in screen space, after
         * the scale.
         */
        fun autoCropAdjustment(
            normalizedKeypoints: List<CGPoint>,
            cropRect: CGRect,
            videoSize: CGSize,
            rotationRadians: Double,
            calculator: CropRectCalculator,
        ): CropAdjustment? {
            if (normalizedKeypoints.isEmpty() || !(cropRect.width > 0 && cropRect.height > 0)) return null
            val marker = markerBox(cropRect, calculator.targetAspectRatio.toDouble())
            val center = CGPoint(cropRect.midX, cropRect.midY)
            val rotation = CGAffineTransform.rotation(rotationRadians)
            val turnedKeypoints = normalizedKeypoints.map { point ->
                val turned = CGPoint(point.x * videoSize.width - center.x, point.y * videoSize.height - center.y)
                    .applying(rotation)
                CGPoint((turned.x + center.x) / videoSize.width, (turned.y + center.y) / videoSize.height)
            }
            val fit = calculator.cropRect(turnedKeypoints, renderedPixelSize = videoSize, slidIntoFrame = false)
                ?.denormalized(videoSize) ?: return null
            if (!(fit.width > 0 && fit.height > 0)) return null
            val contained = containedInFrame(
                fit.offsetBy(-center.x, -center.y),
                frameSize = videoSize,
                cropCenter = center,
                rotationRadians = rotationRadians,
            )
            val scale = clampedScale(marker.width / contained.width)
            return CropAdjustment(
                scale = scale,
                rotationRadians = rotationRadians,
                offset = CGSize(-contained.midX * scale, -contained.midY * scale),
            )
        }

        /**
         * `box` — an axis-aligned rect in the turned space, relative to the crop center — moved, and if it has to be
         * shrunk at its own aspect ratio, so that it lies inside the video: the crop then shows video in every part
         * of it, never the black beyond the frame's edge. In the turned space the frame is its own rect turned by the
         * rotation about the crop center, so "inside" is measured along the frame's own two axes: the box's extent
         * along the frame's width axis is `|cos| · w + |sin| · h` (and `|sin| · w + |cos| · h` along its height), it
         * fits when both are no more than the frame's, and its center may then sit anywhere within the slack that
         * leaves — a rect in the frame's axes, so the nearest allowed center is the box's own center clamped axis by
         * axis. A box too big to fit is shrunk to the widest that does and centered where the slack is zero; the
         * keypoints it was fitted to may then fall outside it, since no crop of this ratio can hold them all and stay
         * inside the video. At zero rotation this is the calculator's own slide back into the frame, except that an
         * axis longer than the frame shrinks to it rather than overhanging it.
         */
        fun containedInFrame(box: CGRect, frameSize: CGSize, cropCenter: CGPoint, rotationRadians: Double): CGRect {
            if (!(box.width > 0 && box.height > 0 && frameSize.width > 0 && frameSize.height > 0)) return box
            val cosine = cos(rotationRadians)
            val sine = sin(rotationRadians)
            val ratio = box.width / box.height
            val widestFitting = min(
                frameSize.width / (abs(cosine) + abs(sine) / ratio),
                frameSize.height / (abs(sine) + abs(cosine) / ratio),
            )
            val width = min(box.width, widestFitting)
            val height = width / ratio
            val slackAlongWidth = max(0.0, (frameSize.width - (abs(cosine) * width + abs(sine) * height)) / 2)
            val slackAlongHeight = max(0.0, (frameSize.height - (abs(sine) * width + abs(cosine) * height)) / 2)
            // The frame's center and axes in the turned space.
            val frameCenter = CGPoint(frameSize.width / 2 - cropCenter.x, frameSize.height / 2 - cropCenter.y)
                .applying(CGAffineTransform.rotation(rotationRadians))
            val widthAxis = CGPoint(cosine, sine)
            val heightAxis = CGPoint(-sine, cosine)
            val delta = CGPoint(box.midX - frameCenter.x, box.midY - frameCenter.y)
            val alongWidth = min(max(delta.x * widthAxis.x + delta.y * widthAxis.y, -slackAlongWidth), slackAlongWidth)
            val alongHeight =
                min(max(delta.x * heightAxis.x + delta.y * heightAxis.y, -slackAlongHeight), slackAlongHeight)
            val center = CGPoint(
                frameCenter.x + alongWidth * widthAxis.x + alongHeight * heightAxis.x,
                frameCenter.y + alongWidth * widthAxis.y + alongHeight * heightAxis.y,
            )
            return CGRect(center.x - width / 2, center.y - height / 2, width, height)
        }

        /**
         * The crop marker's extent in displayed pixels: the smallest rect of `aspectRatio` (width over height) around
         * `cropRect`, centered on it — what [ClipEditorStage]'s placement maps onto the marker. Exactly `cropRect`
         * when the rect already has the marker's ratio, which every pipeline rect does; wider or taller for a
         * full-frame rect, which a clip added by hand opens with.
         */
        fun markerBox(cropRect: CGRect, aspectRatio: CGFloat): CGRect {
            if (!(aspectRatio > 0)) return cropRect
            val size = if (cropRect.width / cropRect.height < aspectRatio) {
                CGSize(cropRect.height * aspectRatio, cropRect.height)
            } else {
                CGSize(cropRect.width, cropRect.width / aspectRatio)
            }
            return CGRect(
                cropRect.midX - size.width / 2,
                cropRect.midY - size.height / 2,
                size.width,
                size.height,
            )
        }

        fun clampedScale(scale: CGFloat): CGFloat = min(max(scale, scaleRange.start), scaleRange.endInclusive)

        /**
         * Clamps a window into `[0, duration]`, keeping at least [minimumClipDuration] where the duration allows it.
         * Pure so the trim math is unit-testable.
         */
        fun clamped(window: TrickWindow, duration: TimeInterval): TrickWindow {
            val endTime = min(max(window.endTime, 0.0), duration)
            val startTime = min(max(window.startTime, 0.0), max(endTime - minimumClipDuration, 0.0))
            return TrickWindow(startTime = startTime, endTime = endTime)
        }

        /**
         * Drags the start handle of `window` to `time`, clamped into `[0, end - minimumClipDuration]`. Pure (and in
         * the companion) so the clamp rule is unit-testable without a player or an asset.
         */
        fun trimmedStart(window: TrickWindow, time: TimeInterval): TrickWindow {
            val latestStart = max(window.endTime - minimumClipDuration, 0.0)
            val newStart = min(max(time, 0.0), latestStart)
            return TrickWindow(startTime = newStart, endTime = window.endTime)
        }

        /**
         * Drags the end handle of `window` to `time`, clamped into `[start + minimumClipDuration, duration]`. Pure for
         * the same shared-rule reason as [trimmedStart].
         */
        fun trimmedEnd(window: TrickWindow, time: TimeInterval, duration: TimeInterval): TrickWindow {
            val earliestEnd = min(window.startTime + minimumClipDuration, duration)
            val newEnd = max(min(time, duration), earliestEnd)
            return TrickWindow(startTime = window.startTime, endTime = newEnd)
        }

        /**
         * The preview loop's decision, extracted so the drag interaction is unit-testable: a tick at (or
         * epsilon-past) the window end loops back to the start, unless a handle drag is in flight. The epsilon keeps
         * the last frame from flashing past the end handle before the loop-back seek lands.
         */
        fun shouldLoopBack(time: TimeInterval, window: TrickWindow, isTrimming: Boolean): Boolean =
            !isTrimming && time >= window.endTime - 0.05

        /**
         * iOS's Reduce Motion, on Android: the system's Remove animations (an animator duration scale of zero). Read
         * off the app's context, so only the app's default calls it.
         */
        private fun isRemoveAnimationsEnabled(): Boolean = Settings.Global.getFloat(
            AppEnvironment.appContext.contentResolver,
            Settings.Global.ANIMATOR_DURATION_SCALE,
            1f,
        ) == 0f
    }
}

/** `map` with `key` set to `value`, or without `key` for `null`: Swift's dictionary subscript assignment. */
private fun <K, V> Map<K, V>.setting(key: K, value: V?): Map<K, V> =
    if (value == null) this - key else this + (key to value)

/** Swift's `rounded()`: to the nearest integer, a half away from zero (Kotlin's `round` takes a half to even). */
internal fun swiftRounded(value: Double): Double {
    if (!value.isFinite()) return value
    val magnitude = abs(value)
    val whole = floor(magnitude)
    val rounded = if (magnitude - whole >= 0.5) whole + 1 else whole
    return rounded.withSign(value)
}
