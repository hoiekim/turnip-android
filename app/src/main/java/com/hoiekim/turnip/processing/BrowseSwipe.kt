package com.hoiekim.turnip.processing

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import com.hoiekim.turnip.foundation.CGFloat
import com.hoiekim.turnip.foundation.TimeInterval
import kotlinx.coroutines.flow.collectLatest
import kotlin.math.abs

/**
 * The geometry behind Processing's swipe-to-browse: how far the page follows the finger while a drag is in
 * progress, and which neighbor — if any — letting go commits to. Kept out of the view so the distances and the
 * resistance at either end of the grid are exercised without a running gesture. The gesture itself lives with
 * `ProcessingView`; the settle's animated half is [rememberSettledValue] below.
 */
object BrowseSwipe {
    /**
     * Which neighbor in Home's grid order a drag reaches. Dragging right moves the page right, which reads as
     * uncovering the video before this one; dragging left, the one after.
     */
    enum class Direction {
        previous,
        next,
    }

    /** How far a drag must travel, in dp, before letting go browses rather than springing back. */
    const val commitDistance: CGFloat = 60.0

    /**
     * How far a drag's projected end must reach for a quick flick that lifts short of [commitDistance] to browse
     * anyway — the pager feel, where a fast short swipe turns the page and only a slow, short one is a change of
     * mind.
     */
    const val flickDistance: CGFloat = 200.0

    /**
     * The fraction of the finger's travel the page follows when there is no neighbor that way — enough that the
     * drag is visibly seen, short enough that it doesn't promise a video that isn't there.
     */
    const val endOfGridResistance: CGFloat = 0.25

    /** The page's horizontal offset partway through a drag that has moved [translation]. */
    fun pageOffset(translation: CGFloat, hasPrevious: Boolean, hasNext: Boolean): CGFloat {
        val direction = direction(translation)
        if (direction == null || isAvailable(direction, hasPrevious, hasNext)) return translation
        return translation * endOfGridResistance
    }

    /**
     * The neighbor a drag of [translation] lands on once the finger lifts — null when it fell short of
     * [commitDistance] without a flick carrying [predictedTranslation] (where the drag would have ended had it kept
     * its speed) past [flickDistance] the same way, or when there is no video that way.
     */
    fun commit(
        translation: CGFloat,
        predictedTranslation: CGFloat? = null,
        hasPrevious: Boolean,
        hasNext: Boolean,
    ): Direction? {
        val direction = direction(translation) ?: return null
        if (!isAvailable(direction, hasPrevious, hasNext)) return null
        if (abs(translation) >= commitDistance) {
            return direction
        }
        val predicted = predictedTranslation ?: translation
        if (direction(predicted) != direction || abs(predicted) < flickDistance) {
            return null
        }
        return direction
    }

    /**
     * How far ahead of the finger, in seconds of its current speed, a drag's projected end lies: SwiftUI's
     * `DragGesture.Value.predictedEndTranslation`, which Compose has no counterpart of. The pointer's velocity comes
     * from Compose's `VelocityTracker` (recent samples only, so a finger that stopped before lifting projects
     * nowhere, as on iOS); this is the look-ahead SwiftUI's prediction applies to it.
     */
    const val projectionTime: TimeInterval = 0.25

    /**
     * Where a drag that has moved [translation] (dp) at [velocity] (dp per second) would end had it kept its speed —
     * the `predictedTranslation` [commit] and the dismiss checks read.
     */
    fun predictedEndTranslation(translation: CGFloat, velocity: CGFloat): CGFloat =
        translation + velocity * projectionTime

    private fun direction(translation: CGFloat): Direction? {
        if (translation > 0) return Direction.previous
        if (translation < 0) return Direction.next
        return null
    }

    private fun isAvailable(direction: Direction, hasPrevious: Boolean, hasNext: Boolean): Boolean = when (direction) {
        Direction.previous -> hasPrevious
        Direction.next -> hasNext
    }

    /**
     * The slide that settles a swiped page once the finger lifts — onto the neighbor it turned to, or back to
     * rest. Compose has no `withAnimation`: the paged view animates its offset with [animation] whenever the settle
     * changes, keyed on the settle itself, so the last move's unanimated write and the settle landing in the same
     * frame still animate rather than cut.
     *
     * A value: [play] returns the next settle rather than mutating this one.
     */
    data class Settle(
        val animation: AnimationSpec<Float>? = null,
        /** Bumped by every settle, so one with the same curve as the last still reads as a change. */
        private val count: Int = 0,
    ) {
        /** Makes [change] as a settle with [animation], and returns the settle that marks it. */
        fun play(animation: AnimationSpec<Float>, change: () -> Unit): Settle {
            change()
            return Settle(animation, count + 1)
        }
    }
}

/**
 * SwiftUI's `View.animation(for: settle)`, the half of a settle a composable plays: the value a swiped page draws at,
 * from [value] (the page's `dragTranslation`) and [settle].
 *
 * While a drag moves the page, the value is drawn as it is — no animation, and no frame of lag behind the finger.
 * When a settle changes it, the page animates there with the settle's animation, from wherever it was drawn: even
 * when the finger lifts in the same frame as its last move, so the drag's final unanimated write and the settle
 * arrive together, the settle still animates rather than cutting to where it lands. A drag move arriving mid-settle
 * cuts the animation short, as an unanimated write does on iOS.
 *
 * Read the returned function in a layout or draw block (`Modifier.offset { }`), so the page moves without
 * recomposing.
 */
@Composable
fun rememberSettledValue(value: () -> Float, settle: () -> BrowseSwipe.Settle): () -> Float {
    val state = remember { SettledValue(value(), settle()) }
    LaunchedEffect(state) {
        snapshotFlow { value() to settle() }.collectLatest { (target, next) -> state.update(target, next) }
    }
    return remember(state) { { state.current(value(), settle()) } }
}

/** [rememberSettledValue]'s bookkeeping: the settle last played, and the value drawn before it. */
private class SettledValue(initialValue: Float, private var played: BrowseSwipe.Settle) {
    private val animatable = Animatable(initialValue)
    private var isAnimating by mutableStateOf(false)

    /** Where the page was last drawn outside a settle's animation, or where an interrupted one left it. */
    private var lastValue by mutableFloatStateOf(initialValue)

    fun current(value: Float, settle: BrowseSwipe.Settle): Float = when {
        isAnimating -> animatable.value
        // A settle played but not yet picked up: hold the page where it was, rather than drawing it where the
        // settle lands for a frame before animating it there.
        settle != played -> lastValue
        else -> value
    }

    suspend fun update(target: Float, settle: BrowseSwipe.Settle) {
        val animation = settle.animation
        if (settle == played || animation == null) {
            played = settle
            lastValue = target
            return
        }
        val from = if (isAnimating) animatable.value else lastValue
        played = settle
        isAnimating = true
        try {
            animatable.snapTo(from)
            animatable.animateTo(target, animation)
        } finally {
            lastValue = animatable.value
            isAnimating = false
        }
    }
}
