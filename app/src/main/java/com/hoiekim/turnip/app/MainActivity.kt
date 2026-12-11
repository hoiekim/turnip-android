package com.hoiekim.turnip.app

import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.hoiekim.turnip.BuildConfig
import com.hoiekim.turnip.camera.CameraPermissionPrompt
import com.hoiekim.turnip.camera.SystemCameraAuthorization
import com.hoiekim.turnip.designsystem.LocalGlassNoticesDismissThemselves
import com.hoiekim.turnip.designsystem.TurnipTheme
import com.hoiekim.turnip.photos.ActivityPhotoLibraryPresenter
import com.hoiekim.turnip.photos.PhotoLibrary
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * The app's one activity, the counterpart of `TurnipApp`'s window: edge to edge and always dark, hosting
 * [ContentView]. It hands the app-wide stores what only an activity can do — the gallery's permission and delete
 * dialogs ([ActivityPhotoLibraryPresenter]) and the camera and microphone permission prompts
 * ([ActivityCameraPermissionPrompt]) — while it exists. Process-wide work (launch sweeps, the foreground hooks) is
 * [TurnipApplication]'s.
 */
class MainActivity : ComponentActivity() {
    private var photoPresenter: ActivityPhotoLibraryPresenter? = null
    private var cameraPrompt: ActivityCameraPermissionPrompt? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        // Light system-bar glyphs over the app's black, whatever the system's own theme is.
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        )
        super.onCreate(savedInstanceState)
        LaunchArguments.install(intent)
        // Debug builds: a screenshot harness's sample movie starts encoding now, before any screen appears.
        warmUpHarnesses()
        // Result launchers must be registered before the activity starts.
        photoPresenter = ActivityPhotoLibraryPresenter(this).also { PhotoLibrary.shared.presenter = it }
        cameraPrompt = ActivityCameraPermissionPrompt(this).also { SystemCameraAuthorization.prompt = it }
        setContent {
            TurnipTheme {
                // `-noticesStay` (debug builds): notices wait to be dismissed, so a UI test can check one appeared
                // without racing its timer.
                CompositionLocalProvider(
                    LocalGlassNoticesDismissThemselves provides
                        !(BuildConfig.DEBUG && LaunchArguments.contains("-noticesStay")),
                ) {
                    // UI tests find elements by their test tags, as the iOS tests do by accessibility identifier.
                    Box(Modifier.fillMaxSize().semantics { testTagsAsResourceId = true }) {
                        Root()
                    }
                }
            }
        }
    }

    override fun onDestroy() {
        if (PhotoLibrary.shared.presenter === photoPresenter) PhotoLibrary.shared.presenter = null
        if (SystemCameraAuthorization.prompt === cameraPrompt) SystemCameraAuthorization.prompt = null
        super.onDestroy()
    }
}

/**
 * What the window shows: [ContentView], or in debug builds the screenshot harness a UI test names in
 * [LaunchArguments] (`-screenshotHome`, `-screenshotGalleryFilter`, `-screenshotClipEditor`, … — iOS's `TurnipApp`
 * checks each flag in turn ahead of `ContentView`). Release builds carry no harness: [harnessContent] is `null` there.
 */
@Composable
private fun Root() {
    val harness = remember { harnessContent() }
    if (harness != null) harness() else ContentView()
}

/**
 * [CameraPermissionPrompt] over the activity: the system's runtime-permission dialog through a result launcher
 * registered in `onCreate`, and the rationale flag. One prompt at a time; a request still waiting when the activity
 * is destroyed answers as refused.
 */
private class ActivityCameraPermissionPrompt(private val activity: ComponentActivity) : CameraPermissionPrompt {
    private val mutex = Mutex()
    private var pending: CompletableDeferred<Boolean>? = null

    private val launcher: ActivityResultLauncher<String> =
        activity.registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            pending?.complete(granted)
            pending = null
        }

    init {
        activity.lifecycle.addObserver(
            LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_DESTROY) {
                    pending?.complete(false)
                    pending = null
                }
            },
        )
    }

    override fun shouldShowRequestPermissionRationale(permission: String): Boolean =
        activity.shouldShowRequestPermissionRationale(permission)

    override suspend fun requestPermission(permission: String): Boolean = mutex.withLock {
        withContext(Dispatchers.Main) {
            val result = CompletableDeferred<Boolean>()
            pending = result
            launcher.launch(permission)
            result.await()
        }
    }
}
