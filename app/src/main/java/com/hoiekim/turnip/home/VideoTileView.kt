package com.hoiekim.turnip.home

import android.graphics.Bitmap
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.hoiekim.turnip.foundation.CGSize
import com.hoiekim.turnip.photos.MediaAsset
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

/**
 * The static side of Home's grid cell (`@Composable fun VideoTileView`, which sits beside this object): its
 * TalkBack label and the thumbnail-request decisions, pure so tests pin them without a view host, plus
 * [ThumbnailState], the tile's own image state the composable remembers.
 *
 * The cell itself — cached thumbnail, duration badge, and while its video is being fetched a progress overlay
 * (a determinate ring during a download, a spinner otherwise) — takes deliberately narrow inputs
 * (`isResolving` / `downloadProgress` rather than the whole in-flight resolution) so a progress tick only
 * recomposes the tile that is downloading.
 */
object VideoTileView {
    /**
     * The TalkBack label for a tile, as one string: "Video, 12 seconds, Sep 4, 2026, 3:04 PM", plus ", loading"
     * while the tile's video is resolving.
     *
     * Static and pure so tests can assert the exact announced wording without a media library. The label is the
     * accessibility contract, and a wording regression here is silent — nothing crashes, TalkBack just says the
     * wrong thing — so it gets a test like any other behavior. One interpolated string (rather than joined parts)
     * so a translator can reorder the whole announcement for their language's word order.
     */
    fun accessibilityLabel(
        spokenDuration: String,
        creationDate: Instant?,
        isResolving: Boolean,
        zone: ZoneId = ZoneId.systemDefault(),
        locale: Locale = Locale.getDefault(),
    ): String {
        if (creationDate != null) {
            // The abbreviated date with the short time, as `formatted(date: .abbreviated, time: .shortened)`.
            val dateString = DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)
                .withLocale(locale)
                .withZone(zone)
                .format(creationDate)
            if (isResolving) {
                return "Video, $spokenDuration, $dateString, loading"
            }
            return "Video, $spokenDuration, $dateString"
        }
        if (isResolving) {
            return "Video, $spokenDuration, loading"
        }
        return "Video, $spokenDuration"
    }

    // MARK: - Thumbnail loading

    /**
     * Whether a request should be issued for a tile in this state.
     *
     * The invariant is that the appearance path stays open until a final delivery for the current revision has
     * landed — an image left over from an earlier revision looks indistinguishable from a finished one, and nothing
     * else would ever replace it.
     */
    @Suppress("LongParameterList") // Every parameter is one piece of tile state the decision reads.
    fun shouldRequestImage(
        hasImage: Boolean,
        imageIsDegraded: Boolean,
        hasRequestInFlight: Boolean,
        loadedRevision: Int,
        revision: Int,
        replacingCurrentImage: Boolean,
    ): Boolean {
        if (replacingCurrentImage) {
            return true
        }
        if (hasRequestInFlight) {
            return false
        }
        return !hasImage || imageIsDegraded || loadedRevision != revision
    }

    /**
     * Whether a delivery puts the requested revision on screen. A final callback that carried no image — a failed
     * fetch, say — ends the request without changing what is drawn, so the revision on screen is still the
     * previous one and the appearance path has to stay open.
     */
    fun deliveryLoadsRevision(hasResult: Boolean, isDegraded: Boolean): Boolean = hasResult && !isDegraded

    /**
     * One tile's thumbnail state — the iOS view's `@State` — and the load/cancel it drives. The composable
     * `remember`s one per tile (keyed on the asset's identifier), calls [load] when the tile appears and with
     * `replacingCurrentImage = true` when its revision changes, and [cancel] when it leaves the screen. Main thread
     * only.
     */
    class ThumbnailState {
        var image: Bitmap? by mutableStateOf(null)
            private set

        /**
         * True while [image] is the low-quality first delivery. A tile that scrolls away before the final image
         * arrives must be allowed to request again when it comes back.
         */
        var imageIsDegraded: Boolean by mutableStateOf(false)
            private set

        private var requestID: Int? = null

        /**
         * The revision the image on screen was decoded for. A replacement request that is cancelled before it
         * delivers leaves an image that is stale but looks final, so the appearance path has to stay open until
         * this catches up with the tile's revision.
         */
        private var loadedRevision = 0

        /**
         * Identifies the request whose delivery is allowed to write state. A cancelled request may still call its
         * handler, and that late callback must not touch what a newer request now owns.
         */
        private var requestToken = 0

        /**
         * Requests [asset]'s thumbnail at [pixelSize] (`ThumbnailLoader.pixelSize(point size, density)`) when
         * [shouldRequestImage] says to. [replacingCurrentImage] re-requests over a final image, which the
         * appearance path must never do; the old image stays on screen until the new decode lands, rather than
         * flashing empty. [onImageLoaded] hears each image as it lands, for the expansion card that shows the
         * tile's own image.
         */
        fun load(
            asset: MediaAsset,
            thumbnails: ThumbnailLoader,
            revision: Int,
            pixelSize: CGSize,
            replacingCurrentImage: Boolean = false,
            onImageLoaded: ((Bitmap?) -> Unit)? = null,
        ) {
            if (!shouldRequestImage(
                    hasImage = image != null,
                    imageIsDegraded = imageIsDegraded,
                    hasRequestInFlight = requestID != null,
                    loadedRevision = loadedRevision,
                    revision = revision,
                    replacingCurrentImage = replacingCurrentImage,
                )
            ) {
                return
            }
            if (replacingCurrentImage) {
                cancel(thumbnails)
            }

            requestToken += 1
            val token = requestToken
            val requestedRevision = revision
            var finished = false
            val id = thumbnails.requestImage(asset, pixelSize) { result, isDegraded ->
                if (token != requestToken) return@requestImage
                // Opportunistic delivery may call back twice (degraded, then final); keep whichever is latest.
                if (result != null) {
                    image = result
                    imageIsDegraded = isDegraded
                    onImageLoaded?.invoke(result)
                }
                if (deliveryLoadsRevision(hasResult = result != null, isDegraded = isDegraded)) {
                    loadedRevision = requestedRevision
                }
                if (!isDegraded) {
                    finished = true
                    requestID = null
                }
            }
            // A cache hit delivers the final image synchronously, before `requestImage` returns; don't record an id
            // for a request that has already finished.
            if (!finished) {
                requestID = id
            }
        }

        fun cancel(thumbnails: ThumbnailLoader) {
            requestID?.let { thumbnails.cancel(it) }
            requestID = null
            requestToken += 1
        }
    }
}
