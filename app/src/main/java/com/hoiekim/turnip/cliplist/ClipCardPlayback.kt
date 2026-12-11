package com.hoiekim.turnip.cliplist

import android.content.Context
import android.graphics.Matrix
import android.provider.Settings
import androidx.annotation.OptIn
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.Size
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.MatrixTransformation
import androidx.media3.exoplayer.ExoPlayer
import com.hoiekim.turnip.clipeditor.ClipEditorViewModel
import com.hoiekim.turnip.clipeditor.FollowCrop
import com.hoiekim.turnip.foundation.AppEnvironment
import com.hoiekim.turnip.foundation.CGAffineTransform
import com.hoiekim.turnip.foundation.CMTime
import com.hoiekim.turnip.foundation.TimeInterval
import com.hoiekim.turnip.media.mayAutoplayVideoLoops
import com.hoiekim.turnip.trickdetection.ClipExportTransform
import com.hoiekim.turnip.trickdetection.NormalizedRect
import com.hoiekim.turnip.trickdetection.TrickWindow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.net.URI
import java.util.UUID
import kotlin.coroutines.resume

/**
 * One tile's inline loop, behind an interface so the lifecycle driving it is reachable without a decoder:
 * [ExoPlayerLoop] is the real thing, tests inject a fake.
 */
interface ClipLooping {
    /** The player the tile's video surface renders. */
    val player: Player

    fun play()

    fun pause()

    /**
     * Releases the loop and the decode pipeline behind it. Not reusable afterwards — a later start builds a fresh loop.
     */
    fun stop()

    /**
     * Waits until the loop holds the frame it starts on, before anything draws it. Returns at once for a loop with
     * nothing to wait for.
     */
    suspend fun cue() {}
}

/**
 * Where [ExoPlayerLoop]s get their players: decoders are expensive to set up, so a card that leaves hands its player
 * back for the next card rather than releasing it.
 */
interface ClipPlayerPool {
    /** A player with nothing loaded, on the main thread. */
    fun acquire(): ExoPlayer

    /** Takes back a player a loop is done with; it is stopped and cleared here. */
    fun release(player: ExoPlayer)
}

/** [ClipPlayerPool] keeping up to [capacity] idle players, created on demand. Main thread only. */
class ExoPlayerPool(
    private val context: () -> Context = { AppEnvironment.appContext },
    private val capacity: Int = 4,
) : ClipPlayerPool {
    private val idle = ArrayDeque<ExoPlayer>()

    override fun acquire(): ExoPlayer = idle.removeFirstOrNull() ?: ExoPlayer.Builder(context()).build()

    @OptIn(UnstableApi::class)
    override fun release(player: ExoPlayer) {
        player.stop()
        player.clearMediaItems()
        player.clearVideoSurface()
        player.setVideoEffects(emptyList())
        if (idle.size < capacity) idle.addLast(player) else player.release()
    }

    companion object {
        val shared: ExoPlayerPool by lazy { ExoPlayerPool() }
    }
}

/**
 * Loops one window of an asset forever and muted: a clipped media item over the window, repeated
 * (`AVPlayerLooper`'s counterpart).
 *
 * The first pass starts at the window's midpoint ([cue]), the frame the card's poster is decoded at
 * ([ClipThumbnailLoader]), and every pass after it at the window's start. The card shows its poster until the loop
 * has a frame, so a loop that began at the window's start would cut from the poster to a different picture the
 * moment it was ready — just after a page has slid in.
 *
 * [videoComposition] is set on the player as a video effect *before* it is prepared, as the iOS loop attaches its
 * composition to the template item before the looper reads it.
 */
