package com.hoiekim.turnip.home

import android.graphics.Bitmap
import com.hoiekim.turnip.foundation.CGSize
import com.hoiekim.turnip.photos.ImageContentMode
import com.hoiekim.turnip.photos.ImageRequestOptions
import com.hoiekim.turnip.photos.MediaAsset
import com.hoiekim.turnip.photos.MediaStoreImageManager
import com.hoiekim.turnip.photos.PhotoCachingImageManager
import kotlinx.coroutines.suspendCancellableCoroutine
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume

/**
 * Owns the [PhotoCachingImageManager] behind the Home grid and keeps its cache warm around what the user is
 * looking at. Main thread only.
 *
 * The caching manager caches nothing on its own — only assets handed to `startCachingImages` are prefetched — so
 * as tiles appear this re-centers a window of assets on the newest visible index, starts caching what entered the
 * window and stops caching what left it. Cache hits also require the exact same size, content mode and options as
 * the prefetch, which is why the tiles' own requests go through here rather than straight to the manager.
 */
class ThumbnailLoader(private val manager: PhotoCachingImageManager = MediaStoreImageManager()) {
    private val options = ImageRequestOptions()
    private var cachedRange: IntRange = 0..<0
    private var cachedAssets: List<MediaAsset> = emptyList()

    /**
     * The tile the window is centered on, kept so the window can be rebuilt against a new asset list without
     * waiting for another tile to appear.
     */
    private var center: Int? = null

    /** Learned from the first tile request. Tiles are uniform, so one size serves the whole grid. */
    private var pixelSize: CGSize? = null

    /**
     * Bumped for an asset whose content changed. A tile that is already on screen gets no second appearance
     * while the grid is stationary, so this counter is the only thing that can tell it the thumbnail it is
     * showing is stale. Monotonic: [reset] leaves it alone, because dropping the cache doesn't make an
     * already-delivered image wrong.
     */
    private val revisions = HashMap<String, Int>()

    init {
        manager.allowsCachingHighQualityImages = false
        options.deliveryMode = ImageRequestOptions.DeliveryMode.opportunistic
        options.resizeMode = ImageRequestOptions.ResizeMode.fast
        options.isNetworkAccessAllowed = true
    }

    /**
     * Requests one tile's thumbnail. [handler] may be called twice under opportunistic delivery — a degraded image
     * first, then the final one — and reports which it is.
     */
    fun requestImage(asset: MediaAsset, pixelSize: CGSize, handler: (Bitmap?, isDegraded: Boolean) -> Unit): Int {
        this.pixelSize = pixelSize
        return manager.requestImage(asset, pixelSize, ImageContentMode.aspectFill, options) { image, info ->
            handler(image, info?.isDegraded == true)
        }
    }

    fun cancel(requestID: Int) {
        manager.cancelImageRequest(requestID)
    }

    /**
     * A screen-sized poster frame for [asset], aspect-fit into [pixelSize]: what Processing draws under its player
     * until the first decoded frame arrives, and what its neighbor pages slide in with. One final-quality delivery
     * rather than the tiles' opportunistic two, so a caller can await a single image; requested outside the
     * caching window, since nothing else asks for this size. The result is also kept for [cachedPoster].
     */
    suspend fun poster(asset: MediaAsset, pixelSize: CGSize): Bitmap? {
        val options = ImageRequestOptions()
        options.deliveryMode = ImageRequestOptions.DeliveryMode.highQualityFormat
        options.resizeMode = ImageRequestOptions.ResizeMode.fast
        options.isNetworkAccessAllowed = true
        // The library documents one delivery for high-quality requests, and a second resume would be a crash
        // rather than a stale image, so the contract is enforced here instead of trusted.
        val delivered = AtomicBoolean(false)
        val image: Bitmap? = suspendCancellableCoroutine { continuation ->
            val requestID = manager.requestImage(asset, pixelSize, ImageContentMode.aspectFit, options) { image, _ ->
                if (delivered.compareAndSet(false, true)) continuation.resume(image)
            }
            continuation.invokeOnCancellation { manager.cancelImageRequest(requestID) }
        }
        if (image != null) {
            recentPosters.removeAll { it.first == asset.localIdentifier }
            recentPosters += asset.localIdentifier to image
            if (recentPosters.size > RECENT_POSTER_COUNT) {
                recentPosters.removeAt(0)
            }
        }
        return image
    }

