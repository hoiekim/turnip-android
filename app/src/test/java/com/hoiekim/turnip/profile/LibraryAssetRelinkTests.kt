package com.hoiekim.turnip.profile

import com.hoiekim.turnip.contribution.TrickVocabulary
import com.hoiekim.turnip.drafts.Draft
import com.hoiekim.turnip.foundation.TimeInterval
import com.hoiekim.turnip.foundation.uuidString
import com.hoiekim.turnip.trickdetection.TrickWindow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.yield
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.time.Instant
import java.util.UUID
import java.util.concurrent.Semaphore
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.roundToLong

/** Holds a relink pass inside its first gallery lookup until the test lets it go. */
private class PassGate {
    val entered = Semaphore(0)
    val release = Semaphore(0)

    fun pass() {
        entered.release()
        release.acquire()
    }
}

/** Counts relink passes by their first gallery lookup. */
private class PassCounter {
    private val value = AtomicInteger(0)

    val count: Int get() = value.get()

    fun increment() {
        value.incrementAndGet()
    }
}

/**
 * A stand-in media library: each asset's local identifier on this device, its cloud identifier, and its creation date
 * and duration.
 */
private data class FakePhotos(
    val assets: List<Asset>,
    val wholeLibrary: Boolean = true,
    val gate: PassGate? = null,
    val counter: PassCounter? = null,
) {
    data class Asset(
        val localID: String,
        val cloudID: String? = null,
        val createdAt: Instant = Instant.ofEpochSecond(0),
        val duration: TimeInterval = 0.0,
    )

    val lookup: LibraryAssetLookup
        get() {
            val assets = assets
            val wholeLibrary = wholeLibrary
            val gate = gate
            val counter = counter
            return LibraryAssetLookup(
                canReadWholeLibrary = { wholeLibrary },
                existing = { localIDs ->
                    counter?.increment()
                    gate?.pass()
                    assets.map { it.localID }.toSet().intersect(localIDs.toSet())
                },
                cloudIDs = { localIDs ->
                    val found = mutableMapOf<String, String>()
                    for (asset in assets) {
                        if (asset.localID in localIDs) asset.cloudID?.let { found[asset.localID] = it }
                    }
                    found
                },
                localIDs = { cloudIDs ->
                    val found = mutableMapOf<String, String>()
                    for (asset in assets) {
                        val cloudID = asset.cloudID ?: continue
                        if (cloudID !in cloudIDs) continue
                        found[cloudID] = asset.localID
                    }
                    found
                },
                videos = { range ->
                    assets.filter { it.createdAt in range }
                        .map { LibraryAssetCandidate(localID = it.localID, duration = it.duration) }
                },
            )
        }
}

/**
 * A clip library restored onto a new phone holds the old phone's media identifiers, which name nothing there: its
 * records find their videos again by cloud identifier, or, for records with none that were saved on another device,
 * by date and duration.
 */
class LibraryAssetRelinkTests {
    private lateinit var directory: File
    private val fileURL: File get() = File(directory, "library.json")
    private val recorded = Instant.ofEpochSecond(1_790_000_000)
    private var clock = Instant.ofEpochSecond(1_800_000_000)

    @Before
    fun setUp() {
        Dispatchers.setMain(StandardTestDispatcher())
        directory = File(System.getProperty("java.io.tmpdir"), "turnip-relink-test-${UUID.randomUUID().uuidString}")
    }

    @After
    fun tearDown() {
        directory.deleteRecursively()
        Dispatchers.resetMain()
    }

    private fun Instant.adding(seconds: TimeInterval): Instant = plusNanos((seconds * 1e9).roundToLong())

    /**
     * The library file as the app on [device] opens it; a `null` device is a build from before the library stamped its
     * records.
     */
    private fun makeLibrary(device: String?): ClipLibrary = ClipLibrary(
        fileURL = fileURL,
        vocabulary = { TrickVocabulary.seed },
        now = { clock },
        announce = {},
        deviceMark = { device },
    )

    private fun savedClip(
        start: TimeInterval,
        length: TimeInterval = 1.5,
        export: String,
        id: UUID = UUID.randomUUID(),
        poseID: String? = null,
    ): LibrarySave.Clip = LibrarySave.Clip(
        id = id,
        window = TrickWindow(startTime = start, endTime = start + length),
        exportAssetID = export,
        names = emptyList(),
        isMe = true,
        isAutoDetected = true,
        proposal = null,
        poseID = poseID,
    )

