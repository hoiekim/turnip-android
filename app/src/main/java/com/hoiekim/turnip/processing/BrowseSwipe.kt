package com.hoiekim.turnip.processing

import androidx.compose.animation.core.AnimationSpec
import com.hoiekim.turnip.foundation.CGFloat
import kotlin.math.abs

/**
 * The geometry behind Processing's swipe-to-browse: how far the page follows the finger while a drag is in
 * progress, and which neighbor — if any — letting go commits to. Kept out of the view so the distances and the
 * resistance at either end of the grid are exercised without a running gesture. The gesture itself lives with
 * `ProcessingView`.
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
