package com.hoiekim.turnip.media

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.SeekParameters
import com.hoiekim.turnip.designsystem.*
import com.hoiekim.turnip.foundation.CGSize
import com.hoiekim.turnip.foundation.TimeInterval
import com.hoiekim.turnip.home.*
import kotlinx.coroutines.delay
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToLong

/**
 * A thin playback bar for a bare [ExoPlayer] surface: play/pause, a draggable scrub track, and a mute toggle. Pairs
 * with [BareVideoPlayerView], which has no transport controls of its own (`docs/UIUX.md` § "Processing"). Fills the
 * width it's offered.
 *
 * [onScrubbingChanged] reports every scrub start and end to the caller — `ProcessingView` uses it to keep its own
 * swipe-to-browse gesture from also acting on a drag that's scrubbing this track.
 */
@Suppress("ModifierParameter") // The UI contract's fixed order: the Swift init's parameters, then modifier.
@Composable
fun VideoScrubBar(
    player: ExoPlayer,
    onScrubbingChanged: ((Boolean) -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    var isPlaying by remember { mutableStateOf(false) }
    var isMuted by remember { mutableStateOf(false) }
    var duration by remember { mutableDoubleStateOf(0.0) }
    var currentTime by remember { mutableDoubleStateOf(0.0) }
    val scrub = remember { ScrubState() }
    val reportScrubbing by rememberUpdatedState(onScrubbingChanged)

    DisposableEffect(player) {
        isMuted = player.volume == 0f
        isPlaying = player.playWhenReady
        // Reaching the end stops the player rather than looping on its own — restart it from the top, gallery-app
        // style, instead of leaving the last frame frozen.
        val listener = object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState != Player.STATE_ENDED) return
                player.seek(0.0, SeekParameters.EXACT)
                player.play()
                isPlaying = true
            }
        }
        player.addListener(listener)
        onDispose { player.removeListener(listener) }
    }
    LaunchedEffect(player) {
        // The periodic time observer: duration isn't known until the item loads, so this polls it alongside the
        // current time rather than watching the player's state separately.
        while (true) {
            val milliseconds = player.duration
            duration = if (milliseconds == C.TIME_UNSET || milliseconds <= 0) 0.0 else milliseconds / 1000.0
            if (!scrub.isScrubbing) currentTime = player.currentPosition / 1000.0
            delay(VideoScrubBar.TIME_OBSERVER_INTERVAL_MILLIS)
        }
    }

    fun seek(time: TimeInterval) = player.seek(time, SeekParameters.EXACT)

    PlaybackControlsPill(modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            PlayPauseButton(isPlaying = isPlaying) {
                isPlaying = !isPlaying
                if (isPlaying) player.play() else player.pause()
            }
            val positionDescription = VideoDurationFormatter.accessibilityString(currentTime)
            Box(
                Modifier
                    .weight(1f)
                    .height(VideoScrubBar.trackHeight)
                    // Past the 3 dp visual track to the touch-target floor, vertically only: sideways it would reach
                    // over the Play/Pause glyph 12 dp away and take its taps as scrubs. The framework grows the
                    // pointer input below; this states the floor where iOS does.
                    .touchTarget(insetBy = 21.dp, axes = setOf(Orientation.Vertical))
                    // A drag surface a listener can also step through: TalkBack's adjust moves playback a second
                    // either way, as VoiceOver's adjustable action does.
                    .semantics {
                        contentDescription = "Playback position"
                        stateDescription = positionDescription
                        progressBarRangeInfo = ProgressBarRangeInfo(
                            current = currentTime.toFloat(),
                            range = 0f..max(duration, 0.0).toFloat(),
                        )
                        setProgress { target ->
                            currentTime = VideoScrubBar.adjustedTime(currentTime, target > currentTime, duration)
                            seek(currentTime)
                            true
                        }
                    }
                    .testTag("playback-position")
                    // Starts on the touch-down itself (SwiftUI's 0 pt minimum distance), well ahead of
                    // `ProcessingView`'s swipe, which waits for 20 dp of travel: that is what lets
                    // `onScrubbingChanged(true)` reach it before its gesture would otherwise act. Consumes what it
                    // handles, so nothing else under the finger acts on the drag either.
                    .pointerInput(player) {
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            down.consume()
                            scrub.isScrubbing = true
                            // Whether the player was actually playing the instant the scrub began, not the possibly
                            // stale `isPlaying`, so letting go resumes only when it should.
                            scrub.wasPlayingBeforeScrub = player.playWhenReady
                            if (scrub.wasPlayingBeforeScrub) {
                                player.pause()
                                isPlaying = false
                            }
                            scrub.dragStartTime = currentTime
                            reportScrubbing?.invoke(true)
                            fun update(translation: Offset, viewport: IntSize) {
                                val start = scrub.dragStartTime ?: return
                                currentTime = VideoScrubBar.scrubTime(
                                    dragStartTime = start,
                                    translation = CGSize(translation.x.toDouble(), translation.y.toDouble()),
                                    viewportSize = CGSize(viewport.width.toDouble(), viewport.height.toDouble()),
                                    duration = duration,
                                )
                                seek(currentTime)
                            }
                            try {
                                update(Offset.Zero, size)
                                while (true) {
                                    val event = awaitPointerEvent()
                                    val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                    if (!change.pressed) {
                                        change.consume()
                                        break
                                    }
                                    update(change.position - down.position, size)
                                    change.consume()
                                }
                            } finally {
                                scrub.isScrubbing = false
                                scrub.dragStartTime = null
                                if (scrub.wasPlayingBeforeScrub) {
                                    player.play()
                                    isPlaying = true
                                }
                                reportScrubbing?.invoke(false)
                            }
                        }
                    }
                    .drawBehind {
                        val radius = CornerRadius(size.height / 2)
                        drawRoundRect(Color.White.copy(alpha = 0.3f), cornerRadius = radius)
                        val fraction = VideoScrubBar.fraction(currentTime, duration).toFloat()
                        drawRoundRect(
                            Color.White,
                            size = Size(size.width * fraction, size.height),
                            cornerRadius = radius,
                        )
                    },
            )
            MuteButton(isMuted = isMuted) {
                isMuted = !isMuted
                player.volume = if (isMuted) 0f else 1f
            }
        }
    }
}

