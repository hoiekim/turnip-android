package com.hoiekim.turnip.clipeditor

import androidx.compose.runtime.compositionLocalOf
import com.hoiekim.turnip.foundation.CGRect

/**
 * `ClipEditorCropMarkerFramePreferenceKey`: the editor's crop marker, in window coordinates in dp, reported outward to
 * the container that presents the editor (`ClipExpansionContainer`), which flies the clip's card into it. Only
 * non-zero frames are reported.
 */
val LocalClipEditorCropMarkerFrameReporter = compositionLocalOf<(CGRect) -> Unit> { {} }
