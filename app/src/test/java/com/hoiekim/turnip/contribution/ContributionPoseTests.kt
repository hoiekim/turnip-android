package com.hoiekim.turnip.contribution

import com.hoiekim.turnip.foundation.TimeInterval
import com.hoiekim.turnip.pose.PoseFrameResult
import com.hoiekim.turnip.pose.PoseKeypoint
import com.hoiekim.turnip.trickdetection.TrickWindow
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.ByteArrayInputStream
import java.util.zip.GZIPInputStream

class ContributionPoseTests {
    /**
     * `POSE_FORMAT.md` §11.1: three frames at 10 Hz, the middle one a gap. A conformant encoder produces these exact
     * bytes, checked by the spec's digest.
     */
    @Test
    fun encodesTheFormatSpecWorkedExampleByteForByte() {
        fun frame(nose: List<Float>, shoulder: List<Float>): List<Float> {
            val values = MutableList(51) { 0f }
            for (index in 0 until 3) values[index] = nose[index]
            for (index in 0 until 3) values[15 + index] = shoulder[index]
            return values
        }
        val pose = ContributionPose(
            sampleRate = 10f,
            slots = listOf(
                frame(nose = listOf(0.5f, 0.2f, 0.95f), shoulder = listOf(0.45f, 0.35f, 0.9f)),
                null,
                frame(nose = listOf(0.51f, 0.21f, 0.94f), shoulder = listOf(0.46f, 0.36f, 0.89f)),
            ),
        )

        val blob = pose.tkp1
        assertEquals(636, blob.size)
        assertEquals("37ba29d3c206f3b9dd41219e29354c480791d000533efdfc8096ee6f0959cac9", VideoIdentity.sha256Hex(blob))
    }

    /** The upload is the same bytes in one gzip member, which the farm gunzips before decoding. */
    @Test
    fun gzipRoundTripsToTheUncompressedBlob() {
        val pose = ContributionPose(sampleRate = 12f, slots = listOf(List(51) { 0.25f }, null, null))
        val gzipped = unwrap(pose.gzippedTKP1)
        assertEquals(listOf(0x1f.toByte(), 0x8b.toByte()), gzipped.take(2))
        assertArrayEquals(pose.tkp1, gunzip(gzipped))
    }

    /**
     * `POSE_FORMAT.md` §11.3: five frames at 24 Hz are two canonical frames; a 10 Hz grid passes through unchanged,
     * as the farm's ingest does.
     */
    @Test
    fun canonicalFrameCountMatchesTheFarmsResampling() {
        fun count(rate: Float, slots: Int): Int =
            ContributionPose(sampleRate = rate, slots = List(slots) { null }).canonicalFrameCount
        assertEquals(2, count(rate = 24f, slots = 5))
        assertEquals(37, count(rate = 10f, slots = 37))
        assertEquals(101, count(rate = 30f, slots = 301))
    }

    /**
     * Frames land on the grid by their timestamps, anchored at the video's start and running to its end; a frame with
     * nothing over the confidence floor is written as a gap, and so is a slot no frame reached.
     */
    @Test
    fun laysFramesOnAGridAtTheirOwnRate() {
        val frames = listOf(
            frame(index = 0, time = 0.2, confidence = 0.9f),
            frame(index = 1, time = 0.3, confidence = 0.1f),
            frame(index = 2, time = 0.5, confidence = 0.8f),
            frame(index = 3, time = 0.6, confidence = 0.8f),
        )
        val pose = unwrap(ContributionPose.frames(frames, duration = 1.0))

        assertEquals(10f, pose.sampleRate)
        assertEquals(11, pose.slots.size)
        assertEquals(
            listOf(false, false, true, false, false, true, true, false, false, false, false),
            pose.slots.map { it != null },
        )
        assertEquals(listOf(0.5f, 0.4f, 0.9f), pose.slots[2]?.take(3))
    }

    @Test
    fun needsTwoFramesToReadARate() {
        assertNull(ContributionPose.frames(listOf(frame(index = 0, time = 0.0, confidence = 1f)), duration = 3.0))
    }

    @Test
    fun windowsMapToCanonicalFramesInsideTheSequence() {
        val pose = ContributionPose(sampleRate = 10f, slots = List(51) { null })
        assertEquals(12, pose.canonicalFrames(TrickWindow(startTime = 1.23, endTime = 2.71)).start)
        assertEquals(28, pose.canonicalFrames(TrickWindow(startTime = 1.23, endTime = 2.71)).end)
        // A window whose trailing buffer runs past the video ends at the last frame.
        assertEquals(51, pose.canonicalFrames(TrickWindow(startTime = 4.0, endTime = 8.0)).end)
    }

    @Test
    fun gapFractionCountsOnlySlotsInsideTheWindows() {
        val pose = ContributionPose(
            sampleRate = 10f,
            slots = listOf(null, null, emptyList(), emptyList(), null, emptyList(), null, null),
        )
        assertEquals(0.25, pose.gapFraction(listOf(TrickWindow(startTime = 0.2, endTime = 0.5))), 0.0)
        assertEquals(1.0, pose.gapFraction(listOf(TrickWindow(startTime = 5.0, endTime = 6.0))), 0.0)
    }

    @Test
    fun videoIDIsTheHashOfThePrefixedLocalIdentifier() {
        assertEquals(
            "ad789354310f9efc8555c51106ebb628ee997a15d64447e64679b2f781d7f4f2",
            VideoIdentity.videoID("ABC-123/L0/001"),
        )
    }

    // Android additions: the blob reads back as written.

    /** What the blob writes reads back slot for slot, gaps included. */
    @Test
    fun theBlobReadsBackAsWritten() {
        val pose = ContributionPose(sampleRate = 29.97f, slots = listOf(List(51) { it / 100f }, null, List(51) { -1f }))
        assertEquals(pose, ContributionPose.tkp1(pose.tkp1))
        assertEquals(pose, ContributionPose.gzippedTKP1(unwrap(pose.gzippedTKP1)))
        assertNull(ContributionPose.tkp1(pose.tkp1.copyOf(pose.tkp1.size - 1)))
        assertNull(ContributionPose.gzippedTKP1(unwrap(pose.gzippedTKP1).copyOf(20)))
    }

    private fun frame(index: Int, time: TimeInterval, confidence: Float): PoseFrameResult = PoseFrameResult(
        frameIndex = index,
        timestamp = time,
        keypoints = PoseKeypoint.names.map { PoseKeypoint(name = it, y = 0.4f, x = 0.5f, confidence = confidence) },
    )

    private fun gunzip(data: ByteArray): ByteArray = GZIPInputStream(ByteArrayInputStream(data)).use { it.readBytes() }
}
