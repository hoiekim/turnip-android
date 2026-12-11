package com.hoiekim.turnip.camera

/**
 * One capture permission's state in the four terms iOS's `AVAuthorizationStatus` uses, which [CameraAccessState]
 * collapses. On Android ([SystemCameraAuthorization]): a granted runtime permission is [authorized]; a camera the
 * device policy disables is [restricted]; a permission never asked for, or one the system still lets the app ask for
 * again, is [notDetermined]; one the user refused for good is [denied].
 */
enum class CaptureAuthorizationStatus {
    notDetermined,
    restricted,
    denied,
    authorized,
}

/**
 * Combined camera + microphone authorization, collapsed the way `PhotoLibraryAuthorization` collapses the gallery's
 * status — a recording needs both, so the UI only ever needs one three-way state rather than two statuses.
 */
sealed class CameraAccessState {
    data object NotDetermined : CameraAccessState()

    data object Authorized : CameraAccessState()

    data class Denied(val restricted: Boolean) : CameraAccessState()

    companion object {
        /**
         * Swift's `init(video:audio:)`. The branch order is load-bearing: a restricted side wins over an unasked one.
         */
        operator fun invoke(video: CaptureAuthorizationStatus, audio: CaptureAuthorizationStatus): CameraAccessState =
            if (video == CaptureAuthorizationStatus.authorized && audio == CaptureAuthorizationStatus.authorized) {
                Authorized
            } else if (
                video == CaptureAuthorizationStatus.restricted || audio == CaptureAuthorizationStatus.restricted
            ) {
                Denied(restricted = true)
            } else if (
                video == CaptureAuthorizationStatus.notDetermined || audio == CaptureAuthorizationStatus.notDetermined
            ) {
                NotDetermined
            } else {
                Denied(restricted = false)
            }
    }
}