/** [VideoScrubBar]'s statics and its stand-in, beside the composable (docs/PORTING.md §5). */
object VideoScrubBar {
    internal val trackHeight: Dp = 3.dp

    /** How often the bar reads the player's position: AVFoundation's periodic time observer interval, 0.1 s. */
    internal const val TIME_OBSERVER_INTERVAL_MILLIS = 100L

    /**
     * The time a scrub that began at [dragStartTime] has reached after moving [translation] across a track
     * [viewportSize] big: computed relative to where playback stood when the drag began rather than by accumulating
     * each move's delta onto the last (`docs/SCRUB_DESIGN.md` "Gesture State") — that would compound floating-point
     * error and feed back into itself as each seek lands slightly off. Clamped to the video. Both sizes in the same
     * unit; the calculator only reads their ratio.
     */
    fun scrubTime(
        dragStartTime: TimeInterval,
        translation: CGSize,
        viewportSize: CGSize,
        duration: TimeInterval,
    ): TimeInterval {
        val result = ScrubCalculator.calculate(translation = translation, viewportSize = viewportSize)
        val newTime = dragStartTime + result.timelineDelta / 2 * duration
        return min(max(newTime, 0.0), duration)
    }

    /** How much of the track is filled: the played share of the video, 0 until its duration is known. */
    fun fraction(currentTime: TimeInterval, duration: TimeInterval): Double =
        if (duration > 0) min(max(currentTime / duration, 0.0), 1.0) else 0.0

    /** One step of the track's adjustable action: a second later ([increment]) or earlier, within the video. */
    fun adjustedTime(currentTime: TimeInterval, increment: Boolean, duration: TimeInterval): TimeInterval {
        val step: TimeInterval = if (increment) 1.0 else -1.0
        return min(max(currentTime + step, 0.0), duration)
    }

    /**
     * The bar's resting look with no player behind it — playing, nothing scrubbed, unmuted, exactly as a freshly
     * arrived video's real bar first draws. For a page that stands in for a screen not yet there (Processing's
     * neighbor pages mid-swipe), so the real bar replaces it in place with no visible change. Inert by construction:
     * the buttons do nothing, and the caller keeps it from taking touches and out of the accessibility tree.
     */
    @Composable
    fun Placeholder(modifier: Modifier = Modifier) {
        PlaybackControlsPill(modifier.fillMaxWidth()) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                PlayPauseButton(isPlaying = true) {}
                Box(
                    Modifier
                        .weight(1f)
                        .height(trackHeight)
                        .background(Color.White.copy(alpha = 0.3f), CircleShape),
                )
                MuteButton(isMuted = false) {}
            }
        }
    }
}

/**
 * The drag's own bookkeeping, read and written by the gesture and the time observer but never drawn: whether a scrub
 * is in progress, whether playback was running when it began, and `currentTime` as of the drag's first touch.
 */
private class ScrubState {
    var isScrubbing = false
    var wasPlayingBeforeScrub = false
    var dragStartTime: TimeInterval? = null
}

/**
 * Seeks to [time] (seconds) with [parameters] — exact, or within a tolerance — leaving the player's own seek
 * parameters as they were: they are read when the seek is processed, in order, so restoring them straight after
 * leaves this seek with [parameters].
 */
internal fun ExoPlayer.seek(time: TimeInterval, parameters: SeekParameters) {
    val previous = seekParameters
    setSeekParameters(parameters)
    seekTo((time * 1000).roundToLong().coerceAtLeast(0))
    setSeekParameters(previous)
}
