package com.hoiekim.turnip.processing

import androidx.compose.runtime.compositionLocalOf
import androidx.media3.exoplayer.ExoPlayer
import com.hoiekim.turnip.foundation.CGRect

/** What Processing hands its success destination besides the result. */
data class ProcessingDestinationActions(
    /** Back to Home, skipping Processing. */
    val popToRoot: () -> Unit,
    /** Pops back to Processing and analyzes the video there, under the run's progress. */
    val analyze: () -> Unit,
)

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
