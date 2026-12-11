package com.hoiekim.turnip.processing

import androidx.compose.runtime.compositionLocalOf
import androidx.media3.exoplayer.ExoPlayer
import com.hoiekim.turnip.foundation.CGFloat
import com.hoiekim.turnip.foundation.CGRect

/** What Processing hands its success destination besides the result. */
data class ProcessingDestinationActions(
    /** Back to Home, skipping Processing. */
    val popToRoot: () -> Unit,
    /** Pops back to Processing and analyzes the video there, under the run's progress. */
    val analyze: () -> Unit,
)

/** `ProcessingView`'s nested types and statics, beside `@Composable fun ProcessingView` (docs/PORTING.md §5). */
object ProcessingView {
    /**
     * The drag-to-dismiss hooks a presenting container hands Processing, which owns the one drag on its page that
     * also browses and scrubs: [onChanged] with the vertical translation in dp, [onEnded] with the translation and the
     * predicted end translation, returning whether the container dismissed, [onCancelled] when the drag is abandoned.
     */
    data class DismissGestureHooks(
        val onChanged: (CGFloat) -> Unit,
        val onEnded: (translation: CGFloat, predictedTranslation: CGFloat) -> Boolean,
        val onCancelled: () -> Unit,
    )
}

/**
 * `ProcessingPlayerPreferenceKey`: Processing's stage reports its player outward, so a Photos-style expansion transition
 * can render the same player in its flying card (`HomeExpansionContainer`). SwiftUI preferences flow up the tree; here
 * the container provides the callback and Processing calls it with its player, never with null once it has one (the
 * key reduces to the latest non-nil value).
 */
val LocalProcessingPlayerReporter = compositionLocalOf<(ExoPlayer?) -> Unit> { {} }

/**
 * `ProcessingVideoFramePreferenceKey`: the stage's own letterboxed video rect, in window coordinates in dp, reported
 * outward. Only non-zero frames are reported (the key reduces to the latest non-zero value).
 */
val LocalProcessingVideoFrameReporter = compositionLocalOf<(CGRect) -> Unit> { {} }