    /** A library with one clip of one video, saved on [device]. */
    private fun savedLibrary(
        device: String?,
        clip: UUID = UUID.randomUUID(),
        export: String = "old-export",
        source: String = "old-source",
    ): ClipLibrary {
        val library = makeLibrary(device)
        library.record(
            LibrarySave(
                sourceAssetID = source,
                sourceDuration = 30.0,
                clips = listOf(savedClip(4.0, export = export, id = clip, poseID = "pose-a")),
                dismissedWindows = listOf(
                    DismissedWindow(sourceAssetID = source, poseID = "pose-a", startFrame = 100, endFrame = 115),
                ),
            ),
            sourceRecordedAt = recorded,
        )
        return library
    }

    private val oldPhotos = FakePhotos(
        assets = listOf(
            FakePhotos.Asset(localID = "old-export", cloudID = "cloud-export"),
            FakePhotos.Asset(localID = "old-source", cloudID = "cloud-source"),
        ),
    )

    /** A library saved on the old phone, which has kept its videos' cloud identifiers, as the new phone opens it. */
    private suspend fun restoredLibrary(clip: UUID = UUID.randomUUID()): ClipLibrary {
        savedLibrary("old-phone", clip = clip).relinkAssets(oldPhotos.lookup)
        return makeLibrary("new-phone")
    }

    // region By cloud identifier

    @Test
    fun testTheDeviceThatSavedAClipKeepsItsVideosICloudIdentifiers() = runTest {
        val library = savedLibrary("old-phone")
        library.relinkAssets(oldPhotos.lookup)

        assertEquals("old-export", library.clips.firstOrNull()?.exportAssetID)
        assertEquals("cloud-export", library.clips.firstOrNull()?.exportCloudID)
        assertEquals("old-phone", library.clips.firstOrNull()?.savedOn)
        assertEquals("cloud-source", library.sources.firstOrNull()?.cloudID)
        assertEquals("old-phone", library.sources.firstOrNull()?.savedOn)
        assertEquals(library.clips, makeLibrary("old-phone").clips)
        assertEquals(library.sources, makeLibrary("old-phone").sources)
    }

    @Test
    fun testARestoredLibraryFindsItsVideosByTheirICloudIdentifiers() = runTest {
        val clipID = UUID.randomUUID()
        val restored = restoredLibrary(clip = clipID)
        val newPhotos = FakePhotos(
            assets = listOf(
                FakePhotos.Asset(localID = "new-export", cloudID = "cloud-export"),
                FakePhotos.Asset(localID = "new-source", cloudID = "cloud-source"),
            ),
        )
        restored.relinkAssets(newPhotos.lookup)

        val clip = restored.clip(clipID)
        assertEquals("new-export", clip?.exportAssetID)
        assertEquals("cloud-export", clip?.exportCloudID)
        assertEquals("new-source", clip?.sourceAssetID)
        assertEquals(
            listOf(
                LibrarySource(
                    assetID = "new-source",
                    cloudID = "cloud-source",
                    savedOn = "old-phone",
                    recordedAt = recorded,
                    duration = 30.0,
                ),
            ),
            restored.sources,
        )
        assertEquals(listOf("new-source"), restored.dismissedWindows.map { it.sourceAssetID })

        val relaunched = makeLibrary("new-phone")
        assertEquals(restored.clips, relaunched.clips)
        assertEquals(restored.sources, relaunched.sources)
        assertEquals(restored.dismissedWindows, relaunched.dismissedWindows)
    }

    /**
     * A cloud library brings a restored device's videos down over time: a video not there yet keeps its record as it
     * was, and a later pass finds it.
     */
    @Test
    fun testAVideoICloudHasntBroughtDownYetIsFoundOnALaterPass() = runTest {
        val restored = restoredLibrary()

        restored.relinkAssets(FakePhotos(assets = emptyList()).lookup)
        assertEquals("old-export", restored.clips.firstOrNull()?.exportAssetID)
        assertEquals("cloud-export", restored.clips.firstOrNull()?.exportCloudID)

        val arrived = FakePhotos(assets = listOf(FakePhotos.Asset(localID = "new-export", cloudID = "cloud-export")))
        restored.relinkAssets(arrived.lookup)
        assertEquals("new-export", restored.clips.firstOrNull()?.exportAssetID)
    }

