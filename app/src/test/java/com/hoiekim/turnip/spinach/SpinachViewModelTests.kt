package com.hoiekim.turnip.spinach

import com.hoiekim.turnip.home.AppDirectoriesRule
import com.hoiekim.turnip.home.MainDispatcherRule
import com.hoiekim.turnip.media.AVURLAsset
import com.hoiekim.turnip.trickdetection.TrickWindow
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.File

class SpinachViewModelTests {
    @get:Rule
    val main = MainDispatcherRule()

    @get:Rule
    val directories = AppDirectoriesRule()

    @Test
    fun testSingleClipTrimOnlyUpdatesSelectedClip() {
        val first = SpinachClip.create(assetIdentifier = "a", sourceDuration = 4.0)
        val second = SpinachClip.create(assetIdentifier = "b", sourceDuration = 6.0)
        val viewModel = SpinachViewModel(initialClips = listOf(first, second))

        viewModel.selectClip(second.id)
        assertEquals(1.0, viewModel.trimStart(1.0), 1e-6)
        assertEquals(3.5, viewModel.trimEnd(3.5), 1e-6)
        viewModel.finishTrim()

        assertEquals(TrickWindow(0.0, 4.0), viewModel.clips[0].window)
        assertEquals(1.0, viewModel.clips[1].window.startTime, 1e-6)
        assertEquals(3.5, viewModel.clips[1].window.endTime, 1e-6)
        assertEquals(6.5, viewModel.totalDuration, 1e-6)
    }

    @Test
    fun testAllClipsTrimAppliesAbsoluteWindowClampedPerClip() {
        val shortClip = SpinachClip.create(assetIdentifier = "short", sourceDuration = 2.0)
        val mediumClip = SpinachClip.create(assetIdentifier = "med", sourceDuration = 3.5)
        val longClip = SpinachClip.create(assetIdentifier = "long", sourceDuration = 6.0)
        val viewModel = SpinachViewModel(initialClips = listOf(shortClip, mediumClip, longClip))

        viewModel.setRangeScope(SpinachRangeScope.all)
        assertEquals(0.5, viewModel.trimStart(0.5), 1e-6)
        assertEquals(3.0, viewModel.trimEnd(3.0), 1e-6)
        viewModel.finishTrim()

        assertEquals(0.5, viewModel.sharedWindow.startTime, 1e-6)
        assertEquals(3.0, viewModel.sharedWindow.endTime, 1e-6)
        assertTrue(viewModel.sharedWindowClampsShorterClips)

        assertEquals(0.5, viewModel.clips[0].window.startTime, 1e-6)
        assertEquals(2.0, viewModel.clips[0].window.endTime, 1e-6)
        assertEquals(0.5, viewModel.clips[1].window.startTime, 1e-6)
        assertEquals(3.0, viewModel.clips[1].window.endTime, 1e-6)
        assertEquals(0.5, viewModel.clips[2].window.startTime, 1e-6)
        assertEquals(3.0, viewModel.clips[2].window.endTime, 1e-6)
    }

    @Test
    fun testReorderAndRemoveClipsKeepSelectionValid() {
        val first = SpinachClip.create(assetIdentifier = "a", sourceDuration = 3.0)
        val second = SpinachClip.create(assetIdentifier = "b", sourceDuration = 4.0)
        val third = SpinachClip.create(assetIdentifier = "c", sourceDuration = 5.0)
        val viewModel = SpinachViewModel(initialClips = listOf(first, second, third))

        viewModel.selectClip(first.id)
        viewModel.moveSelectedClip(1)
        assertEquals(listOf("b", "a", "c"), viewModel.clips.map { it.assetIdentifier })
        assertEquals(first.id, viewModel.selectedClipID)

        viewModel.removeClip(first.id)
        assertEquals(listOf("b", "c"), viewModel.clips.map { it.assetIdentifier })
        assertEquals(third.id, viewModel.selectedClipID)

        viewModel.removeClip(third.id)
        assertEquals(1, viewModel.clips.size)
        viewModel.removeClip(second.id)
        assertEquals(1, viewModel.clips.size)
    }

    @Test
    fun testResetRangeInAllModeResetsEveryClip() {
        val first = SpinachClip.create(assetIdentifier = "a", sourceDuration = 3.0)
        val second = SpinachClip.create(assetIdentifier = "b", sourceDuration = 5.0)
        val viewModel = SpinachViewModel(initialClips = listOf(first, second))

        viewModel.setRangeScope(SpinachRangeScope.all)
        viewModel.trimStart(1.0)
        viewModel.trimEnd(2.5)
        viewModel.resetRange()

        assertEquals(TrickWindow(0.0, 5.0), viewModel.sharedWindow)
        assertEquals(TrickWindow(0.0, 3.0), viewModel.clips[0].window)
        assertEquals(TrickWindow(0.0, 5.0), viewModel.clips[1].window)
    }

