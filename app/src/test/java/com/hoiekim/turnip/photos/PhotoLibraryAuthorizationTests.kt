package com.hoiekim.turnip.photos

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PhotoLibraryAuthorizationTests {
    @Test
    fun mapsEachLibraryStatus() {
        assertEquals(
            PhotoLibraryAuthorization.NotDetermined,
            PhotoLibraryAuthorization(PhotoLibraryAuthorizationStatus.notDetermined),
        )
        assertEquals(
            PhotoLibraryAuthorization.Authorized,
            PhotoLibraryAuthorization(PhotoLibraryAuthorizationStatus.authorized),
        )
        assertEquals(PhotoLibraryAuthorization.Limited, PhotoLibraryAuthorization(PhotoLibraryAuthorizationStatus.limited))
        assertEquals(
            PhotoLibraryAuthorization.Denied(restricted = false),
            PhotoLibraryAuthorization(PhotoLibraryAuthorizationStatus.denied),
        )
        assertEquals(
            PhotoLibraryAuthorization.Denied(restricted = true),
            PhotoLibraryAuthorization(PhotoLibraryAuthorizationStatus.restricted),
        )
    }

    @Test
    fun onlyAuthorizedAndLimitedCanReadLibrary() {
        assertTrue(PhotoLibraryAuthorization.Authorized.canReadLibrary)
        assertTrue(PhotoLibraryAuthorization.Limited.canReadLibrary)
        assertFalse(PhotoLibraryAuthorization.NotDetermined.canReadLibrary)
        assertFalse(PhotoLibraryAuthorization.Denied(restricted = false).canReadLibrary)
        assertFalse(PhotoLibraryAuthorization.Denied(restricted = true).canReadLibrary)
    }
}
