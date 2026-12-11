package com.hoiekim.turnip.photos

import android.app.Activity
import android.content.IntentSender
import androidx.activity.ComponentActivity
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * [PhotoLibraryPresenter] over an activity's result launchers: the permission dialog and the system confirmation
 * an `IntentSender` carries. Construct it in `onCreate` (launchers must be registered before the activity
 * starts) and hand it to `PhotoLibrary.shared.presenter`:
 *
 * ```
 * PhotoLibrary.shared.presenter = ActivityPhotoLibraryPresenter(this)
 * ```
 *
 * One dialog at a time; a request still waiting when the activity is destroyed answers as declined.
 */
class ActivityPhotoLibraryPresenter(activity: ComponentActivity) : PhotoLibraryPresenter {
    private val mutex = Mutex()
    private var pendingPermissions: CompletableDeferred<Map<String, Boolean>>? = null
    private var pendingIntentSender: CompletableDeferred<Boolean>? = null

    private val permissionLauncher: ActivityResultLauncher<Array<String>> =
        activity.registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { grants ->
            pendingPermissions?.complete(grants)
            pendingPermissions = null
        }

    private val intentSenderLauncher: ActivityResultLauncher<IntentSenderRequest> =
        activity.registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
            pendingIntentSender?.complete(result.resultCode == Activity.RESULT_OK)
            pendingIntentSender = null
        }

    init {
        activity.lifecycle.addObserver(
            LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_DESTROY) {
                    pendingPermissions?.complete(emptyMap())
                    pendingPermissions = null
                    pendingIntentSender?.complete(false)
                    pendingIntentSender = null
                }
            },
        )
    }

    override suspend fun requestPermissions(permissions: List<String>): Map<String, Boolean> = mutex.withLock {
        withContext(Dispatchers.Main) {
            val result = CompletableDeferred<Map<String, Boolean>>()
            pendingPermissions = result
            permissionLauncher.launch(permissions.toTypedArray())
            result.await()
        }
    }

    override suspend fun startIntentSender(intentSender: IntentSender): Boolean = mutex.withLock {
        withContext(Dispatchers.Main) {
            val result = CompletableDeferred<Boolean>()
            pendingIntentSender = result
            intentSenderLauncher.launch(IntentSenderRequest.Builder(intentSender).build())
            result.await()
        }
    }
}
