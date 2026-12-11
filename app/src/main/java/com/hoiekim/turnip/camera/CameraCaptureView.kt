package com.hoiekim.turnip.camera

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Cameraswitch
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FlashOff
import androidx.compose.material.icons.filled.FlashOn
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.WbSunny
import androidx.compose.material.icons.outlined.WbSunny
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.hoiekim.turnip.app.LocalVerticalBar
import com.hoiekim.turnip.app.VerticalBar
import com.hoiekim.turnip.app.VerticalBarColumn
import com.hoiekim.turnip.designsystem.AccessDeniedStateView
import com.hoiekim.turnip.designsystem.AnimationCurve
import com.hoiekim.turnip.designsystem.ErrorAlert
import com.hoiekim.turnip.designsystem.ScrimIconButton
import com.hoiekim.turnip.designsystem.ScrimIconGlyph
import com.hoiekim.turnip.designsystem.TurnipTheme
import com.hoiekim.turnip.designsystem.screenHeaderItemPlacement
import com.hoiekim.turnip.designsystem.weight
import kotlinx.coroutines.launch

/**
 * The camera-recording screen, which `RootTabView` slides up over everything from the gallery's camera tile:
 * full-screen preview under a grid of thirds and a level indicator, a cancel chevron, manual controls (lens/zoom,
 * front/rear flip, resolution/fps, torch, exposure bias), and one record button. While recording, the pose scored live
 * on the camera frames is drawn over the preview. On a successful recording, [onFinished] hands the caller the take and
 * any clips detected live, so it can keep the file and feed it into the picked-video flow — this screen knows nothing
 * about the gallery or navigation. [onCancel] slides it back down over the gallery; a no-op default since not every
 * caller needs one.
 *
 * [viewModel] is owned by `RootTabView` for the whole launch, not by this screen, which exists only while the camera is
 * up: the configured session, the loaded pose model and the lens, format and zoom the user picked outlive a close and
 * reopen ([CameraCaptureViewModel.start] only resumes a configured session), and a take still finishing when the
 * camera closes is handed on by a model that is still there to hand it. This screen starts the session as it appears;
 * the owner stops it as the camera closes.
 */
