package com.hoiekim.turnip.processing

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hoiekim.turnip.media.AVURLAsset
import com.hoiekim.turnip.pose.TestVideoWriter
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The two `VideoPoseArchiveTests` cases that need the device: where the archive lives, and a real file's
 * fingerprint. The rest run on the JVM, in the unit test source set's `VideoPoseArchiveTests`.
 */
@RunWith(AndroidJUnit4::class)
class VideoPoseArchiveDeviceTests {
    /**
     * It can always be scored again from the video, so it stays out of device backups. iOS marks its directory
     * excluded; Android has no per-directory flag outside the backup rules, and the archive instead lives in
     * `noBackupFilesDir` (`AppDirectories.applicationSupport`), which Auto Backup never copies.
     */
    @Test
    fun testTheArchiveIsLeftOutOfBackups() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = VideoPoseArchive.shared.directory

        assertNotNull(directory)
        assertTrue(
            "$directory is outside the no-backup directory",
            directory!!.canonicalPath.startsWith(context.noBackupFilesDir.canonicalPath),
        )
    }

    /** Read off a real file twice, the fingerprint is the same; off a file one frame longer, it doesn't match. */
    @Test
    fun testAFilesFingerprintIsStableAndKnowsItsLength() = runTest {
        val url = TestVideoWriter.writeTestVideo(frameCount = 30, width = 64, height = 48, fps = 30)
        val longer = TestVideoWriter.writeTestVideo(frameCount = 31, width = 64, height = 48, fps = 30)
        try {
            val first = VideoPoseArchive.Fingerprint.of(AVURLAsset(url))
            val second = VideoPoseArchive.Fingerprint.of(AVURLAsset(url))
            val other = VideoPoseArchive.Fingerprint.of(AVURLAsset(longer))
            val read = first ?: throw AssertionError("the file couldn't be fingerprinted")

            assertEquals(3, read.frameHashes.size)
            assertTrue(read.matches(second ?: throw AssertionError("the second read failed")))
            assertFalse(
                "a file a frame longer read as the same file",
                read.matches(other ?: throw AssertionError("the longer file couldn't be fingerprinted")),
            )
        } finally {
            url.delete()
            longer.delete()
        }
    }
}
