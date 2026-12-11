package com.hoiekim.turnip.camera

import android.Manifest
import android.app.admin.DevicePolicyManager
import android.content.Context
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import com.hoiekim.turnip.foundation.AppEnvironment
import com.hoiekim.turnip.foundation.KeyValueStore
import com.hoiekim.turnip.foundation.TurnipLog

/** The two capture permissions a recording needs, iOS's `AVMediaType.video` and `.audio`. */
enum class CaptureMediaType {
    video,
    audio,
}

/**
 * Capture permission status and the request for it, `AVCaptureDevice.authorizationStatus(for:)` and
 * `requestAccess(for:)`: [SystemCameraAuthorization] on the device, a fake in tests.
 */
interface CameraAuthorization {
    fun authorizationStatus(mediaType: CaptureMediaType): CaptureAuthorizationStatus

    /** Asks the user, when the system still lets the app ask; true when access is granted. */
    suspend fun requestAccess(mediaType: CaptureMediaType): Boolean
}

/**
 * What only an activity can do for the permission flow — the system's runtime-permission prompt and its rationale
 * flag. The app's activity implements it (an `ActivityResultContracts.RequestPermission` launcher registered in
 * `onCreate`) and installs it in [SystemCameraAuthorization.prompt].
 */
interface CameraPermissionPrompt {
    fun shouldShowRequestPermissionRationale(permission: String): Boolean

    /** Shows the system prompt for [permission]; true when the user granted it. */
    suspend fun requestPermission(permission: String): Boolean
}

/**
 * The `CAMERA` and `RECORD_AUDIO` runtime permissions in [CaptureAuthorizationStatus]'s terms. Android can't tell a
 * permission never asked for from one refused for good, so the store remembers which were asked; one asked before
 * that the system will still prompt for (its rationale flag is up) stays [CaptureAuthorizationStatus.notDetermined],
 * so the camera asks again as Android allows. A camera the device policy disables is
 * [CaptureAuthorizationStatus.restricted].
 */
object SystemCameraAuthorization : CameraAuthorization {
    /** Set by the app's activity while it exists; requests made without one are refused (and logged). */
    @Volatile
    var prompt: CameraPermissionPrompt? = null

    private val logger = TurnipLog("Camera")
    private val defaults: KeyValueStore get() = KeyValueStore.standard
    private val context: Context get() = AppEnvironment.appContext

    override fun authorizationStatus(mediaType: CaptureMediaType): CaptureAuthorizationStatus {
        val permission = permission(mediaType)
        if (ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED) {
            return CaptureAuthorizationStatus.authorized
        }
        if (mediaType == CaptureMediaType.video && isCameraDisabledByPolicy()) {
            return CaptureAuthorizationStatus.restricted
        }
        if (defaults.getBoolean(requestedKey(permission)) != true) {
            return CaptureAuthorizationStatus.notDetermined
        }
        return if (prompt?.shouldShowRequestPermissionRationale(permission) == true) {
            CaptureAuthorizationStatus.notDetermined
        } else {
            CaptureAuthorizationStatus.denied
        }
    }

    override suspend fun requestAccess(mediaType: CaptureMediaType): Boolean {
        val permission = permission(mediaType)
        val prompt = prompt ?: run {
            logger.fault("No permission prompt is installed; $permission can't be requested")
            return false
        }
        defaults.putBoolean(requestedKey(permission), true)
        return prompt.requestPermission(permission)
    }

    private fun permission(mediaType: CaptureMediaType): String = when (mediaType) {
        CaptureMediaType.video -> Manifest.permission.CAMERA
        CaptureMediaType.audio -> Manifest.permission.RECORD_AUDIO
    }

    private fun requestedKey(permission: String) = "camera.permissionRequested.$permission"

    private fun isCameraDisabledByPolicy(): Boolean =
        context.getSystemService(DevicePolicyManager::class.java)?.getCameraDisabled(null) == true
}