@OptIn(UnstableApi::class)
class ExoPlayerLoop(
    asset: URI,
    geometry: ClipCardPlaybackGeometry,
    videoComposition: ClipExportTransform?,
    private val pool: ClipPlayerPool = ExoPlayerPool.shared,
) : ClipLooping {
    private val exoPlayer: ExoPlayer = pool.acquire()
    override val player: Player get() = exoPlayer
    private var isStopped = false

    /** Where the first pass starts: the poster's frame, from the window's start. */
    private val posterOffsetMs: Long

    init {
        val start = CMTime.of(geometry.window.startTime, 600)
        val end = CMTime.of(geometry.window.endTime, 600)
        posterOffsetMs =
            ((CMTime.of(ClipThumbnailLoader.posterTime(geometry.window), 600) - start).seconds * 1000).toLong()
        exoPlayer.volume = 0f
        exoPlayer.repeatMode = Player.REPEAT_MODE_ONE
        exoPlayer.setVideoEffects(listOfNotNull(videoComposition?.let { ClipCompositionEffect(it) }))
        exoPlayer.setMediaItem(
            MediaItem.Builder()
                .setUri(asset.toString())
                .setClippingConfiguration(
                    MediaItem.ClippingConfiguration.Builder()
                        .setStartPositionMs((start.seconds * 1000).toLong())
                        .setEndPositionMs((end.seconds * 1000).toLong())
                        .build(),
                )
                .build(),
        )
        exoPlayer.prepare()
    }

    /**
     * Waits for the item to be ready, then moves it alone to the poster's frame; every pass after it starts at the
     * window's start. Returns without seeking when the item fails or isn't ready within [cueTimeout], and the loop
     * then starts where it was.
     */
    override suspend fun cue() {
        val ready = withTimeoutOrNull(cueTimeout) { awaitSettledState() } ?: return
        if (ready != Player.STATE_READY || isStopped) return
        exoPlayer.seekTo(posterOffsetMs)
        withTimeoutOrNull(cueTimeout) { awaitSettledState() }
    }

    /** The player's state once it is no longer buffering: ready, ended, or idle after an error. */
    private suspend fun awaitSettledState(): Int {
        if (exoPlayer.playbackState != Player.STATE_BUFFERING) return exoPlayer.playbackState
        return suspendCancellableCoroutine { continuation ->
            val listener = object : Player.Listener {
                override fun onPlaybackStateChanged(playbackState: Int) {
                    if (playbackState == Player.STATE_BUFFERING) return
                    exoPlayer.removeListener(this)
                    if (continuation.isActive) continuation.resume(playbackState)
                }
            }
            exoPlayer.addListener(listener)
            continuation.invokeOnCancellation {
                AppEnvironment.appScope.launch(Dispatchers.Main) { exoPlayer.removeListener(listener) }
            }
        }
    }

    override fun play() {
        exoPlayer.play()
    }

    override fun pause() {
        exoPlayer.pause()
    }

    override fun stop() {
        if (isStopped) return
        isStopped = true
        exoPlayer.pause()
        pool.release(exoPlayer)
    }

    companion object {
        /**
         * How long [cue] waits for the item to be ready. An item whose range the file doesn't hold may never be
         * ([ClipCardPlayback]'s clamp), and a wait with no end would hold the card's build open for as long as the
         * card is up.
         */
        const val cueTimeout: Long = 3_000
    }
}

/**
 * A [ClipExportTransform] as a video effect: `AVVideoComposition`'s counterpart for a card's loop. The output is the
 * transform's render size, and each frame is drawn through the layer transform at its time — the ramps' slide for
 * a moving crop, as `setTransformRamp` draws it.
 *
 * The transform maps the upright frame's pixels (top-left origin, y-down) onto the render's; the effect works in
 * normalized device coordinates (y-up, -1...1), so the matrix converts in and out around it. Frame times are taken
 * as source times, which the ramps are timed in (`ClipListViewModel.videoComposition`).
 */
@OptIn(UnstableApi::class)
internal class ClipCompositionEffect(private val transform: ClipExportTransform) : MatrixTransformation {
    private var inputWidth = 1
    private var inputHeight = 1

