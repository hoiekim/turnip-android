package com.hoiekim.turnip.home

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

/**
 * The tile's TalkBack label is the accessibility contract for the Home grid — a wording regression here is
 * silent (nothing crashes, TalkBack just announces the wrong thing), so the label builder gets the same assertion
 * treatment as any other behavior. Date formatting is locale-dependent, so date-bearing cases assert structure
 * rather than exact wording.
 */
class VideoTileAccessibilityTests {
    @Test
    fun labelWithoutDate() {
        assertEquals(
            "Video, 12 seconds",
            VideoTileView.accessibilityLabel(spokenDuration = "12 seconds", creationDate = null, isResolving = false),
        )
    }

    @Test
    fun labelAppendsLoadingWhileResolving() {
        assertEquals(
            "Video, 12 seconds, loading",
            VideoTileView.accessibilityLabel(spokenDuration = "12 seconds", creationDate = null, isResolving = true),
        )
    }

    @Test
    fun labelIncludesCreationDate() {
        val date = Instant.ofEpochSecond(1_725_000_000)
        val label = VideoTileView.accessibilityLabel(
            spokenDuration = "12 seconds",
            creationDate = date,
            isResolving = false,
        )
        assertTrue(label.startsWith("Video, 12 seconds, "))
        // The date must add something beyond the no-date label — an empty or dropped date would silently produce
        // the no-date wording.
        assertNotEquals("Video, 12 seconds", label)
        assertFalse(label.contains("loading"))
    }

    @Test
    fun labelWithDateAndResolving() {
        val date = Instant.ofEpochSecond(1_725_000_000)
        val label = VideoTileView.accessibilityLabel(
            spokenDuration = "1 minute, 5 seconds",
            creationDate = date,
            isResolving = true,
        )
        assertTrue(label.startsWith("Video, 1 minute, 5 seconds, "))
        assertTrue(label.endsWith(", loading"))
    }
}
