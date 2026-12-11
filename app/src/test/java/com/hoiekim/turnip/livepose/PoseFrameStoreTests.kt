package com.hoiekim.turnip.livepose

import com.hoiekim.turnip.foundation.AppDirectories
import com.hoiekim.turnip.foundation.uuidString
import com.hoiekim.turnip.pose.MultiPoseFrame
import com.hoiekim.turnip.pose.PoseKeypoint
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.UUID

/**
 * The store is the disk half of the fix: frames are packed and appended as they are scored, and read back only when
 * the take is detected or backfilled. These tests pin the three properties the drain relies on — the file holds every
 * frame, memory stays bounded, and nothing is left behind.
 */
class PoseFrameStoreTests {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Before
    fun setUp() {
        AppDirectories.useRootForTests(temporaryFolder.root)
    }

    @After
    fun tearDown() {
        AppDirectories.useRootForTests(null)
    }

    @Test
    fun testAppendLoadAllRoundTripsValues() {
        val store = PoseFrameStore()
        val frames = (0 until 5).map { index ->
            singlePersonFrame(LivePoseFixture.body(index = index, hip = (0.4f + index.toFloat() * 0.02f) to 0.5f))
        }
        for (frame in frames) {
            store.append(frame)
        }
        store.flush()

        assertEquals(5, store.count)
        val loaded = store.loadAll()
        assertEquals(frames.map { it.frameIndex }, loaded.map { it.frameIndex })
        assertEquals(frames.map { it.timestamp }, loaded.map { it.timestamp })
        for ((got, want) in loaded.zip(frames)) {
            assertEquals(
                want.primary.keypoints.map { listOf(it.y, it.x, it.confidence) },
                got.primary.keypoints.map { listOf(it.y, it.x, it.confidence) },
            )
        }
    }

    @Test
    fun testRoundTripsMultiplePeopleAndEmptyFrames() {
        val store = PoseFrameStore()
        val people = (0 until 6).map { index ->
            fixturePerson(
                listOf(PoseKeypoint(name = "nose", y = 0.1f * index.toFloat(), x = 0.2f, confidence = 0.9f)),
                score = 0.9f - index.toFloat() * 0.1f,
            )
        }
        store.append(MultiPoseFrame(frameIndex = 7, timestamp = 0.7, people = people))
        store.append(MultiPoseFrame(frameIndex = 8, timestamp = 0.8, people = emptyList()))
        store.flush()

        val loaded = store.loadAll()
        assertEquals(2, loaded.size)
        assertEquals(6, loaded[0].people.size)
        assertEquals(people.map { it.score }, loaded[0].people.map { it.score })
        assertEquals(0, loaded[1].people.size)
        assertEquals(8, loaded[1].frameIndex)
    }

    @Test
    fun testFramesSequenceIsRepeatable() {
        val frames = (0 until 3).map { index ->
            singlePersonFrame(LivePoseFixture.body(index = index, hip = 0.5f to 0.5f))
        }
        val store = PoseFrameStore(frames = frames)

        val first = store.frames().toList()
        val second = store.frames().toList()

        assertEquals(frames.map { it.frameIndex }, first.map { it.frameIndex })
        assertEquals("a second pass re-reads the file", first.map { it.frameIndex }, second.map { it.frameIndex })
    }

    @Test
    fun testFramesSequenceReadsOnIterationNotOnCreation() {
        val frames = (0 until 3).map { index ->
            singlePersonFrame(LivePoseFixture.body(index = index, hip = 0.5f to 0.5f))
        }
        val store = PoseFrameStore(frames = frames)
        val sequence = store.frames()
        store.discard()

        assertTrue("nothing was read before iteration started", sequence.toList().isEmpty())
    }

    @Test
    fun testStoreHoldsOnlyABufferInMemory() {
        val store = PoseFrameStore()
        for (index in 0 until 1_000) {
            store.append(singlePersonFrame(LivePoseFixture.body(index = index, hip = 0.5f to 0.5f)))
        }

        assertEquals(1_000, store.count)
        assertTrue("the buffer flushes at the threshold", store.bufferedByteCount < 64 * 1024)
        store.flush()
        assertEquals("flushing early loses nothing", 1_000, store.loadAll().size)
    }