@Composable
fun CameraCaptureView(
    viewModel: CameraCaptureViewModel,
    onFinished: (CameraRecording) -> Unit,
    modifier: Modifier = Modifier,
    onCancel: () -> Unit = {},
) {
    var showExposureSlider by remember { mutableStateOf(false) }
    // Whether this screen has started the session and not yet stopped it — see `CameraPreviewView`'s `isLive`.
    var isPreviewLive by remember { mutableStateOf(false) }
    // Whether the preview was live when the app went to the background. Coming back restarts the session only if it
    // was: a session this screen had already stopped stays stopped.
    var wasLiveBeforeBackground by remember { mutableStateOf(false) }
    // The vertical bar, which the top controls go down instead (`VerticalBarColumn`).
    val verticalBar = LocalVerticalBar.current
    val scope = rememberCoroutineScope()
    val latestOnFinished by rememberUpdatedState(onFinished)
    val isAuthorized = viewModel.authorization == CameraAccessState.Authorized

    LaunchedEffect(viewModel) {
        viewModel.onFinished = { latestOnFinished(it) }
        isPreviewLive = true
        viewModel.start()
    }
    // Appearing and disappearing say nothing when the app goes to the background or comes back, so without this the
    // session would keep running behind the lock screen, and the torch would stay on in the published state after the
    // system turned it off. Coming back restarts only if the camera was live when the app went away.
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, viewModel) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_STOP -> {
                    wasLiveBeforeBackground = isPreviewLive
                    isPreviewLive = false
                    viewModel.stop()
                }
                Lifecycle.Event.ON_RESUME -> if (wasLiveBeforeBackground) {
                    wasLiveBeforeBackground = false
                    isPreviewLive = true
                    scope.launch { viewModel.start() }
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        // The preview only, as the screen goes. The session is the owner's to stop: this runs once the screen has
        // finished sliding away, after a camera opened again meanwhile has already started it.
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // Black over the whole window, and it takes every touch that reaches it: the pages under the camera never see one.
    Box(
        modifier
            .fillMaxSize()
            .background(Color.Black)
            .pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent() } },
    ) {
        when (val authorization = viewModel.authorization) {
            CameraAccessState.Authorized -> Box(
                Modifier
                    .fillMaxSize()
                    // The top inset is kept so the top-pinned picture starts just under the status bar, with the
                    // cancel and settings buttons floating inside it. Beside a vertical bar the side insets are kept
                    // too: the picture centers in the room beside the bar, as the bottom controls do, so the record
                    // button sits under the middle of the picture and its grid rather than off to one side of them.
                    .windowInsetsPadding(
                        WindowInsets.safeDrawing.only(
                            if (verticalBar == null) {
                                WindowInsetsSides.Top
                            } else {
                                WindowInsetsSides.Top + WindowInsetsSides.Horizontal
                            },
                        ),
                    ),
            ) {
                CameraPreviewView(
                    session = viewModel.session,
                    isLive = isPreviewLive,
                    poseSkeletons = viewModel.livePoseSkeletons,
                    levelMonitor = viewModel.levelMonitor,
                    isMirrored = viewModel.cameraPosition == CameraPosition.front,
                    modifier = Modifier.fillMaxSize(),
                )
                // A transparent gesture catcher over the preview, below the controls drawn after it, so it never
                // takes their taps.
                Box(Modifier.fillMaxSize().pinchZoom(viewModel))
            }
            is CameraAccessState.Denied -> CameraAccessDeniedView(
                restricted = authorization.restricted,
                modifier = Modifier.windowInsetsPadding(WindowInsets.safeDrawing),
            )
            CameraAccessState.NotDetermined -> Unit
        }

        // Below the controls drawn after it, so Cancel and the top-right controls stay reachable while the session is
        // interrupted, as do the bottom controls.
        viewModel.interruptionReason?.let { InterruptionScrim(it) }

        val cancelButton: @Composable () -> Unit = {
            ScrimIconButton(
                systemImage = Icons.Filled.Close,
                accessibilityLabel = "Cancel",
                style = ScrimIconButton.Style.scrim,
                action = onCancel,
                modifier = Modifier.testTag("camera-cancel"),
            )
        }
        val settingControls: @Composable () -> Unit = {
            SettingControls(
                viewModel = viewModel,
                showExposureSlider = showExposureSlider,
                onShowExposureSliderChange = { showExposureSlider = it },
            )
        }
        if (verticalBar == null) {
            Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing.only(TopAndSides))) {
                // Where a top bar's leading item would sit, level with Home's own bar controls under it.
                Box(Modifier.align(Alignment.TopStart).screenHeaderItemPlacement()) { cancelButton() }
                if (isAuthorized) {
                    Row(
                        Modifier.align(Alignment.TopEnd).screenHeaderItemPlacement(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) { settingControls() }
                }
            }
        } else {
            // Down the vertical bar, cancel first, as the top row reads from the leading corner, and below the
            // camera-in-use indicator the system adds at the head of the column.
            VerticalBarColumn(bar = verticalBar, extraTop = VerticalBar.cameraIndicatorClearance) {
                cancelButton()
                if (isAuthorized) settingControls()
            }
        }

        if (isAuthorized) {
            BottomControls(
                viewModel = viewModel,
                showExposureSlider = showExposureSlider,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(BottomAndSides)),
            )
        }
    }

    ErrorAlert(
        title = "Couldn't record video",
        message = viewModel.errorMessage,
        onMessageChange = { viewModel.errorMessage = it },
    )
}

private val TopAndSides = WindowInsetsSides.Top + WindowInsetsSides.Horizontal
private val BottomAndSides = WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal

/**
 * The frozen preview while the session is interrupted: a dim over the picture with the reason in words, so the camera
 * never reads as alive while it records nothing.
 */
@Composable
private fun InterruptionScrim(reason: CameraInterruptionReason) {
    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.6f))
            .testTag("camera-interrupted"),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            reason.displayMessage,
            style = TurnipTheme.typography.headline,
            color = Color.White,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(16.dp),
        )
    }
}

/**
 * The camera's pinch, `MagnificationGesture`: the zoom follows the pinch's scale since it began, which
 * [CameraCaptureViewModel.pinchChanged] multiplies against the zoom the pinch started from. The pinch ends as one of
 * its two fingers lifts; another needs a fresh touch.
 */
private fun Modifier.pinchZoom(viewModel: CameraCaptureViewModel): Modifier = pointerInput(viewModel) {
    awaitEachGesture {
        awaitFirstDown(requireUnconsumed = false)
        var magnification = 1f
        var isPinching = false
        var hasEnded = false
        do {
            val event = awaitPointerEvent()
            val pressed = event.changes.count { it.pressed }
            if (!hasEnded && pressed >= 2) {
                val zoom = event.calculateZoom()
                if (zoom != 1f) {
                    magnification *= zoom
                    isPinching = true
                    viewModel.pinchChanged(magnification.toDouble())
                }
                event.changes.forEach { if (it.positionChanged()) it.consume() }
            } else if (isPinching && !hasEnded) {
                hasEnded = true
                viewModel.pinchEnded()
            }
        } while (event.changes.any { it.pressed })
        if (isPinching && !hasEnded) viewModel.pinchEnded()
    }
}

