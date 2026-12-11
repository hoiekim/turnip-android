package com.hoiekim.turnip.trickdetection

import com.hoiekim.turnip.foundation.uuidString
import com.hoiekim.turnip.photos.PhotoLibraryAuthorization
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.util.UUID

class ClipPhotosSaverTests {
    private fun missingFileURL(): File =
        File(System.getProperty("java.io.tmpdir"), "${UUID.randomUUID().uuidString}.mp4")

    @Test
    fun testSaveVideoThrowsMissingInputFileWithoutAskingForAuthorization() = runTest {
        // The authorization closure fails the test if called: the missing-file check must short-circuit before any
        // gallery prompt.
        val saver = ClipPhotosSaver()
        saver.authorization = {
            fail("authorization must not be requested for a missing file")
            PhotoLibraryAuthorization.Denied(restricted = false)
        }

        try {
            saver.saveVideo(missingFileURL())
            fail("expected MissingInputFile")
        } catch (error: ClipPhotosSaveError) {
            if (error !is ClipPhotosSaveError.MissingInputFile) fail("wrong error: $error")
        }
    }

    @Test
    fun testSaveVideoThrowsTypedDenialWhenAuthorizationIsDenied() = runTest {
        val saver = ClipPhotosSaver()
        saver.authorization = { PhotoLibraryAuthorization.Denied(restricted = false) }
        val url = missingFileURL()
        url.writeBytes(ByteArray(0))

        try {
            saver.saveVideo(url)
            fail("expected AuthorizationDenied")
        } catch (error: ClipPhotosSaveError) {
            assertEquals(ClipPhotosSaveError.AuthorizationDenied(restricted = false), error)
        } finally {
            url.delete()
        }
    }

    @Test
    fun testSaveVideoMarksARestrictedDenialSoTheUICanSkipSettings() = runTest {
        val saver = ClipPhotosSaver()
        saver.authorization = { PhotoLibraryAuthorization.Denied(restricted = true) }
        val url = missingFileURL()
        url.writeBytes(ByteArray(0))

        try {
            saver.saveVideo(url)
            fail("expected AuthorizationDenied")
        } catch (error: ClipPhotosSaveError) {
            assertEquals(ClipPhotosSaveError.AuthorizationDenied(restricted = true), error)
        } finally {
            url.delete()
        }
    }
}
