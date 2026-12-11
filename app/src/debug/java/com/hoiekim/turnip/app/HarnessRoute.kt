package com.hoiekim.turnip.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.hoiekim.turnip.designsystem.*

// Debug builds' routing from a UI test's launch arguments to the screenshot harnesses: the `#if DEBUG` half of iOS's
// `TurnipApp`. The release twin of this file declares the same two functions doing nothing.

/** One harness and the launch argument that names it. */
private class HarnessRoute(val flag: String, val content: @Composable () -> Unit)

/**
 * Every harness, checked in this order, as `TurnipApp` checks them; the flags are the iOS ones, which the UI tests pass
 * unchanged. A flag matches a whole launch argument (`-screenshotClipList` is not `-screenshotClipListMedia`).
 */
private val harnessRoutes: List<HarnessRoute> = listOf(
    HarnessRoute("-screenshotHome") { ScreenshotHomeHarness() },
    HarnessRoute("-screenshotGalleryFilter") { ScreenshotGalleryFilterHarness() },
    HarnessRoute("-screenshotClipEditorFollow") { ScreenshotFollowEditorHarness() },
    HarnessRoute("-screenshotClipListFollow") { ScreenshotFollowClipListHarness() },
    HarnessRoute("-screenshotClipListMedia") { ScreenshotClipListMediaHarness() },
    HarnessRoute("-screenshotClipList") { ScreenshotClipListHarness() },
    HarnessRoute("-screenshotClipListCameraEmpty") { ScreenshotClipListCameraEmptyHarness() },
    HarnessRoute("-screenshotClipEditor") { ScreenshotClipEditorHarness() },
    HarnessRoute("-screenshotProcessingBrowse") {
        ScreenshotProcessingBrowseHarness(landsBrowse = !LaunchArguments.contains("-browseHeld"))
    },
    HarnessRoute("-screenshotProcessingIdle") { ScreenshotProcessingIdleHarness() },
    HarnessRoute("-screenshotProcessing") { ScreenshotProcessingHarness() },
    HarnessRoute("-screenshotProcessingPose") { ScreenshotProcessingPoseHarness() },
    HarnessRoute("-screenshotHomeExpansion") { ScreenshotHomeExpansionHarness() },
    HarnessRoute("-screenshotSettings") { ScreenshotSettingsHarness() },
)

/**
 * The harness the launch arguments ([LaunchArguments]) name, which the window shows in place of `ContentView`, or
 * `null` for any other launch. Each draws over the app's black, as `ContentView` does: the window behind Compose
 * carries the launch screen's logo.
 */
internal fun harnessContent(): (@Composable () -> Unit)? {
    val route = harnessRoutes.firstOrNull { LaunchArguments.contains(it.flag) } ?: return null
    return {
        Box(
            Modifier
                .fillMaxSize()
                .background(TurnipTheme.colors.background),
        ) {
            route.content()
        }
    }
}

/**
 * Starts the encode of the sample movie a launched harness needs before any screen appears, on a background thread,
 * so the first render usually doesn't wait on it. `-screenshotClipListMedia` and `-screenshotProcessingPose` share the
 * editor's movie; the two follow harnesses share the follow take.
 *
 * Called from `MainActivity.onCreate` once the launch arguments are installed: they arrive with the activity's
 * intent, after the application has started, where iOS reads them in `TurnipApp.init()`.
 */
internal fun warmUpHarnesses() {
    if (sampleMovieFlags.any(LaunchArguments::contains)) ScreenshotClipEditorHarness.warmUpSampleMovie()
    if (followMovieFlags.any(LaunchArguments::contains)) FollowHarness.warmUp()
}

private val sampleMovieFlags = listOf("-screenshotClipEditor", "-screenshotClipListMedia", "-screenshotProcessingPose")
private val followMovieFlags = listOf("-screenshotClipEditorFollow", "-screenshotClipListFollow")