    /**
     * The same video saved again on the new device before the pass ran has a record of its own: the restored one joins
     * it.
     */
    @Test
    fun testAVideoSavedAgainOnTheNewDeviceJoinsItsRestoredRecord() = runTest {
        val restored = restoredLibrary()
        restored.record(
            LibrarySave(
                sourceAssetID = "new-source",
                sourceDuration = 30.0,
                clips = listOf(savedClip(12.0, export = "export-b")),
            ),
            sourceRecordedAt = recorded,
        )

        val newPhotos = FakePhotos(
            assets = listOf(
                FakePhotos.Asset(localID = "new-export", cloudID = "cloud-export"),
                FakePhotos.Asset(localID = "new-source", cloudID = "cloud-source"),
                FakePhotos.Asset(localID = "export-b", cloudID = "cloud-b"),
            ),
        )
        restored.relinkAssets(newPhotos.lookup)

        assertEquals(
            listOf(
                LibrarySource(
                    assetID = "new-source",
                    cloudID = "cloud-source",
                    savedOn = "new-phone",
                    recordedAt = recorded,
                    duration = 30.0,
                ),
            ),
            restored.sources,
        )
        assertEquals(listOf("new-source", "new-source"), restored.clips.map { it.sourceAssetID })
    }

    /** A clip saved again gets a new video; the cloud identifier of the one it replaced goes with it. */
    @Test
    fun testSavingAClipAgainWithANewVideoDropsTheOldICloudIdentifier() = runTest {
        val clipID = UUID.randomUUID()
        val library = savedLibrary("old-phone", clip = clipID)
        library.relinkAssets(oldPhotos.lookup)
        assertEquals("cloud-export", library.clip(clipID)?.exportCloudID)

        library.record(
            LibrarySave(
                sourceAssetID = "old-source",
                sourceDuration = 30.0,
                clips = listOf(savedClip(4.0, export = "re-export", id = clipID)),
            ),
            sourceRecordedAt = recorded,
        )
        assertEquals("re-export", library.clip(clipID)?.exportAssetID)
        assertNull(library.clip(clipID)?.exportCloudID)
        assertEquals("cloud-source", library.sources.firstOrNull()?.cloudID)
    }

    /**
     * A save made while a pass waits on the gallery keeps its video: the pass only changes a record that still holds
     * what it read.
     */
    @Test
    fun testAClipSavedAgainDuringAPassKeepsItsNewVideo() = runTest {
        val clipID = UUID.randomUUID()
        val restored = restoredLibrary(clip = clipID)
        val gate = PassGate()
        val newPhotos = FakePhotos(
            assets = listOf(FakePhotos.Asset(localID = "new-export", cloudID = "cloud-export")),
            gate = gate,
        )

        val lookup = newPhotos.lookup
        val pass = launch { restored.relinkAssets(lookup) }
        var entered = false
        val deadline = System.nanoTime() + 5_000_000_000L
        while (!entered && System.nanoTime() < deadline) {
            entered = gate.entered.tryAcquire()
            if (!entered) yield()
        }
        assertTrue("the pass never reached the gallery", entered)

        restored.record(
            LibrarySave(
                sourceAssetID = "old-source",
                sourceDuration = 30.0,
                clips = listOf(savedClip(4.0, export = "re-export", id = clipID)),
            ),
            sourceRecordedAt = recorded,
        )
        gate.release.release()
        pass.join()

        assertEquals("re-export", restored.clip(clipID)?.exportAssetID)
        assertNull(restored.clip(clipID)?.exportCloudID)
    }

    /**
     * The Profile starts a pass whenever it appears and the app becomes active, but asks the gallery at most once per
     * interval.
     */
    @Test
    fun testTheProfilesPassesComeAtMostOncePerInterval() = runTest {
        val library = savedLibrary("old-phone")
        val counter = PassCounter()
        val photos = oldPhotos.copy(counter = counter)

        library.relinkAssetsIfDue(photos.lookup)
        clock = clock.adding(60.0)
        library.relinkAssetsIfDue(photos.lookup)
        assertEquals(1, counter.count)

        clock = clock.adding(ClipLibrary.relinkInterval)
        library.relinkAssetsIfDue(photos.lookup)
        assertEquals(2, counter.count)
    }

    // endregion

    // region By date and duration

