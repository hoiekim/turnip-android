package com.hoiekim.turnip.home

import com.hoiekim.turnip.foundation.CGSize
import com.hoiekim.turnip.photos.ImageRequestInfo
import com.hoiekim.turnip.photos.MediaAsset
import com.hoiekim.turnip.photos.RequestedVideo
import com.hoiekim.turnip.photos.VideoRequestOptions
import com.hoiekim.turnip.pose.MultiPoseFrame
import com.hoiekim.turnip.pose.PoseFixture
import com.hoiekim.turnip.pose.single
import com.hoiekim.turnip.processing.DetectedClips
import com.hoiekim.turnip.processing.PartialPoseFrames
import com.hoiekim.turnip.processing.ProcessedClip
import com.hoiekim.turnip.trickdetection.NormalizedRect
import com.hoiekim.turnip.trickdetection.TrickWindow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.io.IOException
import java.net.UnknownHostException

/**
 * Drives the selection state machine end to end against a scripted image manager: the view model takes the
 * resolver and the resolver takes the image manager, so a tile tap can be followed all the way to `path` without a
 * real media library. Nothing here calls `reload()`, so no fetch is ever made.
 */
class VideoLibrarySelectionTests {
    @get:Rule
    val main = MainDispatcherRule()

    @get:Rule
    val directories = AppDirectoriesRule()

    private fun model(manager: ScriptedImageManager) =
        VideoLibraryViewModel(library = FakePhotoLibrary(), resolver = PhotoVideoResolver(manager))

    @Test
    fun aSuccessfulSelectionPushesTheResolvedVideoOntoThePath() = runTest {
        val uri = File("/tmp/turnip-selection-success.mp4").toURI()
        val manager = ScriptedImageManager(Reply.Asset(RequestedVideo.Url(uri)))
        val model = model(manager)
        val asset = stubAsset("asset-1", duration = 12.5)

        model.select(asset)
        assertTrue("the tapped tile shows as resolving straight away", model.isResolving(asset))
        wait("the resolved video should reach the path") { model.path.size == 1 }

        assertEquals("asset-1", model.path.first().assetIdentifier)
        assertEquals(uri, model.path.first().asset.url)
        assertEquals(12.5, model.path.first().duration, 0.0)
        assertNull("a tapped tile has not been analyzed", model.path.first().detectedClips)
        assertNull(model.errorMessage)
        assertNull(model.resolution)
        assertFalse("the spinner clears once the video is pushed", model.isResolving(asset))
    }

    /**
     * A take the camera analyzed while recording carries its clips onto the path, which is what makes Home land it
     * on the clip list instead of Processing.
     */
    @Test
    fun clipsDetectedLiveTravelWithThePushedVideo() = runTest {
        val uri = File("/tmp/turnip-selection-live.mp4").toURI()
        val manager = ScriptedImageManager(Reply.Asset(RequestedVideo.Url(uri)))
        val model = model(manager)
        val clips = listOf(
            ProcessedClip(
                window = TrickWindow(startTime = 1.0, endTime = 3.0),
                cropRect = NormalizedRect(minX = 0.1f, maxX = 0.9f, minY = 0f, maxY = 1f),
            ),
        )

        val frames = PoseFixture.frames(hipXPositions = listOf(0.4f, 0.5f, 0.6f))
        val detection = DetectedClips(clips = clips, poseFrames = frames)

        model.select(stubAsset("take-1", duration = 4.0), detectedClips = detection)
        wait("the resolved take should reach the path") { model.path.size == 1 }

        assertEquals(detection, model.path.first().detectedClips)
        // The frames ride along: the editor fits crops from them.
        assertEquals(3, model.path.first().detectedClips?.poseFrames?.size)
    }

    /**
     * A take the camera scored in part carries those frames to Processing, and opening the same take again later —
     * backed out unanalyzed, tapped again from its tile — still finds them. Another video does not.
     */
    @Test
    fun partialLivePoseTravelsAndIsRememberedForTheSameTake() = runTest {
        val manager = ScriptedImageManager(
            Reply.Asset(RequestedVideo.Url(File("/tmp/turnip-selection-partial.mp4").toURI())),
        )
        val model = model(manager)
        val partial = PartialPoseFrames(
            frames = PoseFixture.frames(hipXPositions = listOf(0.4f, 0.5f)).map { MultiPoseFrame.single(it) },
            interval = 0.1,
            renderedPixelSize = CGSize(1080.0, 1920.0),
        )

        model.select(stubAsset("take-1", duration = 4.0), partialPose = partial)
        wait("the take should reach the path") { model.path.size == 1 }
        assertEquals(partial, model.path.first().partialPose)
        assertNull("a partial take still goes through Processing", model.path.first().detectedClips)

        model.path = emptyList()
        model.select(stubAsset("take-1", duration = 4.0))
        wait("the reopened take should reach the path") { model.path.size == 1 }
        assertEquals("reopening analyzes only what live inference missed", partial, model.path.first().partialPose)

        model.path = emptyList()
        model.select(stubAsset("other", duration = 4.0))
        wait("the other video should reach the path") { model.path.size == 1 }
        assertNull(model.path.first().partialPose)
    }

