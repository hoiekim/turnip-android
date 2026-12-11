package com.hoiekim.turnip.designsystem

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.hoiekim.turnip.foundation.TimeInterval
import kotlinx.coroutines.delay

/**
 * A transient, top-centered notice in the app's glass chrome (a translucent dark capsule, as [ScrimIconButton]'s
 * glass is). Dismissed by a tap or automatically after [autoDismissAfter] seconds.
 *
 * Call it unconditionally: it slides in from the top and fades while [isPresented] turns `true`, and back out while it
 * turns `false` — the transition the iOS view attaches to itself, which a SwiftUI parent plays by inserting and
 * removing it. Dismissing writes `false` through [onIsPresentedChange].
 *
 * [isScreenReaderRunning] reads whether a screen reader is driving the screen. A notice on a timer can expire before
 * TalkBack has worked its way over to read it, so under a screen reader the notice waits to be dismissed instead of
 * dismissing itself. Injected rather than read inline so the branch is reachable without a running screen reader.
 */
@Composable
fun GlassNoticeView(
    message: String,
    isPresented: Boolean,
    onIsPresentedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    autoDismissAfter: TimeInterval = 5.0,
    isScreenReaderRunning: () -> Boolean = rememberIsScreenReaderRunning(),
) {
    val dismissesItself = LocalGlassNoticesDismissThemselves.current
    val dismiss by rememberUpdatedState { onIsPresentedChange(false) }
    val transition = AnyTransition.move(Edge.top, GlassNoticeView.presentCurve)
        .combined(AnyTransition.opacity(GlassNoticeView.presentCurve))
    val removal = AnyTransition.move(Edge.top, GlassNoticeView.dismissCurve)
        .combined(AnyTransition.opacity(GlassNoticeView.dismissCurve))
    AnimatedVisibility(
        visible = isPresented,
        modifier = modifier,
        enter = transition.enter,
        exit = removal.exit,
    ) {
        LaunchedEffect(isPresented) {
            if (!isPresented || !dismissesItself || isScreenReaderRunning()) return@LaunchedEffect
            delay((autoDismissAfter * 1000).toLong())
            dismiss()
        }
        Box(
            Modifier
                .clip(CircleShape)
                .clickable(interactionSource = null, indication = ripple(), role = Role.Button) { dismiss() }
                .surfaceMaterial(SurfaceMaterial.glass, CircleShape)
                .padding(horizontal = 20.dp, vertical = 12.dp),
        ) {
            Text(
                text = message,
                style = TurnipTheme.typography.subheadline.weight(FontWeight.SemiBold),
                color = Color.White,
            )
        }
    }
}

object GlassNoticeView {
    /** How a notice arrives: the curve the iOS app's automatic fits raise one in. */
    val presentCurve: AnimationCurve get() = AnimationCurve.easeInOut(0.4)

    /** How a notice leaves: `.easeOut(duration: 0.2)`, as its own dismissal animates on iOS. */
    val dismissCurve: AnimationCurve get() = AnimationCurve.easeOut(0.2)
}

/**
 * Whether a [GlassNoticeView] dismisses itself on its timer. Off, every notice waits to be dismissed, as it does under
 * a screen reader: the UI test harnesses turn it off (the `-noticesStay` launch argument, provided by the app's root)
 * for a test that checks a notice appeared, which would otherwise race the notice's timer against the test runner's
 * queries, and a loaded CI runner can answer a query after the notice is gone. iOS's `glassNoticesDismissThemselves`
 * environment value.
 */
val LocalGlassNoticesDismissThemselves = staticCompositionLocalOf { true }
