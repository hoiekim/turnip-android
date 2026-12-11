package com.hoiekim.turnip.cliplist

import android.graphics.Bitmap
import com.hoiekim.turnip.clipeditor.ClipEditorResult
import com.hoiekim.turnip.clipeditor.FollowCrop
import com.hoiekim.turnip.clipeditor.FollowFraming
import com.hoiekim.turnip.foundation.CGAffineTransform
import com.hoiekim.turnip.foundation.CGPoint
import com.hoiekim.turnip.foundation.CGSize
import com.hoiekim.turnip.foundation.CMTime
import com.hoiekim.turnip.foundation.TimeInterval
import com.hoiekim.turnip.settings.TurnipSettings
import com.hoiekim.turnip.trickdetection.NormalizedRect
import com.hoiekim.turnip.trickdetection.TrickWindow
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import java.io.File
import java.net.URI

/**
 * A [ClipAssetReader] that records the frames asked of it and decodes none, optionally holding each request at
 * [gate] so a decode stays in flight while a test acts.
 */
private class RecordingReader(
    private val duration: TimeInterval? = null,
    private val hasVideo: Boolean = true,
) : ClipAssetReader {
    data class FrameRequest(val time: TimeInterval, val tolerance: TimeInterval, val maxPixelSize: CGSize)

    val frameRequests = mutableListOf<FrameRequest>()
    var gate: CompletableDeferred<Unit>? = null

    override suspend fun duration(asset: URI): TimeInterval? = duration

    override suspend fun videoTrack(asset: URI): ClipVideoTrack? = if (hasVideo) {
        ClipVideoTrack(
            naturalSize = CGSize(64.0, 64.0),
            preferredTransform = CGAffineTransform.identity,
            nominalFrameRate = 30f,
            minFrameDuration = CMTime.invalid,
        )
    } else {
        null
    }

    override suspend fun frame(asset: URI, time: TimeInterval, tolerance: TimeInterval, maxPixelSize: CGSize): Bitmap? {
        frameRequests.add(FrameRequest(time, tolerance, maxPixelSize))
        gate?.await()
        return null
    }
}

