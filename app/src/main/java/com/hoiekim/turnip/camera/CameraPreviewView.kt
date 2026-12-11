package com.hoiekim.turnip.camera

import android.util.Size
import android.view.View
import androidx.camera.core.Preview
import androidx.camera.view.PreviewView
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.rotateRad
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Observer
import com.hoiekim.turnip.designsystem.AnimationCurve
import com.hoiekim.turnip.designsystem.TurnipTheme
import com.hoiekim.turnip.foundation.CGFloat
import com.hoiekim.turnip.foundation.CGPoint
import com.hoiekim.turnip.foundation.CGRect
import com.hoiekim.turnip.foundation.CGSize
import com.hoiekim.turnip.foundation.TimeInterval
import com.hoiekim.turnip.livepose.LivePoseKeypointRotation
import com.hoiekim.turnip.livepose.LivePoseOverlayGeometry
import com.hoiekim.turnip.pose.PoseKeypoint
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.min

/**
 * The camera preview — CameraX's [PreviewView], wired to the session's preview use case — with the live pose skeleton
 * drawn over it while recording.
 *
 * iOS asks its preview layer where a capture-device point lands on screen (`layerPointConverted`), which folds in the
 * connection's rotation, the front camera's mirroring and the aspect-fit letterbox. [PreviewView] answers none of
 * that publicly, so this view lays the picture out itself from the same three inputs — the preview buffer's size (read
 * off the surface request CameraX makes), the session's rotation ([CameraCaptureSession.movieRotationDegrees], which
 * the preview shares) and [isMirrored] — and draws the skeleton, the grid and the level in that one frame
 * ([CameraPreviewView.pictureRect], [CameraPreviewView.viewPoint]). The skeleton's capture-device coordinates are the
 * live-pose analysis frame's, normalized; the analysis and the preview are both 16:9 crops of the same sensor, so the
 * same normalized point is the same spot in both.
 *
 * The video is aspect-fit and pinned to the top of the view rather than centered, so all of the letterbox falls below
 * the picture, behind the bottom controls: the [PreviewView] is laid out exactly over the picture's frame.
 *
 * Over the picture, as the system camera draws them: a grid of thirds, and at its center a level, a line along the real
 * horizon between two short marks fixed to the screen, which joins them and turns yellow when the phone is level
 * ([CameraLevel]). Both are drawn here for the same reason the skeleton is: only this view knows where the picture
 * sits.
 *
 * The preview stays fully transparent — showing the black behind it — until CameraX reports it streaming, then fades in
 * once. Left to itself it would show black and then live video on every visit to the camera.
 *
 * [isMirrored] is the one input iOS's layer reads off the session itself: whether the picture shows the front camera,
 * which CameraX's preview mirrors as a selfie view.
 */