    override fun configure(inputWidth: Int, inputHeight: Int): Size {
        this.inputWidth = inputWidth
        this.inputHeight = inputHeight
        return Size(transform.renderSize.width.toInt(), transform.renderSize.height.toInt())
    }

    override fun getMatrix(presentationTimeUs: Long): Matrix {
        val layer = layerTransform(transform, presentationTimeUs / 1_000_000.0)
        val outputWidth = transform.renderSize.width.toFloat()
        val outputHeight = transform.renderSize.height.toFloat()
        return Matrix().apply {
            // Into the input's pixels, through the layer transform, then out of the render's pixels.
            setValues(
                floatArrayOf(inputWidth / 2f, 0f, inputWidth / 2f, 0f, -inputHeight / 2f, inputHeight / 2f, 0f, 0f, 1f),
            )
            postConcat(Matrix().apply { setValues(layer.toValues()) })
            val toOutput = floatArrayOf(2f / outputWidth, 0f, -1f, 0f, -2f / outputHeight, 1f, 0f, 0f, 1f)
            postConcat(Matrix().apply { setValues(toOutput) })
        }
    }

    companion object {
        /**
         * The layer transform at [time]: inside a ramp, slid linearly from its start to its end; before the first,
         * the first's start; between or after ramps, the end of the last one passed;
         * [ClipExportTransform.layerTransform]
         * when there are none.
         */
        fun layerTransform(transform: ClipExportTransform, time: TimeInterval): CGAffineTransform {
            val ramps = transform.ramps
            if (ramps.isEmpty()) return transform.layerTransform
            var current = ramps.first().start
            for (ramp in ramps) {
                val start = ramp.timeRange.start.seconds
                val end = ramp.timeRange.end.seconds
                if (time < start) break
                if (time < end && end > start) {
                    val fraction = (time - start) / (end - start)
                    return interpolated(ramp.start, ramp.end, fraction)
                }
                current = ramp.end
            }
            return current
        }

        private fun interpolated(from: CGAffineTransform, to: CGAffineTransform, fraction: Double): CGAffineTransform {
            fun lerp(a: Double, b: Double) = a + (b - a) * fraction
            return CGAffineTransform(
                lerp(from.a, to.a),
                lerp(from.b, to.b),
                lerp(from.c, to.c),
                lerp(from.d, to.d),
                lerp(from.tx, to.tx),
                lerp(from.ty, to.ty),
            )
        }
    }
}

/**
 * Loads the composition a loop over this geometry has to render through. Takes the window as well as the framing: a
 * clip in Follow that has no follow crop of its own draws Auto follow's for the frames inside it.
 */
typealias LoadComposition = suspend (geometry: ClipCardPlaybackGeometry) -> ClipExportTransform?

/**
 * Loads the source asset's real duration, for clamping a window before it reaches the loop. `null` when it can't be
 * read — the window then builds unclamped.
 */
typealias LoadDuration = suspend () -> TimeInterval?

/** Builds a loop showing `geometry` of `asset` through `videoComposition`. */
typealias MakeLoop = (
    asset: URI,
    geometry: ClipCardPlaybackGeometry,
    videoComposition: ClipExportTransform?,
) -> ClipLooping

/**
 * The playback lifecycle of one clip card, a Clip List tile or a Name Clips page: builds the card's loop when it
 * should be running — or ahead of time, paused on its first frame, for the page beside the current one ([prepare]) —
 * pauses it while the editor or Name Clips covers the screen, releases it when the card leaves, and rebuilds it over
 * the new geometry when an editor commit changes the window or the framing.
 *
 * A class outside the composable rather than state in it, for two reasons. The system accessibility reads, the
 * composition load and the loop construction become injectable, which is what makes the accessibility fallback and
 * the rebuild assertable at all. And the suspension flag and the geometry read live: an effect's lambda can capture
 * values from an earlier composition than the one that produced the new value, so state read off the composable is
 * stale from inside it.
 *
 * Main-thread state, as the iOS class is `@MainActor`.
 */