/**
 * The Android seam under [ClipThumbnailLoader] — `MediaMetadataRetriever`'s frame grab behind [ClipAssetReader] — and
 * the list's sharing of one decode between the cards that ask for it. No Swift counterpart: on iOS
 * `AVAssetImageGenerator` is not behind a seam, and `ClipListTests.swift` covers the poster cache only through a real
 * video (`ClipListTests` in androidTest). A frame can't be made on the JVM, so every decode here comes back empty.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ClipThumbnailLoaderTests {
    private val fullFrame = NormalizedRect(minX = 0f, maxX = 1f, minY = 0f, maxY = 1f)
    private val asset: URI = File("/dev/null").toURI()

    @Before
    fun setUp() {
        Dispatchers.setMain(StandardTestDispatcher())
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    /** A clip with a follow crop of its own, so the list draws it without fitting Auto follow. */
    private fun followedItem(): ClipListItem = ClipListItem(
        window = TrickWindow(startTime = 2.0, endTime = 5.0),
        cropRect = fullFrame,
        followCrop = FollowCrop(
            keyframes = emptyList(),
            resting = FollowFraming(center = CGPoint(32.0, 32.0), scale = 1.0, rotationRadians = 0.0),
            isAutoFollow = false,
        ),
    )

    private fun makeViewModel(item: ClipListItem, reader: RecordingReader): ClipListViewModel = ClipListViewModel(
        items = listOf(item),
        asset = asset,
        assetIdentifier = "asset-1",
        duration = 30.0,
        assetReader = reader,
        settingsProvider = { TurnipSettings() },
        announce = { },
        announceAfterScreenChange = { },
    )

    /**
     * The poster is the window's midpoint, seeked exactly first; only when that frame fails to decode does the loader
     * take one within a tenth of a second, both no larger than the default bound.
     */
    @Test
    fun aPosterSeeksTheWindowsMidpointExactlyThenWithinATenthOfASecond() = runTest {
        val reader = RecordingReader()
        val loader = ClipThumbnailLoader(reader)

        val image = loader.thumbnail(followedItem().copy(followCrop = null), asset = asset)

        assertNull(image)
        assertEquals(
            listOf(
                RecordingReader.FrameRequest(3.5, 0.0, ClipThumbnailLoader.defaultMaxPixelSize),
                RecordingReader.FrameRequest(3.5, 0.1, ClipThumbnailLoader.defaultMaxPixelSize),
            ),
            reader.frameRequests,
        )
    }

    /** A camera take's last window can run past the file's end: the poster is the midpoint of what the file holds. */
    @Test
    fun aWindowPastTheEndIsClampedBeforeTakingItsMidpoint() = runTest {
        val reader = RecordingReader(duration = 4.0)
        val loader = ClipThumbnailLoader(reader)

        loader.thumbnail(followedItem().copy(followCrop = null), asset = asset)

        assertEquals(3.0, reader.frameRequests.first().time, 1e-9)
    }

    /** Seeking a frame that can't exist is wasted work: an asset with no video track is never seeked. */
    @Test
    fun anAssetWithoutAVideoTrackIsNeverSeeked() = runTest {
        val reader = RecordingReader(hasVideo = false)
        val loader = ClipThumbnailLoader(reader)

        val image = loader.thumbnail(followedItem(), asset = asset)

        assertNull(image)
        assertEquals(emptyList<RecordingReader.FrameRequest>(), reader.frameRequests)
    }

    /** Cards asking for the same clip's poster while it decodes share that one decode instead of seeking twice. */
    @Test
    fun concurrentThumbnailCallsShareOneDecode() = runTest {
        val reader = RecordingReader()
        val gate = CompletableDeferred<Unit>().also { reader.gate = it }
        val viewModel = makeViewModel(followedItem(), reader)
        val item = viewModel.items[1]

        val first = async { viewModel.thumbnail(item) }
        runCurrent()
        val second = async { viewModel.thumbnail(item) }
        runCurrent()
        gate.complete(Unit)
        first.await()
        second.await()

        assertEquals("one exact seek and one fallback, for both cards", 2, reader.frameRequests.size)
    }

    /** A card that leaves mid-decode doesn't throw the decode away from under the card still waiting on it. */
    @Test
    fun aCancelledCallerLeavesTheSharedDecodeRunning() = runTest {
        val reader = RecordingReader()
        val gate = CompletableDeferred<Unit>().also { reader.gate = it }
        val viewModel = makeViewModel(followedItem(), reader)
        val item = viewModel.items[1]

        val leaving = async { viewModel.thumbnail(item) }
        runCurrent()
        val staying = async { viewModel.thumbnail(item) }
        runCurrent()
        leaving.cancel()
        runCurrent()
        gate.complete(Unit)
        staying.await()

        assertEquals("the decode ran on to its fallback seek", 2, reader.frameRequests.size)
    }

    /** A call for a since-edited clip never joins the decode of its pre-edit self: it decodes the new framing. */
    @Test
    fun anEditedClipDecodesAfreshWhileItsOldPosterIsStillDecoding() = runTest {
        val reader = RecordingReader()
        val gate = CompletableDeferred<Unit>().also { reader.gate = it }
        val viewModel = makeViewModel(followedItem(), reader)
        val before = viewModel.items[1]

        val stale = async { viewModel.thumbnail(before) }
        runCurrent()
        viewModel.applyEditorResult(
            ClipEditorResult(
                window = before.window,
                cropRect = NormalizedRect(minX = 0f, maxX = 0.5f, minY = 0f, maxY = 1f),
                followCrop = before.followCrop,
            ),
            before.id,
        )
        val fresh = async { viewModel.thumbnail(viewModel.items[1]) }
        runCurrent()
        gate.complete(Unit)
        stale.await()
        fresh.await()

        assertEquals("two decodes of two seeks each", 4, reader.frameRequests.size)
    }
}
