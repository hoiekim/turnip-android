package com.hoiekim.turnip.designsystem

import android.view.WindowManager
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideIn
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOut
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import com.hoiekim.turnip.foundation.TimeInterval
import kotlin.math.roundToInt

/**
 * Presents or dismisses a [FullScreenCover] with no system transition, for the expansion containers that play their
 * own flight instead.
 *
 * On iOS this takes switching off both SwiftUI's transaction animations and UIKit's `present(animated:)` behind the
 * cover. On Android the cover's window is created with its window animations off ([FullScreenCover]), and Compose
 * animates only what an animation API drives, so the state write alone presents or dismisses with a cut: these run
 * [change] as it is, and stay so the presenting call sites read as they do on iOS.
 */
object SystemTransition {
    /** Runs [change] — the state write that presents a cover — with no system transition. */
    fun present(change: () -> Unit) {
        withAnimationsDisabled(change)
    }

    /** Runs [dismiss] — the state write that removes a cover — with no system transition. */
    fun dismiss(dismiss: () -> Unit) {
        withAnimationsDisabled(dismiss)
    }
}

/**
 * Runs [change] so the views it drives cut instantly. SwiftUI animates every change inside an animated transaction,
 * so iOS has to open an unanimated one; Compose has no transactions — a state write cuts unless an animation API
 * (`animate*AsState`, `AnimatedVisibility`, an `Animatable`) is driving the value it changes — so this only marks
 * the intent. Don't route a value written here through an animation.
 */
inline fun withAnimationsDisabled(change: () -> Unit) {
    change()
}

/**
 * SwiftUI's `fullScreenCover`: [content] over the whole window, input blocked underneath, for as long as this is in
 * the composition (`if (slot != null) FullScreenCover { … }`). It is a window of its own, as UIKit's cover is a
 * presented controller, so it covers the root pager and its floating bar from anywhere in the tree, and it inherits
 * the presenter's composition locals.
 *
 * Unlike iOS's, it appears and goes with no system transition at all ([SystemTransition]): its window animations are
 * off, and it neither dims nor tints what is under it, so a container that starts its own flight at the tapped tile
 * is the only motion. The window is laid out edge to edge over the activity's, so a frame measured in one window
 * ([frameInWindow]) is the same frame in the other.
 *
 * System Back is the content's: install a `BackHandler` that runs the screen's own close (each expansion
 * container's flight back to the tile). Back never dismisses the cover by itself.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun FullScreenCover(content: @Composable () -> Unit) {
    Dialog(
        onDismissRequest = {},
        properties = DialogProperties(
            dismissOnBackPress = false,
            dismissOnClickOutside = false,
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
            scrimAlpha = 0f,
        ),
    ) {
        val view = LocalView.current
        val window = (view.parent as? DialogWindowProvider)?.window
        // Once per window, before its first frame is drawn: the window manager plays (or skips) the enter animation
        // when the window first shows its content.
        DisposableEffect(window) {
            if (window != null) {
                window.setWindowAnimations(0)
                window.setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT)
                WindowCompat.getInsetsController(window, view).apply {
                    isAppearanceLightStatusBars = false
                    isAppearanceLightNavigationBars = false
                }
            }
            onDispose {}
        }
        AccessibilityAnnouncement.Host()
        // A window of its own is a semantics tree of its own: the root's resource-id mapping doesn't reach it.
        Box(Modifier.fillMaxSize().semantics { testTagsAsResourceId = true }) {
            content()
        }
    }
}

/**
 * A SwiftUI `Animation` timing curve — what a `withAnimation(…)` gives the changes inside it — as a Compose spec of
 * any animated type, so one curve can drive a transition's fade, slide and scale together. SwiftUI's curves are the
 * standard cubic Béziers, the same ones Compose names `EaseIn`, `EaseOut` and `EaseInOut`.
 */
class AnimationCurve private constructor(val durationMillis: Int, val easing: Easing) {
    fun <T> spec(): FiniteAnimationSpec<T> = tween(durationMillis, easing = easing)

    companion object {
        /** SwiftUI's `.easeInOut` with no duration: 0.35 s. */
        val default: AnimationCurve = easeInOut(0.35)

        fun easeInOut(duration: TimeInterval) =
            AnimationCurve(millis(duration), CubicBezierEasing(0.42f, 0f, 0.58f, 1f))

        fun easeIn(duration: TimeInterval) = AnimationCurve(millis(duration), CubicBezierEasing(0.42f, 0f, 1f, 1f))

        fun easeOut(duration: TimeInterval) = AnimationCurve(millis(duration), CubicBezierEasing(0f, 0f, 0.58f, 1f))

        fun linear(duration: TimeInterval) = AnimationCurve(millis(duration), LinearEasing)

        private fun millis(duration: TimeInterval) = (duration * 1000).roundToInt()
    }
}

/** SwiftUI's `Edge`, for [AnyTransition.move]. Leading and trailing are left and right: the app is English-only. */
enum class Edge { top, leading, bottom, trailing }

/**
 * A SwiftUI `.transition(…)` as the enter/exit pair an `AnimatedVisibility` takes
 * (`AnimatedVisibility(visible, enter = t.enter, exit = t.exit)`). SwiftUI times a transition by the transaction
 * that inserts or removes the view; Compose times it by the transition itself, so each preset takes the curve the
 * iOS call site's `withAnimation` used.
 */
class AnyTransition(val enter: EnterTransition, val exit: ExitTransition) {
    /** Both transitions at once: SwiftUI's `combined(with:)`. */
    fun combined(other: AnyTransition) = AnyTransition(enter + other.enter, exit + other.exit)

    companion object {
        /** `.opacity`: fades in and out. */
        fun opacity(curve: AnimationCurve = AnimationCurve.default) =
            AnyTransition(fadeIn(curve.spec()), fadeOut(curve.spec()))

        /** `.move(edge:)`: slides in from, and out to, [edge], by the view's own size. */
        fun move(edge: Edge, curve: AnimationCurve = AnimationCurve.default): AnyTransition = when (edge) {
            Edge.top -> AnyTransition(
                slideInVertically(curve.spec()) { -it },
                slideOutVertically(curve.spec()) { -it },
            )
            Edge.bottom -> AnyTransition(
                slideInVertically(curve.spec()) { it },
                slideOutVertically(curve.spec()) { it },
            )
            Edge.leading -> AnyTransition(
                slideInHorizontally(curve.spec()) { -it },
                slideOutHorizontally(curve.spec()) { -it },
            )
            Edge.trailing -> AnyTransition(
                slideInHorizontally(curve.spec()) { it },
                slideOutHorizontally(curve.spec()) { it },
            )
        }

        /** `.offset(x:y:)`: in from, and out to, [offset] of the view's own size, in pixels. */
        fun offset(curve: AnimationCurve = AnimationCurve.default, offset: (IntSize) -> IntOffset) =
            AnyTransition(slideIn(curve.spec(), offset), slideOut(curve.spec(), offset))

        /** `.scale(scale:anchor:)`: grows from, and shrinks to, [scale] about [anchor]. */
        fun scale(
            scale: Float,
            anchor: TransformOrigin = TransformOrigin.Center,
            curve: AnimationCurve = AnimationCurve.default,
        ) = AnyTransition(
            scaleIn(curve.spec(), initialScale = scale, transformOrigin = anchor),
            scaleOut(curve.spec(), targetScale = scale, transformOrigin = anchor),
        )
    }
}
