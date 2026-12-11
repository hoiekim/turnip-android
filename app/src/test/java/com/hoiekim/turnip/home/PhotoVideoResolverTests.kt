package com.hoiekim.turnip.home

import com.hoiekim.turnip.camera.CameraCaptureViewModel
import com.hoiekim.turnip.foundation.AppDirectories
import com.hoiekim.turnip.foundation.uuidString
import com.hoiekim.turnip.photos.ExportSession
import com.hoiekim.turnip.photos.ImageRequestInfo
import com.hoiekim.turnip.photos.MediaAsset
import com.hoiekim.turnip.photos.PhotoLibraryError
import com.hoiekim.turnip.photos.RequestedVideo
import com.hoiekim.turnip.photos.VideoRequestOptions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.job
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.io.FileNotFoundException
import java.net.SocketTimeoutException
import java.net.URI
import java.net.UnknownHostException
import java.time.Instant
import java.util.UUID

/**
 * An image manager whose video request never calls back — the shape a library is allowed to take after a
 * cancellation — so these tests prove the resolver's cancellation bridge resumes on its own rather than waiting
 * for a callback that will never come.
 */
private class SilentImageManager : StubImageManager() {
    private val cancelled = mutableListOf<Int>()

    /** Completed when `requestAVAsset` has been called, so a test can cancel *after* the request is in flight. */
    val requestStarted = CompletableDeferred<Unit>()

    val cancelledIDs: List<Int> get() = synchronized(cancelled) { cancelled.toList() }

    override fun requestAVAsset(
        asset: MediaAsset,
        options: VideoRequestOptions,
        resultHandler: (RequestedVideo?, ImageRequestInfo?) -> Unit,
    ): Int {
        requestStarted.complete(Unit)
        return REQUEST_ID
    }

    override fun cancelImageRequest(requestID: Int) {
        synchronized(cancelled) { cancelled += requestID }
    }

    companion object {
        const val REQUEST_ID = 42
    }
}

/**
 * An image manager that answers the video request synchronously with a scripted `(video?, info)` pair, optionally
 * preceded by download ticks. The silent stub above never calls back at all, which is why nothing else exercises
 * what the resolver makes of a request that actually *finishes*.
 */
private class CallbackImageManager(
    private val video: RequestedVideo? = null,
    private val info: ImageRequestInfo? = null,
    private val downloadTicks: List<Double> = emptyList(),
) : StubImageManager() {
    override fun requestAVAsset(
        asset: MediaAsset,
        options: VideoRequestOptions,
        resultHandler: (RequestedVideo?, ImageRequestInfo?) -> Unit,
    ): Int {
        for (tick in downloadTicks) options.progressHandler?.invoke(tick)
        resultHandler(video, info)
        return 1
    }

    companion object {
        /**
         * A library reports a failure through the request's info, not by withholding a callback, so every
         * failure case is "no video, plus this error".
         */
        fun failing(error: Throwable, downloadTicks: List<Double> = emptyList()) =
            CallbackImageManager(info = ImageRequestInfo(error = error), downloadTicks = downloadTicks)
    }
}

/**
 * An image manager that behaves like PhotoKit for a cloud-only slow-mo clip: one download tick, then a composition
 * (no file to hand back), then a failed export session — so the test observes the full downloading → exporting
 * event sequence on the failure path.
 */
private class CompositionImageManager : StubImageManager() {
    @Volatile
    var exportRequested = false
        private set

    override fun requestAVAsset(
        asset: MediaAsset,
        options: VideoRequestOptions,
        resultHandler: (RequestedVideo?, ImageRequestInfo?) -> Unit,
    ): Int {
        // The download finishing, then the library handing back a composition.
        options.progressHandler?.invoke(0.5)
        resultHandler(RequestedVideo.Composition, null)
        return 7
    }

    override fun requestExportSession(
        asset: MediaAsset,
        options: VideoRequestOptions,
        exportPreset: String,
        resultHandler: (ExportSession?, ImageRequestInfo?) -> Unit,
    ): Int {
        exportRequested = true
        // The same request options — progress handler included — are reused for the export session request, so a
        // download tick can arrive *after* exporting was already emitted. The resolver forwards it faithfully; the
        // view model owns the phase policy.
        options.progressHandler?.invoke(0.9)
        // No session: the export fails the way a genuinely failed export does.
        resultHandler(null, null)
        return 8
    }
}

