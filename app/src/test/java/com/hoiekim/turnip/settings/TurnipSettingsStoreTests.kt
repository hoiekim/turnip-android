package com.hoiekim.turnip.settings

import com.hoiekim.turnip.foundation.InMemoryKeyValueStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * [TurnipSettingsStore]'s persistence round trip, each test against its own isolated store (iOS's per-test
 * `UserDefaults` suite) so tests never share state with each other or with the app's real standard store.
 */
class TurnipSettingsStoreTests {
    private lateinit var defaults: InMemoryKeyValueStore

    @Before
    fun setUp() {
        defaults = InMemoryKeyValueStore()
    }

    @Test
    fun testAFreshSuiteLoadsEveryDefault() {
        val store = TurnipSettingsStore(defaults)

        assertEquals(AnalysisMode.realTime, store.analysisMode)
        assertFalse(store.autoAddToAlbum)
        assertEquals(TurnipSettings.defaultAlbumName, store.albumName)
        assertEquals(10, store.analysisGranularity)
        assertFalse(store.contributesClips)
        assertFalse(store.current.contributesClips)
        assertTrue(store.learnsFromClips)
        assertTrue(store.current.learnsFromClips)
        assertFalse(store.hasBeenOfferedContributing)
    }

    @Test
    fun testEachPropertyRoundTripsThroughANewStoreOverTheSameSuite() {
        val first = TurnipSettingsStore(defaults)
        first.analysisMode = AnalysisMode.offline
        first.autoAddToAlbum = true
        first.albumName = "Tricking Sessions"
        first.setAnalysisGranularity(24)
        first.contributesClips = true
        first.learnsFromClips = false

        val second = TurnipSettingsStore(defaults)

        assertEquals(AnalysisMode.offline, second.analysisMode)
        assertTrue(second.autoAddToAlbum)
        assertEquals("Tricking Sessions", second.albumName)
        assertEquals(24, second.analysisGranularity)
        assertTrue(second.contributesClips)
        assertTrue(second.current.contributesClips)
        assertFalse(second.learnsFromClips)
        assertFalse(second.current.learnsFromClips)
    }

    @Test
    fun testSetAnalysisGranularityClampsBeforePersisting() {
        val store = TurnipSettingsStore(defaults)

        store.setAnalysisGranularity(99)
        assertEquals(30, store.analysisGranularity)
        assertEquals(30, defaults.getInt("settings.analysisGranularity"))

        store.setAnalysisGranularity(-3)
        assertEquals(1, store.analysisGranularity)
        assertEquals(1, defaults.getInt("settings.analysisGranularity"))
    }

    /**
     * A store reads an out-of-range value already sitting in the store defensively too, not only values it wrote
     * itself — covers a value from a future looser range, or a corrupt write, surviving into a build that enforces
     * 1...30.
     */
    @Test
    fun testAnOutOfRangeStoredGranularityIsClampedOnLoad() {
        defaults.putInt("settings.analysisGranularity", 500)

        val store = TurnipSettingsStore(defaults)

        assertEquals(30, store.analysisGranularity)
    }

    @Test
    fun testCurrentSnapshotsTheStoresPublishedProperties() {
        val store = TurnipSettingsStore(defaults)
        store.analysisMode = AnalysisMode.offline
        store.autoAddToAlbum = true
        store.albumName = "Clips"
        store.setAnalysisGranularity(5)

        val snapshot = store.current

        assertEquals(
            TurnipSettings(
                analysisMode = AnalysisMode.offline,
                autoAddToAlbum = true,
                albumName = "Clips",
                analysisGranularity = 5,
            ),
            snapshot,
        )
    }
}
