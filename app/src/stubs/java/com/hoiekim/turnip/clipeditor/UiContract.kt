package com.hoiekim.turnip.clipeditor

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.hoiekim.turnip.foundation.CGFloat
import com.hoiekim.turnip.foundation.CGRect
import com.hoiekim.turnip.foundation.CGSize
import com.hoiekim.turnip.media.VideoTrackGeometry

// UI contract (wave 2): the clipeditor-ui part replaces these with the real composables, same signatures.

/**
 * [dismissGesture]: Swift's `AnyGesture<DragGesture.Value>?`, a pointer-input [Modifier] the presenting container
 * builds; the editor applies it to the strip above the crop marker. [onDismiss]: `@Environment(\.dismiss)`.
 */
@Composable
fun ClipEditorView(
    source: ClipEditorSource,
    onCommit: (ClipEditorResult) -> Unit,
    onRequestClose: (() -> Unit)? = null,
    dismissGesture: Modifier? = null,
    onDismiss: () -> Unit = {},
    modifier: Modifier = Modifier,
): Unit = TODO("stub")

@Composable
fun ClipEditorView(
    viewModel: ClipEditorViewModel,
    onCommit: (ClipEditorResult) -> Unit,
    onRequestClose: (() -> Unit)? = null,
    dismissGesture: Modifier? = null,
    onDismiss: () -> Unit = {},
    modifier: Modifier = Modifier,
): Unit = TODO("stub")

/** [geometry]: Swift's `(videoSize: CGSize, cropRect: CGRect)?`. [gestureRotation]: radians (Swift's `Angle`). */
@Composable
fun ClipEditorVideoSurface(
    frames: PreviewFrames,
    track: VideoTrackGeometry?,
    geometry: Pair<CGSize, CGRect>?,
    marker: CGRect,
    pan: PreviewPanBlend,
    gestureScale: CGFloat = 1.0,
    gestureRotation: Double = 0.0,
    gestureOffset: CGSize = CGSize.zero,
    onReadyForDisplay: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
): Unit = TODO("stub")
