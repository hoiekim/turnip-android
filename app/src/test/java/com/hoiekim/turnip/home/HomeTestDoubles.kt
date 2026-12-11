package com.hoiekim.turnip.home

import android.graphics.Bitmap
import com.hoiekim.turnip.foundation.AppDirectories
import com.hoiekim.turnip.foundation.CGSize
import com.hoiekim.turnip.foundation.TimeInterval
import com.hoiekim.turnip.photos.ExportSession
import com.hoiekim.turnip.photos.ImageContentMode
import com.hoiekim.turnip.photos.ImageRequestInfo
import com.hoiekim.turnip.photos.ImageRequestOptions
import com.hoiekim.turnip.photos.MediaAsset
import com.hoiekim.turnip.photos.MediaAssetCollection
import com.hoiekim.turnip.photos.MediaFetchOptions
import com.hoiekim.turnip.photos.MediaFetchResult
import com.hoiekim.turnip.photos.PhotoCachingImageManager
import com.hoiekim.turnip.photos.PhotoLibrary
import com.hoiekim.turnip.photos.PhotoLibraryAccessLevel
import com.hoiekim.turnip.photos.PhotoLibraryAuthorizationStatus
import com.hoiekim.turnip.photos.PhotoLibraryChangeObserver
import com.hoiekim.turnip.photos.RequestedVideo
import com.hoiekim.turnip.photos.VideoRequestOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.rules.TemporaryFolder
import org.junit.rules.TestWatcher
import org.junit.runner.Description

/**
 * A media library with full access and nothing in it, for view models whose tests never fetch. The iOS tests
 * construct `VideoLibraryViewModel()` against the real `PHPhotoLibrary`, reading its status without prompting;
 * a JVM test has no library to read, so it hands the model this one.
 */
class FakePhotoLibrary(
    private val status: PhotoLibraryAuthorizationStatus = PhotoLibraryAuthorizationStatus.authorized,
) : PhotoLibrary {
    override fun authorizationStatus(accessLevel: PhotoLibraryAccessLevel) = status

    override suspend fun requestAuthorization(accessLevel: PhotoLibraryAccessLevel) = status

    override suspend fun presentLimitedLibraryPicker() = status

    override fun fetchAssets(options: MediaFetchOptions): MediaFetchResult = ListFetchResult(emptyList())

    override fun fetchAssets(collection: MediaAssetCollection, options: MediaFetchOptions): MediaFetchResult =
        ListFetchResult(emptyList())

    override fun fetchAssets(localIdentifiers: List<String>): MediaFetchResult = ListFetchResult(emptyList())

    override fun fetchAssetCollections(): List<MediaAssetCollection> = emptyList()

    override suspend fun deleteAssets(assets: List<MediaAsset>) {}

    override fun register(observer: PhotoLibraryChangeObserver) {}

    override fun unregisterChangeObserver(observer: PhotoLibraryChangeObserver) {}
}

/** A fetch result over a list. */
class ListFetchResult(private val assets: List<MediaAsset>) : MediaFetchResult {
    override val count: Int get() = assets.size

    override fun objects(indices: IntRange): List<MediaAsset> = assets.slice(indices)

    override fun objectAt(index: Int): MediaAsset = assets[index]
}

/**
 * An image manager that takes every request and answers none, for tests to override what they script — the shape
 * of the iOS tests' `PHImageManager` / `PHCachingImageManager` subclasses, which override only what they need.
 */
open class StubImageManager : PhotoCachingImageManager {
    override var allowsCachingHighQualityImages: Boolean = true

    override fun requestAVAsset(
        asset: MediaAsset,
        options: VideoRequestOptions,
        resultHandler: (RequestedVideo?, ImageRequestInfo?) -> Unit,
    ): Int = 0

    override fun requestExportSession(
        asset: MediaAsset,
        options: VideoRequestOptions,
        exportPreset: String,
        resultHandler: (ExportSession?, ImageRequestInfo?) -> Unit,
    ): Int = 0

    override fun requestImage(
        asset: MediaAsset,
        targetSize: CGSize,
        contentMode: ImageContentMode,
        options: ImageRequestOptions?,
        resultHandler: (Bitmap?, ImageRequestInfo?) -> Unit,
    ): Int = 0

    override fun cancelImageRequest(requestID: Int) {}

    override fun startCachingImages(
        assets: List<MediaAsset>,
        targetSize: CGSize,
        contentMode: ImageContentMode,
        options: ImageRequestOptions?,
    ) {}

    override fun stopCachingImages(
        assets: List<MediaAsset>,
        targetSize: CGSize,
        contentMode: ImageContentMode,
        options: ImageRequestOptions?,
    ) {}

    override fun stopCachingImagesForAllAssets() {}
}

/** A library video carrying only what a test reads off one: its identifier, and its length. */
fun stubAsset(identifier: String, duration: TimeInterval = 0.0): MediaAsset =
    MediaAsset(localIdentifier = identifier, contentUri = MediaAsset.contentUriFor(identifier), duration = duration)

/**
 * The main dispatcher as a [StandardTestDispatcher], for the iOS `@MainActor` tests: a coroutine a view model
 * launches is queued, as a Swift `Task` is, and runs when the test advances the scheduler.
 */
class MainDispatcherRule(val dispatcher: TestDispatcher = StandardTestDispatcher()) : TestWatcher() {
    override fun starting(description: Description) {
        Dispatchers.setMain(dispatcher)
    }

    override fun finished(description: Description) {
        Dispatchers.resetMain()
    }
}

/** Points `AppDirectories` at a fresh folder for the test: the iOS tests' `URL.temporaryDirectory`. */
class AppDirectoriesRule : TemporaryFolder() {
    override fun before() {
        super.before()
        AppDirectories.useRootForTests(root)
    }

    override fun after() {
        AppDirectories.useRootForTests(null)
        super.after()
    }
}
