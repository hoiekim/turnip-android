package com.hoiekim.turnip.processing

import com.hoiekim.turnip.foundation.AppDirectories
import com.hoiekim.turnip.foundation.CGSize
import com.hoiekim.turnip.foundation.TimeInterval
import com.hoiekim.turnip.pose.MultiPoseFrame
import com.hoiekim.turnip.pose.PoseFixture
import com.hoiekim.turnip.pose.single
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import java.io.File
import java.util.UUID

/**
 * The archive keeps a video's pose until the app is deleted, so analyzing it again reads the frames instead of
 * scoring them. These pin what reuse depends on: the frames come back whole, with the spacing and size they were
 * scored at, only for the file they were scored from, and whatever a run does with them leaves the entry as it was.
 *
 * Two cases need a device and are in `androidTest` (`VideoPoseArchiveDeviceTests`): that the archive is left out of
 * backups, which on Android is where its directory lives, and the fingerprint of a real file.
 */
class VideoPoseArchiveTests {
    private lateinit var directory: File
    private lateinit var root: File

    /** The poses' own stores are scratch files in the app's temporary directory: a fresh one per test. */
    @Before
    fun setUp() {
        directory = File(System.getProperty("java.io.tmpdir"), "turnip-pose-archive-test-${UUID.randomUUID()}")
        root = File(System.getProperty("java.io.tmpdir"), "turnip-pose-archive-root-${UUID.randomUUID()}")
        AppDirectories.useRootForTests(root)
    }

    @After
    fun tearDown() {
        AppDirectories.useRootForTests(null)
        directory.deleteRecursively()
        root.deleteRecursively()
    }

    private val file = VideoPoseArchive.Fingerprint(duration = 10.0, frameHashes = listOf(0x0F0FuL, 0xFF00uL, 0x00FFuL))

    private fun pose(count: Int, interval: TimeInterval = 0.1): PartialPoseFrames = PartialPoseFrames(
        frames = (0 until count).map { MultiPoseFrame.single(PoseFixture.body(index = it, hip = 0.5f to 0.5f)) },
        interval = interval, renderedPixelSize = CGSize(48.0, 64.0),
    )

    @Test
    fun testAKeptPoseComesBackWithItsSpacingAndSize() {
        val archive = VideoPoseArchive(directory = directory)
        val kept = pose(count = 5, interval = 0.1)
        // A real identifier's shape: slashes, which the entry's file name can't carry as they are.
        archive.keep(kept, "4E2B-91A0/L0/001", fingerprint = file)

        val read = archive.pose("4E2B-91A0/L0/001", fingerprint = file).unwrapped()
        assertEquals(kept.store.loadAll().map { it.timestamp }, read.store.loadAll().map { it.timestamp })
        assertEquals(0.1, read.interval, 0.0)
        assertEquals(CGSize(48.0, 64.0), read.renderedPixelSize)
    }

    /**
     * An edit saved in the gallery keeps the identifier but not the file: a trim of a frame changes the length, a
     * crop or a turn the pictures. Either passes the old pose over; a few bits of scaling difference in the pictures
     * don't.
     */
    @Test
    fun testAPoseIsOnlyForTheFileItWasScoredFrom() {
        val archive = VideoPoseArchive(directory = directory)
        archive.keep(pose(count = 3), "video", fingerprint = file)

        val rescaled = VideoPoseArchive.Fingerprint(duration = 10.0, frameHashes = listOf(0x0F0EuL, 0xFF01uL, 0x00FFuL))
        assertNotNull(archive.pose("video", fingerprint = rescaled))
        val trimmed = VideoPoseArchive.Fingerprint(duration = 10 - 1.0 / 60, frameHashes = file.frameHashes)
        assertNull("a video trimmed by a frame read its old pose", archive.pose("video", fingerprint = trimmed))
        val turned = VideoPoseArchive.Fingerprint(duration = 10.0, frameHashes = listOf(0xF0F0uL, 0x00FFuL, 0xFF00uL))
        assertNull("a turned picture read its old pose", archive.pose("video", fingerprint = turned))
        assertNull(archive.pose("another video", fingerprint = file))
    }

    @Test
    fun testKeepingAgainReplacesTheEntry() {
        val archive = VideoPoseArchive(directory = directory)
        archive.keep(pose(count = 3), "video", fingerprint = file)
        archive.keep(pose(count = 6, interval = 0.2), "video", fingerprint = file)

        val read = archive.pose("video", fingerprint = file).unwrapped()
        assertEquals(6, read.store.count)
        assertEquals(0.2, read.interval, 0.0)
    }

    /** The pose handed out is in a store of its own: a run that discards it leaves the entry. */
    @Test
    fun testTheEntryOutlivesTheStoreItHandsOut() {
        val archive = VideoPoseArchive(directory = directory)
        archive.keep(pose(count = 3), "video", fingerprint = file)

        archive.pose("video", fingerprint = file).unwrapped().store.discard()
        assertEquals(3, archive.pose("video", fingerprint = file)?.store?.count)
    }

    @Test
    fun testAPoseWithNoFramesIsNotKept() {
        val archive = VideoPoseArchive(directory = directory)
        archive.keep(pose(count = 0), "video", fingerprint = file)

        assertNull(archive.pose("video", fingerprint = file))
    }

    @Test
    fun testNoDirectoryKeepsNothing() {
        val archive = VideoPoseArchive(directory = null)
        archive.keep(pose(count = 2), "video", fingerprint = file)

        assertNull(archive.pose("video", fingerprint = file))
    }

    // Fingerprint

    /**
     * A grey picture, white on its left half and black on its right, or the other way round, at the hash's own
     * 8 × 8, so no scaling blurs the edge between them.
     */
    private fun halves(whiteOnTheLeft: Boolean): VideoPoseArchive.Fingerprint.GrayImage {
        val side = 8
        val pixels = IntArray(side * side) { index ->
            val onTheLeft = index % side < side / 2
            if (onTheLeft == whiteOnTheLeft) 255 else 0
        }
        return VideoPoseArchive.Fingerprint.GrayImage(width = side, height = side, pixels = pixels)
    }

    /** The hash is the picture's bright and dark: the same picture gives the same bits, and the picture turned half
     * round gives none of them. */
    @Test
    fun testTheAverageHashTellsAPictureFromItsMirror() {
        val left = VideoPoseArchive.Fingerprint.averageHash(halves(whiteOnTheLeft = true)).unwrapped()
        val again = VideoPoseArchive.Fingerprint.averageHash(halves(whiteOnTheLeft = true)).unwrapped()
        val right = VideoPoseArchive.Fingerprint.averageHash(halves(whiteOnTheLeft = false)).unwrapped()

        assertEquals(left, again)
        assertEquals("half the pixels are brighter than the mean", 32, left.countOneBits())
        assertEquals("the mirror shares no bright pixel", ULong.MAX_VALUE, left xor right)
    }
}