    /** The store is per session and bounded: the oldest take falls out once it is full. */
    @Test
    fun thePartialPoseStoreForgetsTheOldestTakeWhenFull() = runTest {
        val manager = ScriptedImageManager(
            Reply.Asset(RequestedVideo.Url(File("/tmp/turnip-selection-capacity.mp4").toURI())),
        )
        val model = model(manager)
        val partial = PartialPoseFrames(
            frames = PoseFixture.frames(hipXPositions = listOf(0.5f)).map { MultiPoseFrame.single(it) },
            interval = 0.1,
            renderedPixelSize = CGSize.zero,
        )

        for (take in 0..VideoLibraryViewModel.partialPoseCapacity) {
            model.path = emptyList()
            model.select(stubAsset("take-$take"), partialPose = partial)
            wait("take $take should reach the path") { model.path.size == 1 }
        }
        model.path = emptyList()
        model.select(stubAsset("take-0"))
        wait("the oldest take should reach the path") { model.path.size == 1 }
        assertNull(model.path.first().partialPose)

        model.path = emptyList()
        model.select(stubAsset("take-1"))
        wait("the next-oldest take should reach the path") { model.path.size == 1 }
        assertEquals(partial, model.path.first().partialPose)
    }

    /**
     * Tiles are disabled while a resolution is in flight, but the state machine must not lean on the view for
     * that: a second tap is dropped, and the first selection keeps the spinner.
     */
    @Test
    fun aSecondTapWhileAResolutionIsInFlightIsDropped() = runTest {
        val manager = ScriptedImageManager(Reply.Silent)
        val model = model(manager)
        val tapped = stubAsset("asset-1")
        val other = stubAsset("asset-2")

        model.select(tapped)
        model.select(other)

        assertEquals("asset-1", model.resolution?.assetIdentifier)
        assertTrue(model.isResolving(tapped))
        assertFalse("only the tile being resolved shows a spinner", model.isResolving(other))
        assertNull(model.downloadProgress(other))

        model.cancelSelection()
        wait("cancelling should end the resolution") { model.resolution == null }
        assertTrue("a dropped tap must not push anything", model.path.isEmpty())
    }

    /**
     * Backing out is not a failure. Cancelling has to leave the spinner *and* the error banner clear, or the user is
     * shown an error for something they did deliberately.
     */
    @Test
    fun cancellingASelectionReportsNoError() = runTest {
        val manager = ScriptedImageManager(Reply.Silent)
        val model = model(manager)

        model.select(stubAsset("asset-1"))
        wait("the library request should start") { manager.requestCount == 1 }
        model.cancelSelection()
        wait("cancelling should end the resolution") { model.resolution == null }

        assertNull(model.errorMessage)
        assertTrue(model.path.isEmpty())
    }

    /**
     * A failure surfaces the typed error's own copy rather than the library's. The distinction is the whole point
     * of `VideoResolutionError`: the underlying error says "the operation couldn't be completed", which tells the
     * user nothing about their connection.
     */
    @Test
    fun aFailedResolutionSurfacesTheTypedErrorsMessage() = runTest {
        val underlying: IOException = UnknownHostException("Unable to resolve host")
        val manager = ScriptedImageManager(Reply.Failure(ImageRequestInfo(error = underlying)))
        val model = model(manager)

        model.select(stubAsset("asset-1"))
        wait("a failed resolution should report") { model.errorMessage != null }

        assertEquals(VideoResolutionError.ICloudDownloadFailed(underlying).message, model.errorMessage)
        assertNull(model.resolution)
        assertTrue(model.path.isEmpty())
    }

    /**
     * Processing's swipe-to-browse replaces the top of `path` rather than pushing a new entry, so the back chevron
     * reaches Home in one step regardless of how many videos were browsed.
     */
    @Test
    fun browsingToANeighborReplacesTheTopOfThePathInsteadOfPushing() = runTest {
        val manager = ScriptedImageManager(Reply.Asset(RequestedVideo.Url(File("/tmp/turnip-browse-1.mp4").toURI())))
        val model = model(manager)

        model.select(stubAsset("asset-1"))
        wait("the first selection should reach the path") { model.path.size == 1 }

        model.browse(stubAsset("asset-2"))
        wait("browsing should land") { model.path.firstOrNull()?.assetIdentifier == "asset-2" }

        assertEquals("browsing must not grow the path", 1, model.path.size)
        assertNull("a browsed-to neighbor has not been analyzed", model.path.first().detectedClips)
    }