class ClipCardPlayback(
    private val asset: URI,
    private val mayAutoplayLoops: () -> Boolean = ::systemMayAutoplayLoops,
    private val loadComposition: LoadComposition,
    private val loadDuration: LoadDuration = { null },
    private val makeLoop: MakeLoop = { asset, geometry, composition -> ExoPlayerLoop(asset, geometry, composition) },
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
) {
    /** The mounted loop, or `null` when the tile has none — it then shows only its static poster thumbnail. */
    var loop: ClipLooping? by mutableStateOf(null)
        private set

    /**
     * The build currently in flight, or `null` when none is. A caller arriving mid-build never needs it — it either
     * joins the slot or replaces it — but observing the built loop does, since the composition load defers it past
     * the call that asked for it.
     */
    var buildTask: Job? = null
        private set

    private var isSuspended = false

    /**
     * Whether a loop built while the card is suspended is kept, paused: true once [prepare] asks for one, false once
     * [start] does. Read when a build finishes rather than when it starts, so a card swiped away mid-build keeps what
     * it was building.
     */
    private var keepsLoopWhileSuspended = false
    private var geometry: ClipCardPlaybackGeometry? = null

    /** The geometry [loop] is actually built to show, or `null` while there is no loop. */
    private var loopGeometry: ClipCardPlaybackGeometry? = null

    /**
     * The geometry a build is in flight for, so a second call for the SAME target that lands before the first one's
     * loop exists joins it instead of racing a duplicate build.
     */
    private var buildingGeometry: ClipCardPlaybackGeometry? = null

    /**
     * Identifies which attempt currently owns [buildingGeometry]'s slot. That value alone can't tell two attempts for
     * the same target apart — equality would let a cancelled attempt that unwinds after a later one re-claimed the
     * identical target (scroll off mid-load, then back on) clear the live attempt's claim instead of its own.
     */
    private var buildToken: UUID? = null

    /**
     * Adopts the tile's current geometry and suspension state, then starts its loop. Safe to call repeatedly — an
     * already-built loop matching the target is just resumed.
     */
    fun start(geometry: ClipCardPlaybackGeometry, isSuspended: Boolean) {
        this.geometry = geometry
        this.isSuspended = isSuspended
        keepsLoopWhileSuspended = false
        resume()
    }

    /**
     * Builds the loop for [geometry] without playing it, so a card that is about to become the one on screen already
     * shows its first frame through its own player — the frame and tone it will play — instead of a poster that cuts
     * to the video once it starts. Leaves the card suspended; `setSuspended(false)` plays it.
     */
    fun prepare(geometry: ClipCardPlaybackGeometry) {
        this.geometry = geometry
        isSuspended = true
        keepsLoopWhileSuspended = true
        if (!mayAutoplayLoops()) return
        loop?.pause()
        build(geometry)
    }

    /**
     * Releases the tile's decoder entirely rather than just pausing, so a tile scrolled far off-screen doesn't keep a
     * decode pipeline open behind ones that are visible. Also cancels a build still in flight, so a tile that goes
     * away mid-load never assigns a loop after the fact.
     */
    fun teardown() {
        buildTask?.cancel()
        buildTask = null
        buildingGeometry = null
        buildToken = null
        loop?.stop()
        loop = null
        loopGeometry = null
    }

    /**
     * Pauses while the editor covers the grid, and resumes when it closes. A pause keeps the loop mounted: the tile is
     * still on screen and comes straight back.
     */
    fun setSuspended(suspended: Boolean) {
        isSuspended = suspended
        if (suspended) {
            loop?.pause()
        } else {
            resume()
        }
    }

    /**
     * Re-evaluates the accessibility gate after either setting changed, or after the app returned to the foreground
     * with one flipped while it was backgrounded. The gate is otherwise only read when a caller comes in, so without
     * this a mounted tile keeps looping until something else re-drives it — and changing either setting requires
     * leaving the app, so the flip always lands while the tile is mounted and unsuspended (#198). A flip against
     * looping pauses the loop (it stays mounted, like a suspension, so flipping the setting back resumes it); a flip
     * back to allowing loops resumes.
     */
    fun accessibilitySettingsChanged() {
        if (!mayAutoplayLoops()) {
            loop?.pause()
            return
        }
        resume()
    }

    /**
     * Rebuilds the loop over [window]. The grid keys its tiles by clip id, so an editor commit reuses this same tile —
     * and, without the rebuild, its loop would keep playing the pre-edit range forever. Tears the old loop down
     * eagerly rather than at the next resume, which releases the decoder for a range nothing will play again straight
     * away.
     *
     * Carries the framing from the geometry already stored rather than taking it from the caller, whose captured
     * state can predate the commit that changed the window. Nothing is stored before the first [start], and there is
     * no loop to rebuild then either — that path arrives with the whole geometry.
     */
    fun windowChanged(window: TrickWindow) {
        val current = geometry ?: return
        geometry = ClipCardPlaybackGeometry(window, current.cropRect, current.followCrop, current.personID)
        teardown()
        resume()
    }

    /**
     * The gates on playback: either accessibility setting set against looping rules out auto-playing loops entirely
     * (`docs/ACCESSIBILITY.md`'s Clip List checklist — the tile shows its static poster instead), and a covered grid
     * shouldn't be decoding behind the editor.
     *
     * Rebuilds a loop whose geometry no longer matches rather than assuming the caller that moved it also tore the
     * loop down, so a geometry that arrives by any other path still can't leave the pre-edit range or framing looping
     * indefinitely.
     *
     * The composition load re-checks suspension and the accessibility gate before assigning, so the editor opening
     * mid-load can't leave a tile playing behind the cover — [setSuspended] only pauses an already-built loop — and a
     * setting flipped mid-load can't leave one playing against it either.
     */
    private fun resume() {
        val target = geometry ?: return
        if (!mayAutoplayLoops() || isSuspended) return
        build(target)
    }

    /**
     * Makes sure a loop over [target] is mounted or building, and plays it once the card isn't suspended. A build a
     * suspension overtakes assigns its loop paused for a prepared card and nothing for one that was started
     * ([keepsLoopWhileSuspended]).
     */
    private fun build(target: ClipCardPlaybackGeometry) {
        if (clipCardPlaybackNeedsRebuild(builtFor = loopGeometry, target = target)) {
            teardown()
        }
        loop?.let { loop ->
            if (!isSuspended) loop.play()
            return
        }
        if (buildingGeometry == target) return
        // A different target replaces whatever was building — without this, the loser of the race could still
        // finish, get recorded into `loopGeometry`, and mask the rebuild the winner's target needs.
        buildTask?.cancel()
        buildingGeometry = target
        val token = UUID.randomUUID()
        buildToken = token
        buildTask = scope.launch {
            val (composition, duration) = try {
                coroutineScope {
                    val compositionLoad = async { loadComposition(target) }
                    val durationLoad = async { loadDuration() }
                    compositionLoad.await() to durationLoad.await()
                }
            } catch (e: CancellationException) {
                releaseBuildSlot(token)
                throw e
            }
            // Both loads are awaited before this check, not between them: a suspension point after the check would
            // let a teardown/suspend that lands during the second await slip past it, assigning a loop behind the
            // editor's cover. The gate is re-checked here too: a setting flipped while the build was in flight must
            // not leave a loop playing against it (#198) — the settings handler only pauses a loop that already
            // exists.
            if (!currentCoroutineContext().isActive || !mayAutoplayLoops() ||
                !(keepsLoopWhileSuspended || !isSuspended)
            ) {
                releaseBuildSlot(token)
                return@launch
            }
            val clamped = clampedForLoop(target, duration)
            val built = makeLoop(asset, clamped, composition)
            // On the frame it starts on before the card's surface is given it, so the surface's first frame is the
            // poster's (`ExoPlayerLoop.cue`). The same checks again after it: the wait is a suspension point a
            // teardown or a suspension can land in.
            try {
                built.cue()
            } catch (e: CancellationException) {
                built.stop()
                releaseBuildSlot(token)
                throw e
            }
            if (!currentCoroutineContext().isActive || !mayAutoplayLoops() ||
                !(keepsLoopWhileSuspended || !isSuspended)
            ) {
                built.stop()
                releaseBuildSlot(token)
                return@launch
            }
            loop = built
            loopGeometry = target
            releaseBuildSlot(token)
            // A prepared card that became the current one while it built plays straight away.
            if (!isSuspended) built.play()
        }
    }

    /**
     * Clears the in-flight slot only if [token] still owns it: a later attempt for the identical target may already
     * have re-claimed it.
     */
    private fun releaseBuildSlot(token: UUID) {
        if (buildToken != token) return
        buildingGeometry = null
        buildToken = null
        buildTask = null
    }

    private companion object {
        /**
         * Clamps [target]'s window into `[0, duration]` right before it reaches the loop. The detector's trailing
         * buffer can leave a trick window's `endTime` past the asset's real duration (`TrickWindowDetector`'s own doc
         * comment), most often on the LAST detected trick, whose landing tends to sit closest to when recording
         * stopped. A loop over a range past the asset's duration never surfaces an error — it just never plays, so
         * the tile is stuck showing its poster forever. `loopGeometry` still records the unclamped [target]: the
         * rebuild check compares against what the item actually carries, not what got built. Reuses
         * `ClipEditorViewModel.clamped(window, duration)` rather than re-deriving the same bound a third time — the
         * export path clamps this exact overshoot too (`ClipExporter.trimmedRange`).
         */
        fun clampedForLoop(target: ClipCardPlaybackGeometry, duration: TimeInterval?): ClipCardPlaybackGeometry {
            if (duration == null) return target
            val clampedWindow = ClipEditorViewModel.clamped(target.window, duration)
            if (clampedWindow == target.window) return target
            return ClipCardPlaybackGeometry(clampedWindow, target.cropRect, target.followCrop, target.personID)
        }
    }
}

