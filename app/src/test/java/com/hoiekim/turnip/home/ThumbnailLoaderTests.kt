package com.hoiekim.turnip.home

import android.graphics.Bitmap
import com.hoiekim.turnip.foundation.CGSize
import com.hoiekim.turnip.photos.ImageContentMode
import com.hoiekim.turnip.photos.ImageRequestInfo
import com.hoiekim.turnip.photos.ImageRequestOptions
import com.hoiekim.turnip.photos.MediaAsset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class ThumbnailLoaderTests {
    @Test
    fun prefetchRangeIsCenteredAndClampedToBounds() {
        assertEquals(40..<61, ThumbnailLoader.prefetchRange(50, count = 200, radius = 10))
        // Near the start: clamps at 0, does not shift the upper bound to compensate.
        assertEquals(0..<14, ThumbnailLoader.prefetchRange(3, count = 200, radius = 10))
        // Near the end: clamps at count.
        assertEquals(185..<200, ThumbnailLoader.prefetchRange(195, count = 200, radius = 10))
        // Window larger than the list: the whole list.
        assertEquals(0..<5, ThumbnailLoader.prefetchRange(2, count = 5, radius = 10))
    }

    @Test
    fun prefetchRangeHandlesDegenerateInputs() {
        assertTrue(ThumbnailLoader.prefetchRange(0, count = 0, radius = 10).isEmpty())
        // An out-of-range index (stale after a library change) is clamped rather than throwing.
        assertEquals(16..<20, ThumbnailLoader.prefetchRange(500, count = 20, radius = 3))
        assertEquals(0..<4, ThumbnailLoader.prefetchRange(-4, count = 20, radius = 3))
        assertEquals(5..<6, ThumbnailLoader.prefetchRange(5, count = 20, radius = 0))
    }
}

/**
 * Exercises the caching calls themselves rather than the window arithmetic: which assets are handed to
 * `startCachingImages` / `stopCachingImages`, and when the cache is dropped wholesale.
 */
class ThumbnailLoaderCachingTests {
    private lateinit var manager: RecordingCachingImageManager
    private lateinit var loader: ThumbnailLoader

    @Before
    fun setUp() {
        manager = RecordingCachingImageManager()
        loader = ThumbnailLoader(manager)
    }

    @Test
    fun nothingIsCachedUntilATileHasRequestedAnImage() {
        // The tile size is learned from the first request; before it there is no size to cache at.
        loader.tileAppeared(40, assets(count = 200))

        assertTrue(manager.started.isEmpty())
        assertTrue(manager.stopped.isEmpty())
    }

    @Test
    fun firstWindowCachesExactlyTheClampedRange() {
        val list = assets(count = 200)
        primeTileSize(list[0])

        loader.tileAppeared(40, list)

        assertEquals(1, manager.started.size)
        assertEquals((22..58).map { "asset-$it" }, manager.started.first())
        assertTrue(manager.stopped.isEmpty())
    }

    @Test
    fun scrollingOneTileCachesOneAssetAndStopsOne() {
        val list = assets(count = 200)
        primeTileSize(list[0])
        loader.tileAppeared(40, list)

        loader.tileAppeared(41, list)

        assertEquals(listOf("asset-59"), manager.started.last())
        assertEquals(listOf("asset-22"), manager.stopped.last())
    }

    @Test
    fun tilesResolvingToTheSameWindowIssueCachingWorkOnlyOnce() {
        val list = assets(count = 200)
        primeTileSize(list[0])
        loader.tileAppeared(40, list)
        val startedCount = manager.started.size

        // In a list shorter than the window both indexes clamp to the same range, so only the first may re-issue
        // caching calls.
        loader.tileAppeared(41, assets(count = 10))
        loader.tileAppeared(42, assets(count = 10))

        assertEquals(startedCount + 1, manager.started.size)
    }

    @Test
    fun contentOnlyLibraryChangeKeepsTheWindowWarmAndRefreshesOnlyChangedAssets() {
        val list = assets(count = 200)
        primeTileSize(list[0])
        loader.tileAppeared(40, list)

        loader.replaceAssets(list, invalidated = setOf("asset-40"))

        assertEquals("a content-only change must not empty the cache", 0, manager.stoppedAllCount)
        assertEquals(listOf("asset-40"), manager.stopped.last())
        assertEquals(listOf("asset-40"), manager.started.last())
    }

    @Test
    fun insertionShiftsTheWindowByExactlyTheAssetsThatCrossedItsEdges() {
        val list = assets(count = 200).toMutableList()
        primeTileSize(list[0])
        loader.tileAppeared(40, list.toList())

        list.add(0, stubAsset("asset-new"))
        loader.replaceAssets(list.toList(), invalidated = emptySet())

        assertEquals(listOf("asset-21"), manager.started.last())
        assertEquals(listOf("asset-58"), manager.stopped.last())
    }