    /**
     * A library saved before the library kept cloud identifiers, opened on a new phone: a source matches by the
     * creation date and duration the library read from it, an exported clip by its window's duration and a creation
     * date during its save. The cloud identifiers are kept as they're found.
     */
    @Test
    fun testALibrarySavedBeforeICloudIdentifiersFindsItsVideosOnANewPhone() = runTest {
        savedLibrary(null)
        val restored = makeLibrary("new-phone")
        val newPhotos = FakePhotos(
            assets = listOf(
                FakePhotos.Asset(
                    localID = "new-source",
                    cloudID = "cloud-source",
                    createdAt = recorded,
                    duration = 30.1,
                ),
                FakePhotos.Asset(
                    localID = "new-export",
                    cloudID = "cloud-export",
                    createdAt = clock.adding(-20.0),
                    duration = 1.52,
                ),
                FakePhotos.Asset(localID = "unrelated", createdAt = clock.adding(-30.0), duration = 4.0),
            ),
        )
        restored.relinkAssets(newPhotos.lookup)

        assertEquals("new-export", restored.clips.firstOrNull()?.exportAssetID)
        assertEquals("cloud-export", restored.clips.firstOrNull()?.exportCloudID)
        assertEquals("new-source", restored.clips.firstOrNull()?.sourceAssetID)
        assertEquals("cloud-source", restored.sources.firstOrNull()?.cloudID)
    }

    /**
     * A discarded draft's take never reached the gallery, so its source names no video to find: on a new phone, a
     * video recorded at the same moment and of the same length is not taken for it.
     */
    @Test
    fun testADiscardedDraftsSourceIsNotMatchedToAVideo() = runTest {
        val source = Draft.assetIdentifierPrefix + UUID.randomUUID().uuidString
        savedLibrary("old-phone", source = source)
        val restored = makeLibrary("new-phone")
        val newPhotos = FakePhotos(
            assets = listOf(
                FakePhotos.Asset(localID = "old-export", cloudID = "cloud-export"),
                FakePhotos.Asset(localID = "same-moment", createdAt = recorded, duration = 30.0),
            ),
        )
        restored.relinkAssets(newPhotos.lookup)

        assertEquals(source, restored.sources.firstOrNull()?.assetID)
        assertEquals(source, restored.clips.firstOrNull()?.sourceAssetID)
    }

    /**
     * Under partial access a video outside the selection looks gone, so the match by date and duration waits for full
     * access; the map by cloud identifier is exact and doesn't.
     */
    @Test
    fun testUnderLimitedAccessOnlyTheICloudMatchRuns() = runTest {
        val library = savedLibrary(null)
        library.relinkAssets(oldPhotos.lookup)
        library.record(
            LibrarySave(
                sourceAssetID = "source-b",
                sourceDuration = 30.0,
                clips = listOf(savedClip(2.0, export = "old-b")),
            ),
            sourceRecordedAt = null,
        )
        val restored = makeLibrary("new-phone")
        var newPhotos = FakePhotos(
            assets = listOf(
                FakePhotos.Asset(localID = "new-export", cloudID = "cloud-export"),
                FakePhotos.Asset(localID = "new-b", createdAt = clock.adding(-20.0), duration = 1.5),
            ),
            wholeLibrary = false,
        )

        restored.relinkAssets(newPhotos.lookup)
        assertEquals(listOf("new-export", "old-b"), restored.clips.map { it.exportAssetID })

        newPhotos = newPhotos.copy(wholeLibrary = true)
        restored.relinkAssets(newPhotos.lookup)
        assertEquals(listOf("new-export", "new-b"), restored.clips.map { it.exportAssetID })
    }