    @Test
    fun testSaveCollageExportsAndSavesWithAlbumAndAudioChoice() = runTest {
        val first = SpinachClip.create(assetIdentifier = "a", sourceDuration = 2.0)
        val second = SpinachClip.create(assetIdentifier = "b", sourceDuration = 3.0)
        val dummyAsset = AVURLAsset(File("/dev/null"))

        var exportedAudioFlag: Boolean? = null
        var savedAlbum: String? = null
        var exportedCount = 0

        val viewModel = SpinachViewModel(
            initialClips = listOf(first, second),
            sourceAssets = mapOf(first.id to dummyAsset, second.id to dummyAsset),
            exportPatch = { segments, includeAudio, directory, progress ->
                exportedCount = segments.size
                exportedAudioFlag = includeAudio
                progress(0.5)
                directory.mkdirs()
                val out = File(directory, "patched.mp4")
                out.writeText("mp4")
                progress(1.0)
                out
            },
            saveVideoToGallery = { _, album ->
                savedAlbum = album
                "saved-id"
            },
            albumDestination = { "Turnip" },
            scope = this,
        )

        viewModel.toggleAudio()
        assertFalse(viewModel.includeAudio)

        viewModel.saveCollage()
        advanceUntilIdle()

        assertEquals(2, exportedCount)
        assertEquals(false, exportedAudioFlag)
        assertEquals("Turnip", savedAlbum)
        assertTrue(viewModel.hasSavedExport)
        assertTrue(viewModel.savedNoticeVisible)
        assertNull(viewModel.errorMessage)
    }

    @Test
    fun testAppendClipsSelectsFirstAddedAndExpandsUntrimmedSharedWindow() {
        val first = SpinachClip.create(assetIdentifier = "a", sourceDuration = 3.0)
        val second = SpinachClip.create(assetIdentifier = "b", sourceDuration = 4.0)
        val viewModel = SpinachViewModel(initialClips = listOf(first, second))

        val third = SpinachClip.create(assetIdentifier = "c", sourceDuration = 7.0)
        val fourth = SpinachClip.create(assetIdentifier = "d", sourceDuration = 2.5)
        viewModel.appendClips(listOf(third, fourth))

        assertEquals(listOf("a", "b", "c", "d"), viewModel.clips.map { it.assetIdentifier })
        assertEquals(third.id, viewModel.selectedClipID)
        assertEquals(2, viewModel.activePlaybackClipIndex)
        assertEquals(TrickWindow(0.0, 7.0), viewModel.sharedWindow)
        assertEquals(TrickWindow(0.0, 7.0), viewModel.clips[2].window)
        assertEquals(TrickWindow(0.0, 2.5), viewModel.clips[3].window)
    }

    @Test
    fun testAppendClipsInAllScopeAppliesActiveSharedWindow() {
        val first = SpinachClip.create(assetIdentifier = "a", sourceDuration = 5.0)
        val second = SpinachClip.create(assetIdentifier = "b", sourceDuration = 6.0)
        val viewModel = SpinachViewModel(initialClips = listOf(first, second))

        viewModel.setRangeScope(SpinachRangeScope.all)
        viewModel.trimStart(1.0)
        viewModel.trimEnd(3.0)
        viewModel.finishTrim()

        val shortAdded = SpinachClip.create(assetIdentifier = "short", sourceDuration = 2.0)
        val longAdded = SpinachClip.create(assetIdentifier = "long", sourceDuration = 8.0)
        viewModel.appendClips(listOf(shortAdded, longAdded))

        assertEquals(4, viewModel.clips.size)
        assertEquals(shortAdded.id, viewModel.selectedClipID)
        assertEquals(1.0, viewModel.sharedWindow.startTime, 1e-6)
        assertEquals(3.0, viewModel.sharedWindow.endTime, 1e-6)
        assertEquals(1.0, viewModel.clips[2].window.startTime, 1e-6)
        assertEquals(2.0, viewModel.clips[2].window.endTime, 1e-6)
        assertEquals(1.0, viewModel.clips[3].window.startTime, 1e-6)
        assertEquals(3.0, viewModel.clips[3].window.endTime, 1e-6)
    }

    @Test
    fun testAddClipsResolvesAppendsAndIncludesNewClipsInExport() = runTest {
        val first = SpinachClip.create(assetIdentifier = "a", sourceDuration = 2.0)
        val dummyAsset = AVURLAsset(File("/dev/null"))
        val addedSource = SpinachSourceClip(
            assetIdentifier = "b",
            asset = dummyAsset,
            sourceDuration = 4.0,
            displaySize = com.hoiekim.turnip.foundation.CGSize(1080.0, 1920.0),
            hasAudio = true,
        )
        var exportedCount = 0

        val viewModel = SpinachViewModel(
            initialClips = listOf(first),
            sourceAssets = mapOf(first.id to dummyAsset),
            exportPatch = { segments, _, directory, _ ->
                exportedCount = segments.size
                directory.mkdirs()
                val out = File(directory, "patched.mp4")
                out.writeText("mp4")
                out
            },
            scope = this,
        )

        viewModel.addClips(listOf("b")) { _, onProgress ->
            onProgress(SpinachResolutionProgress(currentIndex = 0, totalCount = 1))
            listOf(addedSource)
        }
        advanceUntilIdle()

        assertEquals(listOf(first.id, addedSource.id), viewModel.clips.map { it.id })
        assertEquals(addedSource.id, viewModel.selectedClipID)
        assertNull(viewModel.addClipsErrorMessage)

        viewModel.saveCollage()
        advanceUntilIdle()
        assertEquals(2, exportedCount)
    }
}
