package com.hoiekim.turnip.home

import com.hoiekim.turnip.photos.PhotoLibraryAuthorization
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class VideoLibrarySpinachSelectionTests {
    @get:Rule
    val main = MainDispatcherRule()

    @Test
    fun testToggleGalleryModeAndMultiSelectionOrder() {
        val viewModel = VideoLibraryViewModel(
            library = FakePhotoLibrary(),
            authorization = PhotoLibraryAuthorization.Authorized,
        )
        assertEquals(GalleryMode.turnip, viewModel.galleryMode)
        assertFalse(viewModel.hasSpinachSelection)

        // Selection is ignored in Turnip mode.
        viewModel.toggleSpinachSelection("clip-1")
        assertTrue(viewModel.selectedSpinachIdentifiers.isEmpty())

        viewModel.toggleGalleryMode()
        assertEquals(GalleryMode.spinach, viewModel.galleryMode)

        viewModel.toggleSpinachSelection("clip-1")
        assertEquals(listOf("clip-1"), viewModel.selectedSpinachIdentifiers)
        assertEquals(1, viewModel.spinachSelectionOrder("clip-1"))
        assertTrue(viewModel.hasSpinachSelection)
        assertFalse(viewModel.canStartSpinachPatch)

        viewModel.toggleSpinachSelection("clip-2")
        viewModel.toggleSpinachSelection("clip-3")
        assertEquals(listOf("clip-1", "clip-2", "clip-3"), viewModel.selectedSpinachIdentifiers)
        assertEquals(2, viewModel.spinachSelectionOrder("clip-2"))
        assertEquals(3, viewModel.spinachSelectionOrder("clip-3"))
        assertTrue(viewModel.canStartSpinachPatch)

        // Deselecting an earlier item preserves order and shifts later badges down.
        viewModel.toggleSpinachSelection("clip-2")
        assertEquals(listOf("clip-1", "clip-3"), viewModel.selectedSpinachIdentifiers)
        assertNull(viewModel.spinachSelectionOrder("clip-2"))
        assertEquals(2, viewModel.spinachSelectionOrder("clip-3"))

        // Switching back to Turnip clears selection.
        viewModel.toggleGalleryMode()
        assertEquals(GalleryMode.turnip, viewModel.galleryMode)
        assertTrue(viewModel.selectedSpinachIdentifiers.isEmpty())
        assertFalse(viewModel.hasSpinachSelection)
    }

    @Test
    fun testVideoTileAccessibilityLabelIncludesSelectionOrder() {
        val label = VideoTileView.accessibilityLabel(
            spokenDuration = "8 seconds",
            creationDate = null,
            isResolving = false,
            selectionOrder = 2,
        )
        assertEquals("Video, 8 seconds, selected 2", label)
    }
}
