package com.hoiekim.turnip.profile

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.hoiekim.turnip.cliplist.ClipListItem
import com.hoiekim.turnip.cliplist.ClipListViewModel
import com.hoiekim.turnip.foundation.TimeInterval
import com.hoiekim.turnip.foundation.uuidString
import com.hoiekim.turnip.pose.PoseFixture
import com.hoiekim.turnip.pose.PoseFrameResult
import com.hoiekim.turnip.pose.TestVideoWriter
import com.hoiekim.turnip.settings.TurnipSettings
import com.hoiekim.turnip.trickdetection.NormalizedRect
import com.hoiekim.turnip.trickdetection.TrickWindow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

/**
 * The one test of `TurnipTests/ClipLibraryTests.swift` that needs a real video: it writes one and has the save read
 * its length. The rest of the file's tests are the JVM `ClipLibraryTests`.
 */
@RunWith(AndroidJUnit4::class)
class ClipLibraryTests {
    private class PoseRecorder {
        private val lock = Any()
        private val storedDurations = mutableListOf<TimeInterval>()

        val durations: List<TimeInterval> get() = synchronized(lock) { storedDurations.toList() }

        fun store(frames: List<PoseFrameResult>, duration: TimeInterval): String? {
            synchronized(lock) { storedDurations.add(duration) }
            return if (frames.isEmpty()) null else "pose-${frames.size}"
        }
    }

    private fun frames(count: Int): List<PoseFrameResult> = PoseFixture.frames(hipXPositions = List(count) { 0.5f })

    /**
     * The grid runs to the file's own length, as analysis laid it, whatever the gallery reported: this model was told
     * 30 seconds, of a one-second video.
     */
    @Test
    fun testThePoseIsLaidOnTheVideosOwnDuration() = runBlocking(Dispatchers.Main) {
        val url = TestVideoWriter.writeTestVideo(frameCount = 30, width = 64, height = 36, fps = 30)
        try {
            val recorder = PoseRecorder()
            val model = ClipListViewModel(
                items = listOf(
                    ClipListItem(
                        window = TrickWindow(startTime = 0.2, endTime = 1.2),
                        cropRect = NormalizedRect(minX = 0f, maxX = 1f, minY = 0f, maxY = 1f),
                        isAutoDetected = true,
                    ),
                ),
                poseFrames = frames(12),
                asset = url.toURI(),
                assetIdentifier = "source-1",
                duration = 30.0,
                exportClip = { spec, _, directory, _ -> File(directory, "clip-${spec.window.startTime.toInt()}.mp4") },
                saveToPhotos = { file, _ -> "asset-${file.name}" },
                recordSaved = { emptyList() },
                storePose = { frames, duration -> recorder.store(frames, duration) },
                makeDirectory = {
                    File(System.getProperty("java.io.tmpdir"), "turnip-test-${UUID.randomUUID().uuidString}")
                },
                settingsProvider = { TurnipSettings() },
                announce = {},
                announceAfterScreenChange = {},
            )

            model.save()

            assertEquals(1.0, checkNotNull(recorder.durations.firstOrNull()), 0.05)
        } finally {
            url.delete()
        }
    }
}
