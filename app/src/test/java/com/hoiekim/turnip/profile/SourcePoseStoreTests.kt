package com.hoiekim.turnip.profile

import com.hoiekim.turnip.contribution.ContributionPose
import com.hoiekim.turnip.foundation.uuidString
import com.hoiekim.turnip.pose.PoseFixture
import com.hoiekim.turnip.trickmodel.TrickModelInput
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import java.io.File
import java.util.UUID
import kotlin.experimental.xor

/**
 * Reading a TKP1 blob back: the rebuild runs the trick model over what these return, so a pose that comes back
 * different would feed the model something it never saw at analysis.
 */
class PoseDecodingTests {
    private fun slot(value: Float): List<Float> = (0 until 51).map { value + it / 100f }

    /**
     * `POSE_FORMAT.md` §11.1's shape, at a rate that isn't canonical: the grid's own rate has to come back, not the
     * canonical one the header also carries.
     */
    private val pose: ContributionPose
        get() = ContributionPose(
            sampleRate = 12.5f,
            slots = listOf(slot(0.1f), null, slot(0.3f), null, null, slot(0.6f)),
        )

    private fun tampered(change: (ByteArray) -> Unit): ByteArray = pose.tkp1.copyOf().also(change)

    @Test
    fun testReadsBackWhatItWroteSlotForSlot() {
        assertEquals(pose, ContributionPose.tkp1(pose.tkp1))
    }

    @Test
    fun testReadsBackTheGzippedBlob() {
        assertEquals(pose, ContributionPose.gzippedTKP1(checkNotNull(pose.gzippedTKP1)))
    }

    @Test
    fun testReadsAPoseLargerThanOneInflateChunk() {
        val long = ContributionPose(sampleRate = 30f, slots = (0 until 2_000).map { slot((it % 97).toFloat() + 1) })
        assertEquals(long, ContributionPose.gzippedTKP1(checkNotNull(long.gzippedTKP1)))
    }

    /** A sample with some keypoints at zero is a sample; only a slot of nothing but zeros is a gap. */
    @Test
    fun testASampleWithZeroKeypointsIsNotAGap() {
        val values = MutableList(51) { 0f }
        values[2] = 0.9f
        val pose = ContributionPose(sampleRate = 10f, slots = listOf(values, null))
        assertEquals(listOf(values, null), ContributionPose.tkp1(pose.tkp1)?.slots)
    }

    /** What the trick model reads from a stored pose has to be what it read at analysis. */
    @Test
    fun testAStoredPoseGivesTheModelTheInputTheFramesGave() {
        val frames = PoseFixture.frames(hipXPositions = (0 until 40).map { it / 40f }, blankFrames = setOf(7, 8, 21))
        val pose = checkNotNull(ContributionPose.frames(frames, duration = 5.0))
        val stored = checkNotNull(ContributionPose.gzippedTKP1(checkNotNull(pose.gzippedTKP1)))
        assertEquals(TrickModelInput.frames(frames, duration = 5.0), TrickModelInput(pose = stored))
    }

    @Test
    fun testRefusesAnythingButAWholeBlob() {
        val tkp1 = pose.tkp1
        assertNull("empty", ContributionPose.tkp1(ByteArray(0)))
        assertNull("a header cut short", ContributionPose.tkp1(tkp1.copyOf(23)))
        assertNull("a slot cut short", ContributionPose.tkp1(tkp1.copyOf(tkp1.size - 1)))
        assertNull("a byte past the end", ContributionPose.tkp1(tkp1 + byteArrayOf(0)))
        assertNull("the magic", ContributionPose.tkp1(tampered { it[0] = 0 }))
        assertNull("the version", ContributionPose.tkp1(tampered { it[4] = 2 }))
        assertNull("the keypoint count", ContributionPose.tkp1(tampered { it[6] = 16 }))
        assertNull("the slot count", ContributionPose.tkp1(tampered { it[8] = 5 }))
    }

    /**
     * Slots are read as the grid's rate divides them, and `canonicalFrameCount` can't run on an empty grid or a rate
     * that isn't one.
     */
    @Test
    fun testRefusesAGridTheCanonicalArithmeticCantRun() {
        val empty = pose.tkp1.copyOf(24)
        assertNull("no slots", ContributionPose.tkp1(empty.replacingBytes(8, byteArrayOf(0, 0, 0, 0))))
        val zeroRate = pose.tkp1.replacingBytes(16, byteArrayOf(0, 0, 0, 0))
        assertNull("a rate of zero", ContributionPose.tkp1(zeroRate))
        val notARate = pose.tkp1.replacingBytes(16, byteArrayOf(0, 0, 0xC0.toByte(), 0x7F))
        assertNull("a rate that is not a number", ContributionPose.tkp1(notARate))
    }

