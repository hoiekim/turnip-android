package com.hoiekim.turnip.photos

/**
 * The access states docs/UIUX.md § "Home / Video Gallery" requires Home to tell apart, collapsed from the media
 * library's [PhotoLibraryAuthorizationStatus] (itself read off Android's media permissions). Kept as its own type
 * so the mapping is unit-testable and the views never switch on the raw permission state.
 */
sealed class PhotoLibraryAuthorization {
    /** The system prompt hasn't been shown yet — Home should request access on appear. */
    data object NotDetermined : PhotoLibraryAuthorization()

    /** Full library read access (`READ_MEDIA_VIDEO`, or `READ_EXTERNAL_STORAGE` before Android 13): every video. */
    data object Authorized : PhotoLibraryAuthorization()

    /**
     * The user granted a subset of the library (Android 14's `READ_MEDIA_VISUAL_USER_SELECTED`, iOS's Limited
     * access): render that subset plus an affordance to grant more (the system picker,
     * `PhotoLibrary.presentLimitedLibraryPicker`).
     */
    data object Limited : PhotoLibraryAuthorization()

    /**
     * No access. There's no picker fallback once Home *is* the gallery, so this is an empty state. [restricted] is
     * true when a device policy (work profile, parental controls) blocks access — the user can't fix it from
     * system settings, so the empty state shouldn't send them there.
     */
    data class Denied(val restricted: Boolean) : PhotoLibraryAuthorization()

    /** Whether a library fetch will return anything — true for both full and limited access. */
    val canReadLibrary: Boolean
        get() = when (this) {
            Authorized, Limited -> true
            NotDetermined, is Denied -> false
        }

    companion object {
        /** `init(_ status: PHAuthorizationStatus)`: call sites read `PhotoLibraryAuthorization(status)`. */
        operator fun invoke(status: PhotoLibraryAuthorizationStatus): PhotoLibraryAuthorization = when (status) {
            PhotoLibraryAuthorizationStatus.notDetermined -> NotDetermined
            PhotoLibraryAuthorizationStatus.authorized -> Authorized
            PhotoLibraryAuthorizationStatus.limited -> Limited
            PhotoLibraryAuthorizationStatus.denied -> Denied(restricted = false)
            PhotoLibraryAuthorizationStatus.restricted -> Denied(restricted = true)
        }
    }
}