    @Test
    fun replacingAssetsBeforeAnyTileAppearedFallsBackToDroppingTheCache() {
        loader.replaceAssets(assets(count = 10), invalidated = emptySet())

        assertEquals(1, manager.stoppedAllCount)
        assertTrue(manager.started.isEmpty())
    }

    @Test
    fun resetDropsTheWholeCacheAndTheWindowRebuildsFromScratch() {
        val list = assets(count = 200)
        primeTileSize(list[0])
        loader.tileAppeared(40, list)

        loader.reset()
        loader.tileAppeared(40, list)

        assertEquals(1, manager.stoppedAllCount)
        assertEquals((22..58).map { "asset-$it" }, manager.started.last())
    }

    @Test
    fun contentOnlyChangeBumpsTheRevisionOfExactlyTheChangedAsset() {
        val list = assets(count = 200)
        primeTileSize(list[0])
        loader.tileAppeared(40, list)
        val before = list.map { loader.revision(it) }

        loader.replaceAssets(list, invalidated = setOf("asset-40"))

        val bumped = list.zip(before)
            .filter { (asset, revision) -> loader.revision(asset) != revision }
            .map { it.first.localIdentifier }
        assertEquals(listOf("asset-40"), bumped)
        assertEquals(before[40] + 1, loader.revision(list[40]))
    }

    @Test
    fun aSecondChangeToTheSameAssetBumpsAgainSoTheTileRepaintsTwice() {
        val list = assets(count = 200)
        primeTileSize(list[0])
        loader.tileAppeared(40, list)

        loader.replaceAssets(list, invalidated = setOf("asset-40"))
        val afterFirst = loader.revision(list[40])
        loader.replaceAssets(list, invalidated = setOf("asset-40"))

        assertEquals(afterFirst + 1, loader.revision(list[40]))
    }

    @Test
    fun aChangeOutsideTheWindowBumpsNothingSinceNoTileIsShowingIt() {
        val list = assets(count = 200)
        primeTileSize(list[0])
        loader.tileAppeared(40, list)

        loader.replaceAssets(list, invalidated = setOf("asset-150"))

        assertEquals(List(list.size) { 0 }, list.map { loader.revision(it) })
    }

    @Test
    fun scrollingAndUninvalidatedReplacementLeaveEveryRevisionAlone() {
        val list = assets(count = 200)
        primeTileSize(list[0])
        loader.tileAppeared(40, list)

        loader.tileAppeared(41, list)
        loader.replaceAssets(list, invalidated = emptySet())

        assertEquals(List(list.size) { 0 }, list.map { loader.revision(it) })
    }

    @Test
    fun aChangeThatLandsBeforeTheWindowIsRebuiltStillBumpsTheChangedAsset() {
        // Between a reload and the next tile appearance there is no window to re-cache against, but the tiles on
        // screen keep their identities and their images, so the counter still has to move.
        val list = assets(count = 200)
        primeTileSize(list[0])
        loader.tileAppeared(40, list)
        loader.reset()

        loader.replaceAssets(list, invalidated = setOf("asset-40"))

        val bumped = list.filter { loader.revision(it) != 0 }.map { it.localIdentifier }
        assertEquals(listOf("asset-40"), bumped)
        assertEquals(2, manager.stoppedAllCount)
        assertEquals(1, manager.started.size)
    }

    // MARK: - Fixtures

    private fun assets(count: Int): List<MediaAsset> = (0 until count).map { stubAsset("asset-$it") }

    private fun primeTileSize(asset: MediaAsset) {
        loader.requestImage(asset, CGSize(120.0, 120.0)) { _, _ -> }
    }
}

/** Records the caching calls by identifier so they can be asserted without a real media library. */
private class RecordingCachingImageManager : StubImageManager() {
    val started = mutableListOf<List<String>>()
    val stopped = mutableListOf<List<String>>()
    var stoppedAllCount = 0
        private set

    override fun startCachingImages(
        assets: List<MediaAsset>,
        targetSize: CGSize,
        contentMode: ImageContentMode,
        options: ImageRequestOptions?,
    ) {
        started += assets.map { it.localIdentifier }
    }

    override fun stopCachingImages(
        assets: List<MediaAsset>,
        targetSize: CGSize,
        contentMode: ImageContentMode,
        options: ImageRequestOptions?,
    ) {
        stopped += assets.map { it.localIdentifier }
    }

    override fun stopCachingImagesForAllAssets() {
        stoppedAllCount += 1
    }

    override fun requestImage(
        asset: MediaAsset,
        targetSize: CGSize,
        contentMode: ImageContentMode,
        options: ImageRequestOptions?,
        resultHandler: (Bitmap?, ImageRequestInfo?) -> Unit,
    ): Int = 0
}
