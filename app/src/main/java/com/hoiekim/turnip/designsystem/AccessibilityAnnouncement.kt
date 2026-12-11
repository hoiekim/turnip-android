package com.hoiekim.turnip.designsystem

import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import com.hoiekim.turnip.foundation.AppEnvironment
import java.lang.ref.WeakReference

/**
 * Speaks one message through the screen reader (TalkBack), regardless of what the user is focused on.
 *
 * Injected as a function at every call site so the decision to speak — the part that has rules behind it — is
 * assertable without a running screen reader.
 */
typealias AccessibilityAnnouncing = (String) -> Unit

/**
 * Hands [message] to the screen reader, and does nothing when none is listening.
 *
 * Spoken through `View.announceForAccessibility` on the view hosting the app's UI ([AccessibilityAnnouncement.Host],
 * which [TurnipTheme] and [FullScreenCover] install), so a view model can announce without holding a view, as it
 * calls `UIAccessibility.post` on iOS. Call on the main thread; a call from elsewhere is posted to it.
 */
fun postAccessibilityAnnouncement(message: String) {
    AccessibilityAnnouncement.post(message)
}

/**
 * [postAccessibilityAnnouncement], held back until a screen change starting now has settled: a screen reader drops
 * an announcement posted while the screen is changing.
 */
fun postAccessibilityAnnouncementAfterScreenChange(message: String) {
    val looper = Looper.getMainLooper() ?: return
    Handler(looper).postDelayed(
        { postAccessibilityAnnouncement(message) },
        AccessibilityAnnouncement.SCREEN_CHANGE_SETTLE_MILLIS,
    )
}

/** Where announcements go: the most recently installed host view still on screen. */
object AccessibilityAnnouncement {
    /** How long [postAccessibilityAnnouncementAfterScreenChange] waits: one second, as on iOS. */
    const val SCREEN_CHANGE_SETTLE_MILLIS = 1_000L

    private val hosts = mutableListOf<WeakReference<View>>()

    /**
     * Makes this composition's view the announcements' host while it is composed. The newest host wins, so a
     * full-screen cover's window speaks while it is up and the activity's resumes once it is gone.
     */
    @Composable
    fun Host() {
        val view = LocalView.current
        DisposableEffect(view) {
            install(view)
            onDispose { uninstall(view) }
        }
    }

    @Synchronized
    private fun install(view: View) {
        hosts.add(WeakReference(view))
    }

    @Synchronized
    private fun uninstall(view: View) {
        hosts.removeAll { it.get() == null || it.get() === view }
    }

    @Synchronized
    private fun currentHost(): View? {
        hosts.removeAll { it.get() == null }
        return hosts.lastOrNull { it.get()?.isAttachedToWindow == true }?.get()
    }

    internal fun post(message: String) {
        val host = currentHost()
        if (host == null) {
            postWithoutHost(message)
            return
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            announce(host, message)
        } else {
            host.post { announce(host, message) }
        }
    }

    // The one call that reaches every TalkBack version from a view model; Android 16 deprecates it in favor of
    // live regions and pane titles, which speak for a view's own change rather than "regardless of focus".
    @Suppress("DEPRECATION")
    private fun announce(view: View, message: String) {
        view.announceForAccessibility(message)
    }

    /** No UI is up (a background save finishing): send the announcement event straight to the manager. */
    @Suppress("DEPRECATION")
    private fun postWithoutHost(message: String) {
        if (!AppEnvironment.isInstalled) return
        val context = AppEnvironment.appContext
        val manager = context.getSystemService(AccessibilityManager::class.java) ?: return
        if (!manager.isEnabled) return
        val event = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            AccessibilityEvent(AccessibilityEvent.TYPE_ANNOUNCEMENT)
        } else {
            AccessibilityEvent.obtain(AccessibilityEvent.TYPE_ANNOUNCEMENT)
        }
        event.packageName = context.packageName
        event.className = AccessibilityAnnouncement::class.java.name
        event.text.add(message)
        manager.sendAccessibilityEvent(event)
    }
}

/** Whether a screen reader is driving the screen: TalkBack (or another service) has touch exploration on. */
fun isScreenReaderRunning(context: Context): Boolean {
    val manager = context.getSystemService(AccessibilityManager::class.java) ?: return false
    return manager.isEnabled && manager.isTouchExplorationEnabled
}

/** [isScreenReaderRunning] for this composition's context, read whenever the returned function is called. */
@Composable
fun rememberIsScreenReaderRunning(): () -> Boolean {
    val context = LocalContext.current
    return remember(context) { { isScreenReaderRunning(context) } }
}