/** The top-right group's controls, laid in a row there or down the vertical bar under Cancel. */
@Composable
private fun SettingControls(
    viewModel: CameraCaptureViewModel,
    showExposureSlider: Boolean,
    onShowExposureSliderChange: (Boolean) -> Unit,
) {
    val range = viewModel.exposureBiasRange
    if (range.start < range.endInclusive) {
        ScrimIconButton(
            systemImage = if (showExposureSlider) Icons.Filled.WbSunny else Icons.Outlined.WbSunny,
            accessibilityLabel = "Exposure",
            style = ScrimIconButton.Style.scrim,
            action = { onShowExposureSliderChange(!showExposureSlider) },
            modifier = Modifier.testTag("camera-exposure-toggle"),
        )
    }
    if (viewModel.isTorchAvailable) {
        ScrimIconButton(
            systemImage = if (viewModel.isTorchOn) Icons.Filled.FlashOn else Icons.Filled.FlashOff,
            accessibilityLabel = if (viewModel.isTorchOn) "Turn off flash" else "Turn on flash",
            style = ScrimIconButton.Style.scrim,
            action = viewModel::toggleTorch,
            modifier = Modifier.testTag("camera-flash"),
        )
    }
    if (viewModel.formatGroups.isNotEmpty()) {
        FormatMenu(viewModel)
    }
    if (viewModel.hasCaptureDevice) {
        val isRecording = viewModel.isRecording
        ScrimIconButton(
            systemImage = Icons.Filled.Cameraswitch,
            accessibilityLabel = "Switch camera",
            style = ScrimIconButton.Style.scrim,
            action = { if (!isRecording) viewModel.switchCamera() },
            modifier = Modifier
                .alpha(if (isRecording) 0.4f else 1f)
                .semantics { if (isRecording) disabled() }
                .testTag("camera-flip"),
        )
    }
}

/**
 * Resolution, then frame rate. A bare glyph rather than a [ScrimIconButton], so the menu's anchor and the button aren't
 * two controls fighting for the tap; drawn as the scrim buttons beside it are. The menu opens on the camera's current
 * format, then each resolution opens its frame rates in place, as iOS's nested menu does.
 */
