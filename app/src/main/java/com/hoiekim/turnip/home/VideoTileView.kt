package com.hoiekim.turnip.home

import android.graphics.Bitmap
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hoiekim.turnip.designsystem.TurnipTheme
import com.hoiekim.turnip.designsystem.weight
import com.hoiekim.turnip.foundation.CGRect
import com.hoiekim.turnip.foundation.CGSize
import com.hoiekim.turnip.photos.MediaAsset
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

private val SPINACH_TILE_GREEN = Color(0xFF30D158)

/**
 * One square cell in the Home grid: cached thumbnail, duration badge, and — while this tile's video is being fetched
 * — a progress overlay (a determinate ring during a download, a spinner otherwise).
 *
 * Inputs are deliberately narrow ([isResolving] / [downloadProgress] rather than the whole in-flight resolution) so a
 * progress tick only recomposes the tile that is downloading. [revision] changes when this asset's content changed in
 * the library: the grid keys tiles on `localIdentifier`, which survives an edit, so the tile keeps its image state
 * across the change and this is the only signal that the image is stale. [onImageLoaded] reports this tile's own
 * decoded thumbnail as it changes, so `HomeExpansionContainer`'s flying card can show the exact same image the tile is
 * already displaying instead of requesting a second decode of its own.
 *
 * The caller's [modifier] carries the tap (`clickable`), as the iOS view is a `Button`'s label: the tile's own
 * semantics are set *inside* it, so the click action survives and the badge's text stays out of the label.
 */
@Composable
fun VideoTileView(
    asset: MediaAsset,
    thumbnails: ThumbnailLoader,
    revision: Int,
    isResolving: Boolean,
    downloadProgress: Double?,
    modifier: Modifier = Modifier,
    onImageLoaded: ((Bitmap?) -> Unit)? = null,
    showsSelectionBadge: Boolean = false,
    selectionOrder: Int? = null,
) {
    val state = remember(asset.localIdentifier) { VideoTileView.ThumbnailState() }
    val reportImage by rememberUpdatedState(onImageLoaded)
    val label = VideoTileView.accessibilityLabel(
        spokenDuration = VideoDurationFormatter.accessibilityString(asset.duration),
        creationDate = asset.creationDate,
        isResolving = isResolving,
        selectionOrder = selectionOrder,
    )
    BoxWithConstraints(
        modifier
            .aspectRatio(1f)
            .clearAndSetSemantics {
                contentDescription = label
                role = Role.Button
                if (showsSelectionBadge) {
                    selected = selectionOrder != null
                }
                // Stable identifier for UI tests. The library's `localIdentifier` is stable per asset, so the
                // identifier survives edits.
                testTag = "video-tile-${asset.localIdentifier}"
            },
    ) {
        val density = LocalDensity.current.density.toDouble()
        val pixelSize = ThumbnailLoader.pixelSize(
            CGSize(maxWidth.value.toDouble(), maxHeight.value.toDouble()),
            density,
        )
        Box(
            Modifier
                .fillMaxSize()
                .background(TurnipTheme.colors.secondarySystemFill)
                // The drawn square, not a cropped thumbnail's overflow: the tap region follows this tile's bounds.
                .clipToBounds(),
        ) {
            state.image?.let { image ->
                Image(
                    bitmap = image.asImageBitmap(),
                    contentDescription = null,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop,
                )
            }
        }
        // `.onAppear` / `.onDisappear`: a request as the tile appears, cancelled as it leaves the screen.
        DisposableEffect(state) {
            state.load(asset, thumbnails, revision, pixelSize, onImageLoaded = { reportImage?.invoke(it) })
            onDispose { state.cancel(thumbnails) }
        }
        // `.onChange(of: revision)`: re-requests over the image on screen, which stays until the new decode lands.
        var loadedForRevision by remember(state) { mutableIntStateOf(revision) }
        LaunchedEffect(revision) {
            if (revision == loadedForRevision) return@LaunchedEffect
            loadedForRevision = revision
            state.load(
                asset,
                thumbnails,
                revision,
                pixelSize,
                replacingCurrentImage = true,
                onImageLoaded = { reportImage?.invoke(it) },
            )
        }
        TileBadge(
            text = VideoDurationFormatter.string(asset.duration),
            modifier = Modifier.align(Alignment.BottomEnd),
        )
        if (selectionOrder != null) {
            Box(Modifier.fillMaxSize().border(3.dp, SPINACH_TILE_GREEN))
        }
        if (showsSelectionBadge) {
            SpinachSelectionBadge(
                selectionOrder = selectionOrder,
                modifier = Modifier.align(Alignment.TopEnd),
            )
        }
        if (isResolving) {
            ResolvingOverlay(downloadProgress)
        }
    }
}

