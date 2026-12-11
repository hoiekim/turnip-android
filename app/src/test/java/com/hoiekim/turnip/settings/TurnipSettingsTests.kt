package com.hoiekim.turnip.settings

import com.hoiekim.turnip.pose.VideoFrameSampler
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Pure [TurnipSettings] value tests: defaulting and granularity clamping, independent of the key-value store.
 * [TurnipSettingsStoreTests] covers the persistence round trip on top of this.
 */
class TurnipSettingsTests {
    @Test
    fun testDefaultInitializerValuesMatchTheAppsRealTimeNoAlbumTenPerSecondDefaults() {
        val settings = TurnipSettings()

        assertEquals(AnalysisMode.realTime, settings.analysisMode)
        assertFalse(settings.autoAddToAlbum)
        assertEquals(TurnipSettings.defaultAlbumName, settings.albumName)
        assertEquals(10, settings.analysisGranularity)
    }

    @Test
    fun testDefaultGranularityMatchesTheSamplersOwnDefault() {
        // The two must never drift apart: this is what makes "no setting saved yet" behave identically to "the
        // analysis granularity setting doesn't exist."
        assertEquals(VideoFrameSampler.targetSamplesPerSecond, TurnipSettings.defaultGranularity)
    }

    // Granularity clamping (1...30)

    @Test
    fun testGranularityWithinRangePassesThroughUnchanged() {
        assertEquals(1, TurnipSettings(analysisGranularity = 1).analysisGranularity)
        assertEquals(30, TurnipSettings(analysisGranularity = 30).analysisGranularity)
        assertEquals(17, TurnipSettings(analysisGranularity = 17).analysisGranularity)
    }

    @Test
    fun testGranularityBelowOneClampsToOne() {
        assertEquals(1, TurnipSettings(analysisGranularity = 0).analysisGranularity)
        assertEquals(1, TurnipSettings(analysisGranularity = -5).analysisGranularity)
    }

    @Test
    fun testGranularityAboveThirtyClampsToThirty() {
        assertEquals(30, TurnipSettings(analysisGranularity = 31).analysisGranularity)
        assertEquals(30, TurnipSettings(analysisGranularity = 1000).analysisGranularity)
    }

    @Test
    fun testClampedGranularityIsThePureFunctionBothEntryPointsShareOut() {
        assertEquals(1, TurnipSettings.clampedGranularity(0))
        assertEquals(30, TurnipSettings.clampedGranularity(30))
        assertEquals(30, TurnipSettings.clampedGranularity(31))
        assertEquals(10, TurnipSettings.clampedGranularity(10))
    }

    // Album destination

    @Test
    fun testAlbumDestinationIsNilWhenAutoAddIsOff() {
        val settings = TurnipSettings(autoAddToAlbum = false, albumName = "Tricks")
        assertNull(settings.albumDestination)
    }

    @Test
    fun testAlbumDestinationIsTheTrimmedNameWhenAutoAddIsOn() {
        val settings = TurnipSettings(autoAddToAlbum = true, albumName = "  Tricks  ")
        assertEquals("Tricks", settings.albumDestination)
    }

    @Test
    fun testAlbumDestinationIsNilWhenAutoAddIsOnButTheNameIsBlank() {
        val settings = TurnipSettings(autoAddToAlbum = true, albumName = "   ")
        assertNull(settings.albumDestination)
    }
}