@Composable
private fun FormatMenu(viewModel: CameraCaptureViewModel) {
    var isExpanded by remember { mutableStateOf(false) }
    var openGroupID by remember { mutableStateOf<String?>(null) }
    val isRecording = viewModel.isRecording
    Box {
        Box(
            Modifier
                .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                .alpha(if (isRecording) 0.4f else 1f)
                .clickable(
                    enabled = !isRecording,
                    interactionSource = null,
                    indication = ripple(bounded = false, radius = 22.dp),
                    role = Role.Button,
                ) { isExpanded = true }
                .semantics { contentDescription = "Resolution and frame rate" }
                .testTag("camera-format-menu"),
            contentAlignment = Alignment.Center,
        ) {
            ScrimIconGlyph(systemImage = Icons.Filled.Settings, style = ScrimIconButton.Style.scrim)
        }
        DropdownMenu(
            expanded = isExpanded,
            onDismissRequest = {
                isExpanded = false
                openGroupID = null
            },
        ) {
            val group = viewModel.formatGroups.firstOrNull { it.id == openGroupID }
            if (group == null) {
                DropdownMenuItem(text = { Text(viewModel.currentFormatLabel) }, onClick = {}, enabled = false)
                HorizontalDivider()
                for (candidate in viewModel.formatGroups) {
                    DropdownMenuItem(
                        text = { Text(candidate.label) },
                        trailingIcon = {
                            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null)
                        },
                        onClick = { openGroupID = candidate.id },
                    )
                }
            } else {
                DropdownMenuItem(
                    text = { Text(group.label) },
                    leadingIcon = { Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, contentDescription = null) },
                    onClick = { openGroupID = null },
                )
                HorizontalDivider()
                for (option in group.options) {
                    DropdownMenuItem(
                        text = { Text("${option.fps} fps") },
                        onClick = {
                            viewModel.applyFormat(option)
                            isExpanded = false
                            openGroupID = null
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun BottomControls(viewModel: CameraCaptureViewModel, showExposureSlider: Boolean, modifier: Modifier) {
    Column(
        modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (showExposureSlider) ExposureSlider(viewModel)
        if (viewModel.lensOptions.size > 1) LensPillRow(viewModel)
        RecordButton(viewModel)
    }
}

@Composable
private fun RecordButton(viewModel: CameraCaptureViewModel) {
    val isRecording = viewModel.isRecording
    val isDisabled = viewModel.isFinishingRecording || !viewModel.hasCaptureDevice
    val curve = AnimationCurve.easeOut(0.2)
    val side by animateDpAsState(if (isRecording) 28.dp else 60.dp, curve.spec(), label = "record-side")
    val corner by animateDpAsState(if (isRecording) 6.dp else 30.dp, curve.spec(), label = "record-corner")
    val label = if (isRecording) "Stop recording" else "Start recording"
    Box(
        Modifier
            .padding(bottom = 24.dp)
            .alpha(if (isDisabled) 0.4f else 1f)
            .size(74.dp)
            .clickable(
                enabled = !isDisabled,
                interactionSource = null,
                indication = ripple(bounded = false, radius = 39.dp),
                role = Role.Button,
                onClick = viewModel::toggleRecording,
            )
            .semantics { contentDescription = label }
            .testTag("camera-record"),
        contentAlignment = Alignment.Center,
    ) {
        // The ring straddles the 74 dp circle, as a stroked SwiftUI shape does.
        Canvas(Modifier.size(74.dp)) {
            drawCircle(Color.White, radius = size.minDimension / 2, style = Stroke(width = 4.dp.toPx()))
        }
        Box(Modifier.size(side).background(TurnipTheme.colors.red, RoundedCornerShape(corner)))
    }
}

@Composable
private fun LensPillRow(viewModel: CameraCaptureViewModel) {
    val isRecording = viewModel.isRecording
    Row(
        Modifier.alpha(if (isRecording) 0.4f else 1f),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        for (option in viewModel.lensOptions) {
            val isActive = option.zoomFactor == viewModel.activeLensZoomFactor
            val pill = RoundedCornerShape(percent = 50)
            Text(
                option.label,
                style = TurnipTheme.typography.footnote.weight(FontWeight.SemiBold),
                color = Color.White,
                modifier = Modifier
                    .clip(pill)
                    .background(
                        if (isActive) TurnipTheme.colors.yellow.copy(alpha = 0.9f) else TurnipTheme.colors.scrim,
                    )
                    .clickable(enabled = !isRecording, role = Role.Button) { viewModel.selectLens(option) }
                    .padding(horizontal = 12.dp, vertical = 6.dp)
                    // The active lens is otherwise marked only by the yellow fill, which a listener never sees.
                    .semantics { selected = isActive }
                    .testTag("camera-lens-${option.label}"),
            )
        }
    }
}

@Composable
private fun ExposureSlider(viewModel: CameraCaptureViewModel) {
    Slider(
        value = viewModel.exposureBias,
        onValueChange = { viewModel.setExposureBias(it) },
        valueRange = viewModel.exposureBiasRange,
        colors = SliderDefaults.colors(
            thumbColor = Color.White,
            activeTrackColor = TurnipTheme.colors.yellow,
            inactiveTrackColor = Color.White.copy(alpha = 0.3f),
        ),
        modifier = Modifier
            .padding(horizontal = 40.dp)
            .semantics { contentDescription = "Exposure bias" }
            .testTag("camera-exposure-slider"),
    )
}

@Composable
private fun CameraAccessDeniedView(restricted: Boolean, modifier: Modifier = Modifier) {
    Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        AccessDeniedStateView(
            systemImage = Icons.Filled.PhotoCamera,
            title = "Turnip needs camera access",
            message = if (restricted) {
                "Camera access is restricted on this device."
            } else {
                "Allow camera and microphone access in system settings to record a trick."
            },
            restricted = restricted,
            openSettingsIdentifier = "camera-open-settings",
        )
    }
}

/**
 * What the interruption scrim says, in words: the reason is a device-state code, not something to show the user raw.
 * [CameraInterruptionReason.other] stands for every reason this build has no words for.
 */
val CameraInterruptionReason.displayMessage: String
    get() = when (this) {
        CameraInterruptionReason.videoDeviceNotAvailableInBackground ->
            "Camera paused while the app is in the background"
        CameraInterruptionReason.audioDeviceInUseByAnotherClient -> "Microphone in use by another app"
        CameraInterruptionReason.videoDeviceInUseByAnotherClient -> "Camera in use by another app"
        CameraInterruptionReason.videoDeviceNotAvailableWithMultipleForegroundApps ->
            "Camera unavailable while another app is in the foreground"
        CameraInterruptionReason.videoDeviceNotAvailableDueToSystemPressure ->
            "Camera paused — the device needs to cool down"
        CameraInterruptionReason.other -> "Camera interrupted"
    }