@Composable
private fun SpinachSelectionBadge(selectionOrder: Int?, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .padding(6.dp)
            .size(24.dp)
            .then(
                if (selectionOrder != null) {
                    Modifier.background(SPINACH_TILE_GREEN, CircleShape)
                } else {
                    Modifier
                        .background(Color.Black.copy(alpha = 0.42f), CircleShape)
                        .border(1.5.dp, Color.White.copy(alpha = 0.85f), CircleShape)
                },
            ),
        contentAlignment = Alignment.Center,
    ) {
        if (selectionOrder != null) {
            Text(
                text = selectionOrder.toString(),
                style = TurnipTheme.typography.caption.weight(FontWeight.Bold).copy(fontFeatureSettings = "tnum"),
                color = Color.Black,
            )
        }
    }
}

/**
 * A tile's corner badge (the duration on a video tile; a draft tile's time left too): white on a scrim, legible over
 * any frame. Scrim, not shadow: white text sits on arbitrary video frames, so contrast needs a guaranteed backdrop
 * rather than a glow that assumes a dark frame. Black at 60% over a worst-case white frame blends to roughly #666,
 * which against white clears 4.5:1. At the largest font scales the text shrinks to fit rather than truncating.
 */
@Composable
internal fun TileBadge(text: String, modifier: Modifier = Modifier, leading: (@Composable () -> Unit)? = null) {
    Box(
        modifier
            .padding(4.dp)
            .background(Color.Black.copy(alpha = 0.6f), CircleShape)
            .padding(horizontal = 6.dp, vertical = 3.dp),
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            leading?.invoke()
            val style = TurnipTheme.typography.caption2.weight(FontWeight.SemiBold)
            BasicText(
                text = text,
                // `.monospacedDigit()`: tabular figures, so a counting value doesn't jitter.
                style = style.copy(color = Color.White, fontFeatureSettings = "tnum"),
                maxLines = 1,
                autoSize = TextAutoSize.StepBased(
                    minFontSize = (style.fontSize.value * 0.5f).sp,
                    maxFontSize = style.fontSize,
                    stepSize = 0.5.sp,
                ),
            )
        }
    }
}

@Composable
private fun ResolvingOverlay(downloadProgress: Double?) {
    Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.5f)), contentAlignment = Alignment.Center) {
        if (downloadProgress != null) {
            ProgressRing(downloadProgress, Modifier.size(36.dp))
        } else {
            CircularProgressIndicator(modifier = Modifier.size(20.dp), color = Color.White, strokeWidth = 2.dp)
        }
    }
}

/** A determinate ring for a download's progress, drawn rather than Material's, to keep the iOS ring's look. */
@Composable
private fun ProgressRing(progress: Double, modifier: Modifier = Modifier) {
    val trimmed by animateFloatAsState(
        targetValue = progress.coerceIn(0.0, 1.0).toFloat(),
        animationSpec = tween(durationMillis = 200, easing = LinearEasing),
        label = "ProgressRing",
    )
    Canvas(modifier) {
        val lineWidth = 3.dp.toPx()
        val inset = lineWidth / 2
        val arcSize = Size(size.width - lineWidth, size.height - lineWidth)
        drawArc(
            color = Color.White.copy(alpha = 0.3f),
            startAngle = 0f,
            sweepAngle = 360f,
            useCenter = false,
            topLeft = Offset(inset, inset),
            size = arcSize,
            style = Stroke(width = lineWidth),
        )
        drawArc(
            color = Color.White,
            startAngle = -90f,
            sweepAngle = 360f * trimmed,
            useCenter = false,
            topLeft = Offset(inset, inset),
            size = arcSize,
            style = Stroke(width = lineWidth, cap = StrokeCap.Round),
        )
    }
}

/**
 * `VideoTileFramePreferenceKey`: every visible tile's own on-screen frame (window coordinates, dp), keyed by
 * `MediaAsset.localIdentifier` (a draft's `assetIdentifier` for a Drafts tile). `HomeExpansionContainer` reads these
 * live so a close lands on whichever tile is current, including after Processing's own swipe-to-browse moves to a
 * neighbor. SwiftUI's key climbs the tree on its own; here `HomeView` provides the callback and each tile reports its
 * frame as it changes, then `null` as it leaves the composition (scrolled off), so a tile that isn't on screen has no
 * frame — the latest report wins, as the key's merge does.
 */
val LocalVideoTileFrameReporter = compositionLocalOf<(identifier: String, frame: CGRect?) -> Unit> { { _, _ -> } }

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
        selectionOrder: Int? = null,
    ): String {
        val base = if (creationDate != null) {
            // The abbreviated date with the short time, as `formatted(date: .abbreviated, time: .shortened)`.
            val dateString = DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)
                .withLocale(locale)
                .withZone(zone)
                .format(creationDate)
            if (isResolving) {
                "Video, $spokenDuration, $dateString, loading"
            } else {
                "Video, $spokenDuration, $dateString"
            }
        } else if (isResolving) {
            "Video, $spokenDuration, loading"
        } else {
            "Video, $spokenDuration"
        }
        return if (selectionOrder != null) "$base, selected $selectionOrder" else base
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