/**
 * An image manager that behaves like PhotoKit for a cloud plain recording: one download tick, then the readable
 * video itself — the path that must never report an export phase.
 */
private class DirectURLImageManager : StubImageManager() {
    override fun requestAVAsset(
        asset: MediaAsset,
        options: VideoRequestOptions,
        resultHandler: (RequestedVideo?, ImageRequestInfo?) -> Unit,
    ): Int {
        options.progressHandler?.invoke(0.5)
        resultHandler(RequestedVideo.Url(File("/tmp/turnip-test-direct.mp4").toURI()), null)
        return 9
    }
}

/** Collects progress events; the library makes no thread promise for its callback, so the log guards the list. */
private class ProgressEventLog {
    private val list = mutableListOf<ResolutionProgress>()

    val events: List<ResolutionProgress> get() = synchronized(list) { list.toList() }

    fun append(event: ResolutionProgress) {
        synchronized(list) { list += event }
    }
}

class PhotoVideoResolverTests {
    @get:Rule
    val directories = AppDirectoriesRule()

    private val asset = stubAsset("asset")

    private sealed class Outcome {
        data class Finished(val result: Result<URI>) : Outcome()

        data object TimedOut : Outcome()
    }

    /**
     * Cancellation before the request starts: the caller is already cancelled on entry. The resolver must still
     * throw a cancellation promptly instead of parking a continuation forever, and cancel the request it issued
     * once its id is known.
     */
    @Test
    fun resolveThrowsCancellationWhenTaskIsCancelledBeforeRequestStarts() = runTest {
        val manager = SilentImageManager()
        val resolver = PhotoVideoResolver(manager)

        val task = async {
            coroutineContext.job.cancel()
            resolver.resolve(asset) {}
        }

        val outcome = outcome(task, timeoutMillis = 5_000)
        val error = ((outcome as? Outcome.Finished)?.result ?: return@runTest fail("expected a cancellation, got $outcome"))
            .exceptionOrNull()
        assertTrue("expected a cancellation, got $error", error is CancellationException)
        assertEquals(
            "the issued request should be cancelled once its id is known",
            listOf(SilentImageManager.REQUEST_ID),
            manager.cancelledIDs,
        )
    }

    /** Cancellation after the request is in flight, with the library never calling back: cancellation resumes. */
    @Test
    fun resolveThrowsCancellationWhenCancelledMidFlightWithoutCallback() = runTest {
        val manager = SilentImageManager()
        val resolver = PhotoVideoResolver(manager)

        val task = async { resolver.resolve(asset) {} }
        manager.requestStarted.await()
        task.cancel()

        val outcome = outcome(task, timeoutMillis = 5_000)
        val error = ((outcome as? Outcome.Finished)?.result ?: return@runTest fail("expected a cancellation, got $outcome"))
            .exceptionOrNull()
        assertTrue("expected a cancellation, got $error", error is CancellationException)
        assertEquals(listOf(SilentImageManager.REQUEST_ID), manager.cancelledIDs)
    }

    // MARK: - Resolving a request that finishes

    /** The library's own readable video is handed on, not rebuilt from its parts. */
    @Test
    fun resolveReturnsTheLibrarysURIItselfRatherThanACopy() = runTest {
        val libraryURI = File("/tmp/turnip-resolve-identity.mp4").toURI()
        val resolver = PhotoVideoResolver(CallbackImageManager(video = RequestedVideo.Url(libraryURI)))

        val resolved = resolver.resolve(asset) {}

        assertSame("the video must not be rebuilt", libraryURI, resolved)
    }

    /**
     * A library flags a cancelled request in its info rather than as an error. That has to stay a cancellation:
     * as a `VideoResolutionError` it would put an error banner in front of a user who backed out on purpose.
     */
    @Test
    fun resolveThrowsCancellationWhenTheLibraryFlagsTheRequestCancelled() = runTest {
        val manager = CallbackImageManager(info = ImageRequestInfo(isCancelled = true))
        val resolver = PhotoVideoResolver(manager)

        try {
            resolver.resolve(asset) {}
            fail("expected the resolve to throw")
        } catch (e: CancellationException) {
            // Expected.
        }
    }

    // MARK: - Failure classification