@Composable
fun CameraPreviewView(
    session: CameraCaptureSession,
    modifier: Modifier = Modifier,
    /**
     * False while the session is stopped or stopping. Hides the preview at once so a stale frame never shows; the next
     * frames the preview renders fade it back in.
     */
    isLive: Boolean = true,
    /**
     * In capture-device coordinates (the unrotated sensor picture, 0...1), one skeleton per person. Empty hides them.
     */
    poseSkeletons: List<List<PoseKeypoint>> = emptyList(),
    /** Where the level indicator's readings come from; `null` shows the grid alone. */
    levelMonitor: CameraLevelMonitor? = null,
    isMirrored: Boolean = false,
) {
    var previewView by remember { mutableStateOf<PreviewView?>(null) }
    // The preview buffer's size, from the request CameraX makes for its surface: the picture's aspect ratio.
    var bufferSize by remember { mutableStateOf<Size?>(null) }
    var isStreaming by remember { mutableStateOf(false) }

    val view = previewView
    if (view != null) {
        DisposableEffect(session, view) {
            val inner = view.surfaceProvider
            val provider = Preview.SurfaceProvider { request ->
                bufferSize = request.resolution
                inner.onSurfaceRequested(request)
            }
            session.previewSurfaceProvider = provider
            onDispose {
                // A camera opened again meanwhile has handed the session its own preview: leave that one alone.
                if (session.previewSurfaceProvider === provider) session.previewSurfaceProvider = null
            }
        }
        DisposableEffect(view) {
            // Only the rise to streaming matters for the reveal: a lens flip or format change can briefly stop
            // rendering, and hiding for that would blink the preview on every such tap. Hiding is left to `isLive`,
            // which only leaving the camera turns off.
            val observer = Observer<PreviewView.StreamState> { isStreaming = it == PreviewView.StreamState.STREAMING }
            view.previewStreamState.observeForever(observer)
            onDispose { view.previewStreamState.removeObserver(observer) }
        }
    }

    val alpha = remember { Animatable(0f) }
    LaunchedEffect(isLive) {
        if (!isLive) {
            alpha.snapTo(0f)
            return@LaunchedEffect
        }
        // Revealed once it streams, or after the deadline even if it never says so, so a missed report can't leave
        // the camera black.
        withTimeoutOrNull((CameraPreviewView.revealDeadline * 1000).toLong()) {
            snapshotFlow { isStreaming }.first { it }
        }
        alpha.animateTo(1f, AnimationCurve.easeOut(CameraPreviewView.fadeInDuration).spec())
    }

    var level by remember { mutableStateOf<CameraLevel?>(null) }
    var isLevel by remember { mutableStateOf(false) }
    // The monitor holds its observers weakly by owner: this one lives as long as the preview.
    val levelOwner = remember { Any() }
    DisposableEffect(levelMonitor, isLive) {
        // Readings arrive only while the preview is live.
        if (levelMonitor != null && isLive) {
            levelMonitor.addObserver(levelOwner) { reading ->
                isLevel = reading != null && CameraPreviewView.isLevel(reading.tiltDegrees, wasLevel = isLevel)
                level = reading
            }
        }
        onDispose {
            levelMonitor?.removeObserver(levelOwner)
            level = null
            isLevel = false
        }
    }

    // Re-read whenever the camera may have changed under the preview: a new surface request, streaming again after a
    // rebind, a flip between the cameras.
    val rotationDegrees = remember(bufferSize, isStreaming, isMirrored) { session.movieRotationDegrees }

    BoxWithConstraints(modifier.graphicsLayer { this.alpha = alpha.value }) {
        val bounds = CGSize(maxWidth.value.toDouble(), maxHeight.value.toDouble())
        val buffer = bufferSize
        val picture = if (buffer != null && rotationDegrees != null) {
            CameraPreviewView.pictureRect(
                CameraPreviewView.pictureSize(buffer.width, buffer.height, rotationDegrees),
                bounds,
            )
        } else {
            null
        }
        AndroidView(
            factory = { context ->
                PreviewView(context).apply {
                    // A TextureView, so the preview fades and slides with the screen as any other view does.
                    implementationMode = PreviewView.ImplementationMode.COMPATIBLE
                    scaleType = PreviewView.ScaleType.FIT_CENTER
                    setBackgroundColor(android.graphics.Color.TRANSPARENT)
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                }.also { previewView = it }
            },
            modifier = if (picture != null) {
                Modifier
                    .offset(picture.minX.dp, picture.minY.dp)
                    .size(picture.width.dp, picture.height.dp)
            } else {
                Modifier.fillMaxSize()
            },
        )
        val skeletonColor = TurnipTheme.colors.green
        val levelColor = TurnipTheme.colors.yellow
        Canvas(Modifier.fillMaxSize()) {
            val scale = density.toDouble()
            fun px(point: CGPoint) = Offset((point.x * scale).toFloat(), (point.y * scale).toFloat())
            if (picture != null) {
                for (line in CameraPreviewView.gridLines(picture)) {
                    drawLine(Color.White.copy(alpha = 0.4f), px(line.start), px(line.end), strokeWidth = 1f)
                }
            }
            level?.let { reading ->
                val center = if (picture != null) {
                    CGPoint(picture.midX, picture.midY)
                } else {
                    CGPoint(bounds.width / 2, bounds.height / 2)
                }
                drawLevel(reading, isLevel, px(center), if (isLevel) levelColor else Color.White)
            }
            if (picture != null && rotationDegrees != null) {
                for (keypoints in poseSkeletons) {
                    val geometry = LivePoseOverlayGeometry(keypoints) { keypoint ->
                        CameraPreviewView.viewPoint(keypoint.x, keypoint.y, rotationDegrees, isMirrored, picture)
                    }
                    for (limb in geometry.limbs) {
                        drawLine(skeletonColor, px(limb.start), px(limb.end), 3.dp.toPx(), StrokeCap.Round)
                    }
                    for (joint in geometry.joints) {
                        drawCircle(skeletonColor, CameraPreviewView.jointRadius.dp.toPx(), px(joint))
                    }
                }
            }
        }
    }
}

/**
 * The level at [center]: the marks along the screen in whichever of its four directions the phone is held nearest, the
 * line between them along the real horizon. Drawn afresh for every reading, with nothing animated: at thirty readings a
 * second an animated turn would always be mid-tween and lag the hand.
 */
private fun DrawScope.drawLevel(level: CameraLevel, isLevel: Boolean, center: Offset, tint: Color) {
    val angles = CameraPreviewView.levelAngles(level, isLevel)
    // A framework paint, for its shadow: the picture behind can be as bright as the line.
    val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        color = tint.toArgb()
        style = android.graphics.Paint.Style.STROKE
        strokeWidth = 1.5.dp.toPx()
        setShadowLayer(1.dp.toPx(), 0f, 0f, Color.Black.copy(alpha = 0.5f).toArgb())
    }
    fun DrawScope.draw(lines: List<CameraPreviewView.Line>) = drawIntoCanvas { canvas ->
        for (line in lines) {
            canvas.nativeCanvas.drawLine(
                center.x + line.start.x.dp.toPx(),
                center.y + line.start.y.dp.toPx(),
                center.x + line.end.x.dp.toPx(),
                center.y + line.end.y.dp.toPx(),
                paint,
            )
        }
    }
    rotateRad(angles.marks.toFloat(), center) { draw(CameraPreviewView.levelMarks()) }
    rotateRad(angles.line.toFloat(), center) { draw(listOf(CameraPreviewView.levelLine())) }
}

