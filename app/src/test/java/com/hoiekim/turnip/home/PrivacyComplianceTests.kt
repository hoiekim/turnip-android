package com.hoiekim.turnip.home

import com.hoiekim.turnip.media.AVURLAsset
import com.hoiekim.turnip.foundation.AppDirectories
import com.hoiekim.turnip.foundation.uuidString
import com.hoiekim.turnip.media.SelectedVideo
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.util.UUID

/**
 * The temp export's lifetime rules from `docs/PRIVACY.md`, held against `VideoLibraryViewModel.path`.
 *
 * The iOS suite also asserts three things about the shipped bundle — that `PrivacyInfo.xcprivacy` is copied into
 * it, the data types that manifest declares, and that `ITSAppUsesNonExemptEncryption` is `NO`. Those are App Store
 * submission artifacts with no Android counterpart in this part (the Play data-safety form is filled in the
 * console, not shipped in the APK), so those three cases are not ported.
 */
class PrivacyComplianceTests {
    @get:Rule
    val main = MainDispatcherRule()

    @get:Rule
    val directories = AppDirectoriesRule()

    /**
     * The temp export's lifetime is the resolved asset's lifetime on `VideoLibraryViewModel.path`: popping the
     * `SelectedVideo` must delete the file even though no analysis ever ran. (Browse-and-back-out is the dominant
     * interaction, not an edge case.)
     */
    @Test
    fun poppingSelectedVideoDeletesItsTempExport() {
        val file = File(
            AppDirectories.temporary,
            "${PhotoVideoResolver.temporaryExportFilenamePrefix}${UUID.randomUUID().uuidString}.mov",
        )
        assertTrue(file.createNewFile())
        file.writeText("x")

        try {
            val viewModel = VideoLibraryViewModel(library = FakePhotoLibrary())
            viewModel.path = listOf(SelectedVideo(assetIdentifier = "test", asset = AVURLAsset(file), duration = 1.0))
            assertTrue("appending must not delete the export", file.exists())

            viewModel.path = emptyList()
            assertFalse("popping the SelectedVideo must delete its temp export", file.exists())
        } finally {
            file.delete()
        }
    }

    /**
     * The path-shrink cleanup must not touch a file that merely *looks* like a composition export: this one carries
     * `temporaryExportFilenamePrefix` but lives outside tmp/, so the directory half of `deleteTemporaryExport`'s
     * guard is what spares it. Deleting the guard (or checking only the prefix) makes this go red — the file is
     * real, so the assertion can actually observe the deletion.
     */
    @Test
    fun poppingSelectedVideoKeepsPrefixedFileOutsideTemporaryDirectory() {
        val dir = File(AppDirectories.temporary, UUID.randomUUID().uuidString)
        dir.mkdirs()
        try {
            val file = File(dir, "${PhotoVideoResolver.temporaryExportFilenamePrefix}${UUID.randomUUID().uuidString}.mov")
            assertTrue(file.createNewFile())
            file.writeText("x")

            val viewModel = VideoLibraryViewModel(library = FakePhotoLibrary())
            viewModel.path = listOf(SelectedVideo(assetIdentifier = "test", asset = AVURLAsset(file), duration = 1.0))

            viewModel.path = emptyList()
            assertTrue("popping the SelectedVideo must not delete a prefixed file outside tmp/", file.exists())
        } finally {
            dir.deleteRecursively()
        }
    }
}