    @Test
    fun testFlushWritesTheTail() {
        val store = PoseFrameStore()
        assertFalse("no file before the first append", store.fileURL.exists())
        store.append(singlePersonFrame(LivePoseFixture.body(index = 0, hip = 0.5f to 0.5f)))
        assertFalse("one frame stays buffered", store.fileURL.exists())
        store.flush()

        assertTrue(store.fileURL.exists())
        assertEquals(1, store.loadAll().size)
    }

    @Test
    fun testEmptyStoreLoadsNothingAndCreatesNoFile() {
        val store = PoseFrameStore()
        assertTrue(store.isEmpty)
        assertTrue(store.loadAll().isEmpty())
        assertFalse(store.fileURL.exists())
    }

    @Test
    fun testPackedFileIsSmall() {
        // 100 one-person frames: ~25 KB packed against ~180 KB for the rich frames they replace. A regression that
        // stored the names or ids would show up here.
        val store = PoseFrameStore()
        for (index in 0 until 100) {
            store.append(singlePersonFrame(LivePoseFixture.body(index = index, hip = 0.5f to 0.5f)))
        }
        store.flush()

        val size = store.fileURL.length()
        assertTrue("$size bytes", size < 100 * 300)
    }

    @Test
    fun testDiscardDeletesTheFileAndIsIdempotent() {
        val store = PoseFrameStore()
        store.append(singlePersonFrame(LivePoseFixture.body(index = 0, hip = 0.5f to 0.5f)))
        store.flush()
        assertTrue(store.fileURL.exists())

        store.discard()
        assertFalse(store.fileURL.exists())
        store.discard()
        assertFalse(store.fileURL.exists())
    }

    /**
     * Swift releases the store at `store = nil` and its `deinit` deletes the file at once. The JVM has no
     * deterministic release: the store's cleaner deletes the file once the collector finds the store unreachable, so
     * this test drops the only reference, then collects until the file is gone (bounded).
     */
    @Test
    fun testDeinitDeletesTheFile() {
        val url = abandonedStoreFile()
        val deadline = System.nanoTime() + 10_000_000_000L
        while (url.exists() && System.nanoTime() < deadline) {
            System.gc()
            Thread.sleep(20)
        }
        assertFalse("an abandoned recording leaves nothing behind", url.exists())
    }

    /**
     * The pose archive copies a store's file out and reads it back into a store of its own: the copy holds every
     * frame, and the store over it deletes only its own copy.
     */
    @Test
    fun testCopyFileAndCopyingRoundTripTheFrames() {
        val frames = (0 until 4).map { singlePersonFrame(LivePoseFixture.body(index = it, hip = 0.5f to 0.5f)) }
        val original = PoseFrameStore(frames = frames)
        val url = File(System.getProperty("java.io.tmpdir"), "turnip-pose-copy-${UUID.randomUUID().uuidString}.tpos")
        try {
            original.copyFile(url)

            val copy = PoseFrameStore(url = url)
            assertEquals(4, copy.count)
            assertEquals(frames.map { it.timestamp }, copy.loadAll().map { it.timestamp })
            copy.discard()
            assertTrue("discarding the copy took the source with it", url.exists())
        } finally {
            url.delete()
        }
    }

    @Test
    fun testAStoreWithNothingInItHasNoFileToCopy() {
        val url = File(System.getProperty("java.io.tmpdir"), "turnip-pose-copy-${UUID.randomUUID().uuidString}.tpos")
        assertThrows(Exception::class.java) { PoseFrameStore().copyFile(url) }
        assertFalse(url.exists())
    }

    @Test
    fun testConvenienceInitWritesFrames() {
        val frames = (0 until 3).map { index ->
            singlePersonFrame(LivePoseFixture.body(index = index, hip = 0.5f to 0.5f))
        }
        val store = PoseFrameStore(frames = frames)

        assertEquals(3, store.count)
        assertEquals(frames.map { it.frameIndex }, store.loadAll().map { it.frameIndex })
    }

    /** A flushed store whose only reference is dropped on return, so nothing in the test keeps it reachable. */
    private fun abandonedStoreFile(): File {
        val store = PoseFrameStore()
        store.append(singlePersonFrame(LivePoseFixture.body(index = 0, hip = 0.5f to 0.5f)))
        store.flush()
        val url = store.fileURL
        assertTrue(url.exists())
        return url
    }
}