    /**
     * A browse that lands after the user already backed all the way out drops its result instead of pushing it
     * back — the screen `browse` meant to replace is simply gone.
     */
    @Test
    fun aBrowseThatFinishesAfterThePathEmptiedDropsItsResult() = runTest {
        val manager = ScriptedImageManager(
            Reply.Asset(RequestedVideo.Url(File("/tmp/turnip-browse-emptied.mp4").toURI())),
        )
        val model = model(manager)

        model.select(stubAsset("asset-1"))
        wait("the first selection should reach the path") { model.path.size == 1 }

        // `browse` only launches its work; it hasn't run yet when this call returns, so emptying `path` here lands
        // before the resolve completes every time.
        model.browse(stubAsset("asset-2"))
        model.path = emptyList()
        wait("the browse should finish resolving") { model.resolution == null }

        assertTrue("a browse landing after the path emptied must not repush", model.path.isEmpty())
    }

    /**
     * A cancelled library request can still emit a tick or two, by which time the user has tapped something else.
     * Without the identifier guard that late fraction would repaint whatever is being resolved now, so the
     * assertion is that a painted ring survives a stale tick unchanged.
     */
    @Test
    fun aTickFromAnAbandonedSelectionNeverPaintsTheNewOne() = runTest {
        val manager = ScriptedImageManager(Reply.Silent)
        val model = model(manager)
        val current = stubAsset("current")

        model.select(stubAsset("abandoned"))
        wait("the first request should start") { manager.requestCount == 1 }
        val abandonedTick = assertNotNullValue(manager.reportProgress)
        model.cancelSelection()
        wait("cancelling should end the resolution") { model.resolution == null }

        model.select(current)
        wait("the second request should start") { manager.requestCount == 2 }
        assertNotNullValue(manager.reportProgress)(0.5)
        wait("the live tick paints") { model.downloadProgress(current) == 0.5 }

        abandonedTick(0.9)
        // Each tick hands its write to the main thread as a fresh coroutine; draining the queue gives the stale one
        // its turn.
        advanceUntilIdle()

        assertEquals(
            "a tick for a tile nobody is waiting on must not repaint the ring",
            0.5,
            model.downloadProgress(current),
        )
    }

    /**
     * Runs the main thread's queue until it is idle, then checks [condition]. `select` does its work in a coroutine
     * the view model keeps private, so the published state is the only join point a test has.
     */
    private fun TestScope.wait(message: String, condition: () -> Boolean) {
        advanceUntilIdle()
        assertTrue(message, condition())
    }
}

private sealed class Reply {
    /**
     * Never calls back — a request still in flight, which is also what a library is allowed to do with one that has
     * been cancelled.
     */
    data object Silent : Reply()

    data class Asset(val video: RequestedVideo) : Reply()

    data class Failure(val info: ImageRequestInfo) : Reply()
}

/**
 * An image manager the test scripts: it answers the video request the way the case under test needs, and keeps the
 * request's options so the library's progress handler can be fired on demand.
 */
private class ScriptedImageManager(private val reply: Reply) : StubImageManager() {
    private val lock = Any()
    private var pendingOptions: VideoRequestOptions? = null
    private var requests = 0

    val requestCount: Int get() = synchronized(lock) { requests }

    /** The progress handler of the most recent request. Nil before any request has started. */
    val reportProgress: ((Double) -> Unit)? get() = synchronized(lock) { pendingOptions?.progressHandler }

    override fun requestAVAsset(
        asset: MediaAsset,
        options: VideoRequestOptions,
        resultHandler: (RequestedVideo?, ImageRequestInfo?) -> Unit,
    ): Int {
        val requestID = synchronized(lock) {
            pendingOptions = options
            requests += 1
            requests
        }
        when (reply) {
            Reply.Silent -> Unit
            is Reply.Asset -> resultHandler(reply.video, null)
            is Reply.Failure -> resultHandler(null, reply.info)
        }
        return requestID
    }

    /** A scripted request has nothing to tear down. */
    override fun cancelImageRequest(requestID: Int) {}
}

/** `XCTUnwrap`. */
private fun <T : Any> assertNotNullValue(value: T?): T {
    assertNotNull(value)
    return value!!
}