/**
 * The system's gate on auto-playing loops. Android has no video-autoplay setting, so only Remove animations
 * (an animator duration scale of zero, Reduce Motion's counterpart) rules them out.
 */
fun systemMayAutoplayLoops(): Boolean {
    val scale = try {
        Settings.Global.getFloat(
            AppEnvironment.appContext.contentResolver,
            Settings.Global.ANIMATOR_DURATION_SCALE,
            1f,
        )
    } catch (_: Exception) {
        1f
    }
    return mayAutoplayVideoLoops(isVideoAutoplayEnabled = true, isReduceMotionEnabled = scale == 0f)
}

/**
 * Everything a tile's live loop needs to play the right range with the right framing: a window change alone needs a
 * rebuild (a different clipped range), and so does a crop-rect or follow-crop change alone (a different
 * composition) — an editor commit can change any subset of them. A clip without a follow crop of its own draws Auto
 * follow's for [window].
 */
data class ClipCardPlaybackGeometry(
    val window: TrickWindow,
    val cropRect: NormalizedRect,
    val followCrop: FollowCrop? = null,
    /** The item's `personID`: which person's frames a follow crop fitted here reads. */
    val personID: Int? = null,
)

/**
 * Whether a mounted loop has to be replaced to show [target]: [builtFor] is `null` when there is no loop yet, which
 * is nothing to rebuild. A plain value comparison, so the rule holds where a loop can't be constructed at all.
 */
fun clipCardPlaybackNeedsRebuild(builtFor: ClipCardPlaybackGeometry?, target: ClipCardPlaybackGeometry): Boolean {
    if (builtFor == null) return false
    return builtFor != target
}