    /**
     * A clip whose video was deleted from the gallery on the phone that saved it stays without one, even with a video
     * there that would fit it: whether it was saved before or after the library stamped its records.
     */
    @Test
    fun testOnThePhoneThatSavedItAClipDeletedInPhotosIsNotMatched() = runTest {
        val library = makeLibrary(null)
        library.record(
            LibrarySave(
                sourceAssetID = "source",
                sourceDuration = 30.0,
                clips = listOf(
                    savedClip(2.0, export = "kept"),
                    savedClip(8.0, length = 2.5, export = "deleted-before"),
                ),
            ),
            sourceRecordedAt = recorded,
        )
        val updated = makeLibrary("old-phone")
        updated.record(
            LibrarySave(
                sourceAssetID = "source",
                sourceDuration = 30.0,
                clips = listOf(savedClip(14.0, length = 3.5, export = "deleted-after")),
            ),
            sourceRecordedAt = recorded,
        )
        val photos = FakePhotos(
            assets = listOf(
                FakePhotos.Asset(localID = "kept", createdAt = clock.adding(-40.0), duration = 1.5),
                FakePhotos.Asset(localID = "camera-a", createdAt = clock.adding(-30.0), duration = 2.5),
                FakePhotos.Asset(localID = "camera-b", createdAt = clock.adding(-20.0), duration = 3.5),
            ),
        )

        updated.relinkAssets(photos.lookup)
        assertEquals(listOf("kept", "deleted-before", "deleted-after"), updated.clips.map { it.exportAssetID })
        makeLibrary("old-phone").relinkAssets(photos.lookup)
        assertEquals(
            listOf("kept", "deleted-before", "deleted-after"),
            makeLibrary("old-phone").clips.map { it.exportAssetID },
        )
    }

    /**
     * Two clips of one save so close in length that each fits the other's video: the one video that has arrived goes
     * to neither, rather than to whichever clip comes first.
     */
    @Test
    fun testAVideoTwoClipsCouldBeIsGivenToNeither() = runTest {
        val library = makeLibrary(null)
        library.record(
            LibrarySave(
                sourceAssetID = "source",
                sourceDuration = 30.0,
                clips = listOf(
                    savedClip(2.0, length = 1.6, export = "old-a"),
                    savedClip(8.0, length = 1.65, export = "old-b"),
                ),
            ),
            sourceRecordedAt = recorded,
        )
        val restored = makeLibrary("new-phone")
        restored.relinkAssets(
            FakePhotos(
                assets = listOf(FakePhotos.Asset(localID = "new-b", createdAt = clock.adding(-10.0), duration = 1.65)),
            ).lookup,
        )
        assertEquals(listOf("old-a", "old-b"), restored.clips.map { it.exportAssetID })
    }

    /** Two videos that could be the clip's leave it alone. */
    @Test
    fun testAClipTwoVideosCouldBeIsLeftAlone() = runTest {
        savedLibrary(null)
        val restored = makeLibrary("new-phone")
        restored.relinkAssets(
            FakePhotos(
                assets = listOf(
                    FakePhotos.Asset(localID = "first", createdAt = clock.adding(-20.0), duration = 1.5),
                    FakePhotos.Asset(localID = "second", createdAt = clock.adding(-10.0), duration = 1.5),
                ),
            ).lookup,
        )
        assertEquals("old-export", restored.clips.firstOrNull()?.exportAssetID)
    }

    /**
     * Clips saved with the cloud library off have no cloud identifier and match on a new phone by date and duration,
     * but never to a video another record holds.
     */
    @Test
    fun testAClipWithoutAnICloudIdentifierIsNotGivenAVideoAnotherClipHolds() = runTest {
        val library = makeLibrary("old-phone")
        library.record(
            LibrarySave(
                sourceAssetID = "source",
                sourceDuration = 30.0,
                clips = listOf(
                    savedClip(2.0, export = "held"),
                    savedClip(8.0, export = "old-b"),
                    savedClip(14.0, length = 2.5, export = "old-c"),
                ),
            ),
            sourceRecordedAt = recorded,
        )
        val restored = makeLibrary("new-phone")
        restored.relinkAssets(
            FakePhotos(
                assets = listOf(
                    FakePhotos.Asset(localID = "held", createdAt = clock.adding(-30.0), duration = 1.5),
                    FakePhotos.Asset(localID = "new-c", createdAt = clock.adding(-20.0), duration = 2.5),
                ),
            ).lookup,
        )
        assertEquals(listOf("held", "old-b", "new-c"), restored.clips.map { it.exportAssetID })
    }

    /** A video created long before the save can't be the clip it exported. */
    @Test
    fun testAClipIsNotMatchedOutsideItsSave() = runTest {
        savedLibrary(null)
        val restored = makeLibrary("new-phone")
        restored.relinkAssets(
            FakePhotos(
                assets = listOf(
                    FakePhotos.Asset(localID = "earlier", createdAt = clock.adding(-2.0 * 60 * 60), duration = 1.5),
                ),
            ).lookup,
        )
        assertEquals("old-export", restored.clips.firstOrNull()?.exportAssetID)
    }

    // endregion
}
