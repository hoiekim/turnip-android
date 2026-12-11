package com.hoiekim.turnip.home

import com.hoiekim.turnip.photos.PhotoLibraryChange
import com.hoiekim.turnip.photos.PhotoLibraryChangeObserver

/**
 * The media library calls its change observers on a background thread. This adapter keeps that out of the
 * main-thread view model: it just forwards each change to a closure, and the view model hops to the main thread
 * itself.
 */
class PhotoLibraryChangeForwarder(private val onChange: (PhotoLibraryChange) -> Unit) : PhotoLibraryChangeObserver {
    override fun photoLibraryDidChange(changeInstance: PhotoLibraryChange) {
        onChange(changeInstance)
    }
}