/** [CameraPreviewView]'s geometry and constants: where the picture sits, and the grid and level drawn over it. */
object CameraPreviewView {
    const val jointRadius: CGFloat = 5.0
    const val fadeInDuration: TimeInterval = 0.3

    /**
     * How long after going live the preview reveals itself even if CameraX never reported it streaming, so a missed
     * report can't leave the camera black.
     */
    const val revealDeadline: TimeInterval = 1.5

    /** The level's center line, in dp, the marks either side of it, and the gap between. */
    const val levelLineLength: CGFloat = 72.0
    const val levelMarkLength: CGFloat = 20.0
    const val levelGap: CGFloat = 6.0

    /**
     * Within this many degrees of level the indicator reads level, and it stays so until the tilt passes the second:
     * without the gap a hand held at the threshold flickers.
     */
    const val levelEnterDegrees: Double = 1.0
    const val levelExitDegrees: Double = 1.5

    /** A segment to draw, in dp. */
    data class Line(val start: CGPoint, val end: CGPoint)

    /** The level's turns in radians, clockwise on screen: the marks', and the line's between them. */
    data class LevelAngles(val marks: Double, val line: Double)

    /** Whether a reading [tiltDegrees] off the nearest way of holding the phone reads level, given the last reading. */
    fun isLevel(tiltDegrees: Double, wasLevel: Boolean): Boolean =
        abs(tiltDegrees) <= (if (wasLevel) levelExitDegrees else levelEnterDegrees)

    /**
     * The picture's size as shown: the preview buffer (in the sensor's orientation) turned by the preview's rotation,
     * which swaps its sides for a quarter turn.
     */
    fun pictureSize(bufferWidth: Int, bufferHeight: Int, rotationDegrees: Int): CGSize {
        val quarterTurn = (rotationDegrees % 180 + 180) % 180 == 90
        return if (quarterTurn) {
            CGSize(bufferHeight.toDouble(), bufferWidth.toDouble())
        } else {
            CGSize(bufferWidth.toDouble(), bufferHeight.toDouble())
        }
    }

    /**
     * Where a picture of [picture]'s shape sits in a view [bounds] big: aspect-fit, centered across and pinned to the
     * top, so all of the letterbox falls below it. Null without a shape to fit.
     */
    fun pictureRect(picture: CGSize, bounds: CGSize): CGRect? {
        if (picture.isEmpty || bounds.isEmpty) return null
        val scale = min(bounds.width / picture.width, bounds.height / picture.height)
        val width = picture.width * scale
        val height = picture.height * scale
        return CGRect((bounds.width - width) / 2, 0.0, width, height)
    }

    /**
     * Where a capture-device point — normalized in the unrotated sensor picture — lands in the view: turned upright by
     * the preview's clockwise [rotationDegrees], mirrored across for the front camera, then laid on [picture]. iOS's
     * `layerPointConverted(fromCaptureDevicePoint:)`.
     */
    fun viewPoint(x: Float, y: Float, rotationDegrees: Int, isMirrored: Boolean, picture: CGRect): CGPoint {
        val upright = LivePoseKeypointRotation.rotatedPoint(x, y, rotationDegrees)
        val across = if (isMirrored) 1 - upright.x else upright.x
        return CGPoint(picture.minX + across * picture.width, picture.minY + upright.y * picture.height)
    }

    /** The two lines each way that cut [picture] into thirds. */
    fun gridLines(picture: CGRect): List<Line> = listOf(1.0 / 3, 2.0 / 3).flatMap { third ->
        val x = picture.minX + picture.width * third
        val y = picture.minY + picture.height * third
        listOf(
            Line(CGPoint(x, picture.minY), CGPoint(x, picture.maxY)),
            Line(CGPoint(picture.minX, y), CGPoint(picture.maxX, y)),
        )
    }

    /** The level's center line, about the origin. */
    fun levelLine(): Line = Line(CGPoint(-levelLineLength / 2, 0.0), CGPoint(levelLineLength / 2, 0.0))

    /** The marks either side of the center line, a gap away from its ends. */
    fun levelMarks(): List<Line> {
        val inner = levelLineLength / 2 + levelGap
        return listOf(-1.0, 1.0).map { side ->
            Line(CGPoint(side * inner, 0.0), CGPoint(side * (inner + levelMarkLength), 0.0))
        }
    }

    /**
     * The level's turns for [level]: the marks lie along the screen in whichever of its four directions the phone is
     * held nearest; the line lies along the real horizon, so it leans the way the picture will, and joins the marks
     * when the phone [isLevel]. The phone rolled clockwise shows the world, the horizon with it, turned the other way.
     */
    fun levelAngles(level: CameraLevel, isLevel: Boolean): LevelAngles {
        val held = -level.quarterTurns.toDouble() * PI / 2
        return LevelAngles(marks = held, line = if (isLevel) held else -level.rollRadians)
    }
}