    @Test
    fun testRefusesAGzipMemberCutShortOrDamaged() {
        val gzipped = checkNotNull(pose.gzippedTKP1)
        assertNull("cut short", ContributionPose.gzippedTKP1(gzipped.copyOf(gzipped.size - 9)))
        assertNull("empty", ContributionPose.gzippedTKP1(ByteArray(0)))
        val damaged = gzipped.copyOf()
        damaged[damaged.size - 6] = damaged[damaged.size - 6] xor 0xFF.toByte()
        assertNull("a failed CRC", ContributionPose.gzippedTKP1(damaged))
    }

    private fun ByteArray.replacingBytes(offset: Int, bytes: ByteArray): ByteArray =
        copyOf().also { bytes.copyInto(it, destinationOffset = offset) }
}

class SourcePoseStoreTests {
    private lateinit var directory: File
    private val store: SourcePoseStore get() = SourcePoseStore(directory = directory)

    @Before
    fun setUp() {
        directory = File(System.getProperty("java.io.tmpdir"), "turnip-poses-test-${UUID.randomUUID().uuidString}")
    }

    @After
    fun tearDown() {
        directory.deleteRecursively()
    }

    private fun pose(value: Float): ContributionPose =
        ContributionPose(sampleRate = 10f, slots = listOf(List(51) { value }, null))

    private val fileCount: Int get() = directory.list()?.size ?: 0

    @Test
    fun testAStoredPoseIsReadBackByItsID() {
        val id = checkNotNull(store.store(pose(0.2f)))
        assertEquals(pose(0.2f), store.pose(id))
    }

    /** The same pose saved again, as a second clip of one person is, shares the one file. */
    @Test
    fun testTheSamePoseIsKeptOnce() {
        assertEquals(store.store(pose(0.2f)), store.store(pose(0.2f)))
        assertEquals(1, fileCount)
    }

    /**
     * A second analysis of a video, whose person 0 may be someone else, can't touch the pose the first analysis's clips
     * name.
     */
    @Test
    fun testADifferentPoseGetsItsOwnFile() {
        val first = checkNotNull(store.store(pose(0.2f)))
        val second = checkNotNull(store.store(pose(0.7f)))
        assertNotEquals(first, second)
        assertEquals(pose(0.2f), store.pose(first))
        assertEquals(pose(0.7f), store.pose(second))
    }

    @Test
    fun testRemovingAPoseDeletesItsFile() {
        val id = checkNotNull(store.store(pose(0.2f)))
        store.remove(id)
        assertNull(store.pose(id))
        assertEquals(0, fileCount)
    }

    @Test
    fun testRemovingAPoseThatIsntThereDoesNothing() {
        store.remove("missing")
        assertEquals(0, fileCount)
    }

    @Test
    fun testAMissingPoseReadsAsNone() {
        assertNull(store.pose("missing"))
    }

    @Test
    fun testAnUnreadableFileReadsAsNone() {
        val id = checkNotNull(store.store(pose(0.2f)))
        File(directory, "$id.tkp1.gz").writeBytes("not a pose".toByteArray())
        assertNull(store.pose(id))
    }

    @Test
    fun testNoDirectoryKeepsNothing() {
        val nowhere = SourcePoseStore(directory = null)
        assertNull(nowhere.store(pose(0.2f)))
        assertNull(nowhere.pose("any"))
        nowhere.remove("any")
    }

    /** A write that can't happen says so rather than handing clips an ID with no file behind it. */
    @Test
    fun testAFailedWriteReturnsNoID() {
        directory.writeBytes(ByteArray(0))
        assertNull(store.store(pose(0.2f)))
    }

    @Test
    fun testTheStoreSitsBesideTheLibraryFile() {
        val file = File("/tmp/ClipLibrary/library.json")
        assertEquals("/tmp/ClipLibrary/poses", SourcePoseStore.besideLibraryFile(file).directory?.path)
        assertNull(SourcePoseStore.besideLibraryFile(null).directory)
    }
}