    /**
     * A URL-loading failure is the shape a dead connection takes, and it names a download failure even when the
     * library never got far enough to report a single download tick.
     */
    @Test
    fun aURLLoadingFailureIsAnICloudDownloadFailure() = runTest {
        val error = UnknownHostException("Unable to resolve host")
        val failure = unwrap(classifyFailure(CallbackImageManager.failing(error)))

        assertEquals(Classification.iCloudDownloadFailed, failure.classification)
        assertSame(error, failure.underlying)
    }

    /**
     * The library reports a failed fetch under its own error too, with two distinct codes. Both mean the download
     * failed; any other code does not, which is the half of the check a type-only test would leave free to regress.
     */
    @Test
    fun onlyTheLibrarysOwnNetworkCodesCountAsICloudDownloadFailures() = runTest {
        val cases = listOf(
            PhotoLibraryError.Code.networkAccessRequired to Classification.iCloudDownloadFailed,
            PhotoLibraryError.Code.networkError to Classification.iCloudDownloadFailed,
            PhotoLibraryError.Code.invalidResource to Classification.unavailable,
        )

        for ((code, expected) in cases) {
            val manager = CallbackImageManager.failing(PhotoLibraryError(code))
            val failure = unwrap(classifyFailure(manager))
            assertEquals("PhotoLibraryError code $code", expected, failure.classification)
        }
    }

    /**
     * A local read failure with no download in sight is not a connectivity problem: telling the user to check
     * their connection would send them chasing the wrong thing.
     */
    @Test
    fun aLocalFailureWithNoDownloadInSightIsUnavailable() = runTest {
        val error = FileNotFoundException("/no/such/file")
        val failure = unwrap(classifyFailure(CallbackImageManager.failing(error)))

        assertEquals(Classification.unavailable, failure.classification)
    }

    /**
     * The very same error, once the library has reported download progress, *is* a download failure. The download
     * flag is the only thing separating this from the case above, so the two only mean anything as a pair.
     */
    @Test
    fun theSameFailureAfterADownloadTickBlamesICloud() = runTest {
        val error = FileNotFoundException("/no/such/file")
        val manager = CallbackImageManager.failing(error, downloadTicks = listOf(0.3))
        val failure = unwrap(classifyFailure(manager))

        assertEquals(Classification.iCloudDownloadFailed, failure.classification)
    }

    /**
     * A library can return nothing and say nothing — a video deleted mid-flight, an unsupported format. There is no
     * underlying error to carry and nothing to blame on the network.
     */
    @Test
    fun aFailureWithNoInfoAtAllIsUnavailableWithNoUnderlyingError() = runTest {
        val failure = unwrap(classifyFailure(CallbackImageManager()))

        assertEquals(Classification.unavailable, failure.classification)
        assertNull(failure.underlying)
    }

    // MARK: - Error copy

    /**
     * Three cases because there are three different things the user can do about a failure: retry on a better
     * connection, retry at all, or give up on this video.
     */
    @Test
    fun eachResolutionErrorCarriesItsOwnMessage() {
        assertEquals(
            "Couldn't download this video. Check your connection and try again.",
            VideoResolutionError.ICloudDownloadFailed(null).message,
        )
        assertEquals("Couldn't prepare this video for analysis.", VideoResolutionError.ExportFailed(null).message)
        assertEquals("This video isn't available.", VideoResolutionError.Unavailable(null).message)
    }

    /**
     * An underlying error is appended, never substituted: the system's own copy ("the operation couldn't be
     * completed") is the part that tells the user nothing.
     */
    @Test
    fun anUnderlyingErrorIsAppendedToTheMessageRatherThanReplacingIt() {
        val underlying = SocketTimeoutException("The request timed out.")
        val plain = unwrap(VideoResolutionError.Unavailable(null).message)
        val annotated = unwrap(VideoResolutionError.Unavailable(underlying).message)

        assertEquals("$plain (The request timed out.)", annotated)
    }

    // MARK: - Resolution progress phases

