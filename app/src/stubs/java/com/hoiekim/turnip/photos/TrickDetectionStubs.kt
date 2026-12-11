package com.hoiekim.turnip.photos

// Stubs for the trickdetection part (docs/PORTING.md §7): Turnip/Photos/PhotoLibraryAuthorization.swift's cases,
// mirrored by PORTING.md's naming rules. Deleted when the photos port merges.

sealed class PhotoLibraryAuthorization {
    data object NotDetermined : PhotoLibraryAuthorization()

    data object Authorized : PhotoLibraryAuthorization()

    data object Limited : PhotoLibraryAuthorization()

    data class Denied(val restricted: Boolean) : PhotoLibraryAuthorization()
}