    /**
     * A poster [poster] delivered recently, available synchronously: the screen a swipe slides into place is a new
     * composable, and it draws this from its very first frame rather than showing black while it requests the
     * same image again.
     */
    fun cachedPoster(identifier: String): Bitmap? = recentPosters.lastOrNull { it.first == identifier }?.second

    private val recentPosters = mutableListOf<Pair<String, Bitmap>>()

    /** How many times [asset]'s content has been invalidated. A tile reads this as a plain value and re-requests. */
    fun revision(asset: MediaAsset): Int = revisions[asset.localIdentifier] ?: 0

    /** Tile [index] of [assets] just appeared: re-center the prefetch window on it. */
    fun tileAppeared(index: Int, assets: List<MediaAsset>) {
        center = index
        if (pixelSize == null) return
        val range = prefetchRange(index, assets.size, prefetchRadius)
        if (range == cachedRange) return
        moveWindow(range, assets, invalidated = emptySet())
    }

    /**
     * The asset list was replaced underneath the window without the user scrolling. Re-centers on the same tile
     * and diffs by identifier, so a decode survives whether its asset stayed put or merely shifted index;
     * [invalidated] identifiers are re-cached because their content changed.
     */
    fun replaceAssets(assets: List<MediaAsset>, invalidated: Set<String>) {
        val center = center
        if (pixelSize == null || center == null) {
            // The window can only be rebuilt by the next `tileAppeared`, but a tile that is on screen right now is
            // showing the pre-change image and the counter is its only signal.
            for (identifier in invalidated) {
                revisions[identifier] = (revisions[identifier] ?: 0) + 1
            }
            reset()
            return
        }
        val range = prefetchRange(center, assets.size, prefetchRadius)
        moveWindow(range, assets, invalidated)
    }

    /**
     * The grid was reloaded from scratch (authorization change, limited-library reselection): drop the window
     * entirely, since the next `tileAppeared` rebuilds it against the new list.
     */
    fun reset() {
        manager.stopCachingImagesForAllAssets()
        cachedRange = 0..<0
        cachedAssets = emptyList()
        center = null
    }

    private fun moveWindow(range: IntRange, assets: List<MediaAsset>, invalidated: Set<String>) {
        val pixelSize = pixelSize ?: return
        val incoming = if (range.isEmpty()) emptyList() else assets.subList(range.first, range.last + 1).toList()
        val incomingIDs = incoming.mapTo(HashSet()) { it.localIdentifier }
        val currentIDs = cachedAssets.mapTo(HashSet()) { it.localIdentifier }
        val toStop = cachedAssets.filter {
            it.localIdentifier !in incomingIDs || it.localIdentifier in invalidated
        }
        val toStart = incoming.filter {
            it.localIdentifier !in currentIDs || it.localIdentifier in invalidated
        }

        for (asset in toStart) {
            if (asset.localIdentifier in invalidated) {
                revisions[asset.localIdentifier] = (revisions[asset.localIdentifier] ?: 0) + 1
            }
        }

        if (toStop.isNotEmpty()) {
            manager.stopCachingImages(toStop, pixelSize, ImageContentMode.aspectFill, options)
        }
        if (toStart.isNotEmpty()) {
            manager.startCachingImages(toStart, pixelSize, ImageContentMode.aspectFill, options)
        }
        cachedRange = range
        cachedAssets = incoming
    }

    companion object {
        /**
         * Assets on each side of the newest visible tile to keep warm. At 3 columns and ~5 rows per screen this is
         * a bit over a screen in each direction — enough to cover a flick, small enough that the decoded
         * thumbnails stay in the tens of megabytes.
         */
        const val prefetchRadius = 18

        /** Bounded small: the screens that need a poster back are one swipe apart. */
        private const val RECENT_POSTER_COUNT = 6

        fun pixelSize(pointSize: CGSize, scale: Double): CGSize =
            CGSize(pointSize.width * scale, pointSize.height * scale)

        /** The half-open index range to keep cached around [index], clamped to `0..<count`. */
        fun prefetchRange(index: Int, count: Int, radius: Int): IntRange {
            if (count <= 0 || radius < 0) return 0..<0
            val center = minOf(maxOf(index, 0), count - 1)
            val lower = maxOf(0, center - radius)
            val upper = minOf(count, center + radius + 1)
            return lower..<upper
        }
    }
}