    /**
     * The composition path emits downloading for the download phase and exporting immediately before the export
     * starts — and exporting still arrives when the export itself fails, so a failed export can't leave the UI
     * parked on the download bar either. A download tick the library reports for the export request itself
     * arrives after exporting; the resolver forwards it untouched — the view model, not the resolver, owns the
     * phase policy (see `resolutionDropsDownloadingEventsAfterExporting`).
     */
    @Test
    fun resolveEmitsDownloadingThenExportingForCompositionAsset() = runTest {
        val manager = CompositionImageManager()
        val resolver = PhotoVideoResolver(manager)
        val log = ProgressEventLog()

        try {
            resolver.resolve(asset) { log.append(it) }
            fail("expected the export to fail")
        } catch (e: VideoResolutionError) {
            assertTrue("expected exportFailed, got $e", e is VideoResolutionError.ExportFailed)
        }

        assertEquals(
            listOf(
                ResolutionProgress.Downloading(0.5),
                ResolutionProgress.Exporting,
                ResolutionProgress.Downloading(0.9),
            ),
            log.events,
        )
        assertTrue("the export must actually run after exporting", manager.exportRequested)
    }

    /**
     * Videos that resolve to a URI never take the export path, so no exporting event may be emitted for them —
     * the determinate download bar belongs to the download alone.
     */
    @Test
    fun resolveNeverEmitsExportingForDirectURLAsset() = runTest {
        val resolver = PhotoVideoResolver(DirectURLImageManager())
        val log = ProgressEventLog()

        val resolved = resolver.resolve(asset) { log.append(it) }

        assertEquals("turnip-test-direct.mp4", File(resolved).name)
        assertEquals(listOf<ResolutionProgress>(ResolutionProgress.Downloading(0.5)), log.events)
    }

    /**
     * The phase is monotonic at the view-model layer: once exporting lands, a late downloading tick — the reused
     * request options reporting for the export request, or a main-thread hop landing out of order — must not flip
     * the rendered fraction back to a determinate bar. A per-event overwrite would render this sequence as
     * `[0.5, nil, 0.9]`; it must stay `[0.5, nil, nil]`, with the banner on "Preparing video…" for the rest of the
     * export.
     */
    @Test
    fun resolutionDropsDownloadingEventsAfterExporting() {
        var resolution = VideoLibraryViewModel.Resolution(assetIdentifier = "asset-1", downloadProgress = null)
        val fractions = mutableListOf<Double?>()
        for (event in listOf(
            ResolutionProgress.Downloading(0.5),
            ResolutionProgress.Exporting,
            ResolutionProgress.Downloading(0.9),
        )) {
            resolution = resolution.apply(event)
            fractions += resolution.downloadProgress
        }

        assertEquals(listOf(0.5, null, null), fractions)
    }

    // MARK: - Temporary export cleanup

    /** `deleteTemporaryExport` removes a composition export the resolver created: prefix plus directly in tmp. */
    @Test
    fun deleteTemporaryExportRemovesResolverCreatedFile() {
        val file = AppDirectories.temporary.resolve(
            "${PhotoVideoResolver.temporaryExportFilenamePrefix}${UUID.randomUUID().uuidString}.mp4",
        )
        assertTrue(file.createNewFile())

        PhotoVideoResolver.deleteTemporaryExport(file.toURI())

        assertFalse(file.exists())
    }

    /**
     * The guard must discriminate on location, not just the name: a prefixed file *outside* tmp is never deleted.
     * Deleting the wrong file here would mean deleting something of the user's, so this is the test that earns the
     * guard.
     */
    @Test
    fun deleteTemporaryExportKeepsPrefixedFileOutsideTemporaryDirectory() {
        val directory = AppDirectories.temporary.resolve(UUID.randomUUID().uuidString)
        assertTrue(directory.mkdirs())
        val file = directory.resolve(
            "${PhotoVideoResolver.temporaryExportFilenamePrefix}${UUID.randomUUID().uuidString}.mp4",
        )
        assertTrue(file.createNewFile())

        PhotoVideoResolver.deleteTemporaryExport(file.toURI())

        assertTrue("must not delete files outside tmp, whatever their name", file.exists())
    }

    /** A non-export temp file is left alone — the cleanup is not a license to empty tmp. */
    @Test
    fun deleteTemporaryExportKeepsUnprefixedFileInTemporaryDirectory() {
        val file = AppDirectories.temporary.resolve("${UUID.randomUUID().uuidString}.mp4")
        assertTrue(file.createNewFile())

        PhotoVideoResolver.deleteTemporaryExport(file.toURI())

        assertTrue(file.exists())
    }

    /** The launch sweep removes orphaned exports and leaves everything else in tmp alone. */
    @Test
    fun deleteOrphanedTemporaryExportsSweepsOnlyPrefixedFiles() {
        val orphan = AppDirectories.temporary.resolve(
            "${PhotoVideoResolver.temporaryExportFilenamePrefix}${UUID.randomUUID().uuidString}.mp4",
        )
        val innocent = AppDirectories.temporary.resolve("${UUID.randomUUID().uuidString}.mp4")
        assertTrue(orphan.createNewFile())
        assertTrue(innocent.createNewFile())

        PhotoVideoResolver.deleteOrphanedTemporaryExports(Instant.now())

        assertFalse(orphan.exists())
        assertTrue(innocent.exists())
    }

    /** The recordings sweep removes orphaned camera temp files and leaves everything else alone. */
    @Test
    fun deleteOrphanedTemporaryRecordingsSweepsOnlyPrefixedFiles() {
        val orphan = AppDirectories.temporary.resolve(
            "${CameraCaptureViewModel.recordingFilenamePrefix}${UUID.randomUUID().uuidString}.mp4",
        )
        val innocent = AppDirectories.temporary.resolve("${UUID.randomUUID().uuidString}.mp4")
        assertTrue(orphan.createNewFile())
        assertTrue(innocent.createNewFile())

        PhotoVideoResolver.deleteOrphanedTemporaryRecordings(Instant.now())

        assertFalse(orphan.exists())
        assertTrue(innocent.exists())
    }

    /**
     * The sweep must not race in-flight resolutions: an export this session writes while the sweep is still running
     * is dated after the launch timestamp, so it survives.
     */
    @Test
    fun deleteOrphanedTemporaryExportsKeepsFilesCreatedAfterLaunch() {
        val orphan = AppDirectories.temporary.resolve(
            "${PhotoVideoResolver.temporaryExportFilenamePrefix}${UUID.randomUUID().uuidString}.mp4",
        )
        assertTrue(orphan.createNewFile())
        // Pin the orphan to a previous session explicitly; file-time granularity is not something this test should
        // depend on.
        orphan.setLastModified(Instant.now().minusSeconds(3600).toEpochMilli())
        val launchDate = Instant.now()
        val inFlight = AppDirectories.temporary.resolve(
            "${PhotoVideoResolver.temporaryExportFilenamePrefix}${UUID.randomUUID().uuidString}.mp4",
        )
        assertTrue(inFlight.createNewFile())
        // Pinned too: Linux stamps files from a coarse clock that can lag `Instant.now()` by a tick, so a file
        // written just after launch can carry a time just before it.
        inFlight.setLastModified(launchDate.plusSeconds(1).toEpochMilli())

        PhotoVideoResolver.deleteOrphanedTemporaryExports(launchDate)

        assertFalse("an export orphaned by a previous session is still swept", orphan.exists())
        assertTrue("an export written after launch must survive the sweep", inFlight.exists())
    }

    /**
     * Which `VideoResolutionError` case came back. The error itself isn't compared — it carries an arbitrary
     * underlying error — so the case is compared on its own.
     */
    private enum class Classification { iCloudDownloadFailed, exportFailed, unavailable }

    private data class Failure(val classification: Classification, val underlying: Throwable?)

    /**
     * Resolves against [manager] and reports how the failure was classified, failing the test if the resolve
     * unexpectedly succeeds or throws something other than a `VideoResolutionError`.
     */
    private suspend fun classifyFailure(manager: StubImageManager): Failure? {
        try {
            PhotoVideoResolver(manager).resolve(asset) {}
            fail("expected the resolve to throw")
        } catch (error: VideoResolutionError) {
            return when (error) {
                is VideoResolutionError.ICloudDownloadFailed ->
                    Failure(Classification.iCloudDownloadFailed, error.underlying)
                is VideoResolutionError.ExportFailed -> Failure(Classification.exportFailed, error.underlying)
                is VideoResolutionError.Unavailable -> Failure(Classification.unavailable, error.underlying)
            }
        }
        return null
    }

    /** Races [task] against a timeout so a leaked continuation fails the test instead of hanging it. */
    private suspend fun outcome(task: Deferred<URI>, timeoutMillis: Long): Outcome {
        withTimeoutOrNull(timeoutMillis) { task.join() } ?: return Outcome.TimedOut
        return Outcome.Finished(runCatching { task.await() })
    }
}

/** `XCTUnwrap`. */
private fun <T : Any> unwrap(value: T?): T {
    assertNotNull(value)
    return value!!
}
