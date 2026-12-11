package com.hoiekim.turnip.contribution

import com.hoiekim.turnip.foundation.InMemoryKeyValueStore
import com.hoiekim.turnip.foundation.KeyValueStore
import com.hoiekim.turnip.settings.TurnipSettingsStore
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * `ContributionInvitation.offerOnce` (`docs/CONTRIBUTION_DESIGN.md` §3.3): contributing is offered once, only where
 * it is offered at all, and never to someone who has already moved the switch. Each test runs over its own key-value
 * store.
 */
class ContributionInvitationTests {
    private lateinit var defaults: KeyValueStore

    @Before
    fun setUp() {
        defaults = InMemoryKeyValueStore()
    }

    private suspend fun offer(
        settings: TurnipSettingsStore,
        availability: ContributionRegion.Availability = ContributionRegion.Availability.available,
    ): Boolean = ContributionInvitation.offerOnce(settings = settings, availability = { availability })

    @Test
    fun contributingIsOfferedOnce() = runBlocking {
        val settings = TurnipSettingsStore(defaults = defaults)

        val first = offer(settings)
        val second = offer(settings)

        assertTrue(first)
        assertFalse(second)
        assertTrue(settings.hasBeenOfferedContributing)
    }

    /** The offer survives a relaunch: a new store over the same defaults doesn't offer it again. */
    @Test
    fun theOfferIsRememberedAcrossLaunches() = runBlocking {
        val first = offer(TurnipSettingsStore(defaults = defaults))
        val relaunched = offer(TurnipSettingsStore(defaults = defaults))

        assertTrue(first)
        assertFalse(relaunched)
    }

    /** Where contributing isn't offered, nothing is, and the offer is kept for a country where it is. */
    @Test
    fun nothingIsOfferedWhereContributingIsNot() = runBlocking {
        val settings = TurnipSettingsStore(defaults = defaults)

        val unavailableHere = offer(settings, availability = ContributionRegion.Availability.unavailableHere)
        val needsRegion = offer(settings, availability = ContributionRegion.Availability.needsRegion)

        assertFalse(unavailableHere)
        assertFalse(needsRegion)
        assertFalse(settings.hasBeenOfferedContributing)
        val available = offer(settings)
        assertTrue(available)
    }

    /**
     * Someone who turned Contribute named clips on in Settings has found it, even after turning it off again, so no
     * save offers it.
     */
    @Test
    fun movingTheSwitchCountsAsTheOffer() = runBlocking {
        val settings = TurnipSettingsStore(defaults = defaults)
        settings.contributesClips = true
        settings.contributesClips = false

        val offered = offer(settings)

        assertFalse(offered)
    }

    /**
     * Setting the switch to what it already is, as Settings does to an off switch where contributing isn't offered,
     * isn't a change, so the offer stays.
     */
    @Test
    fun settingTheSwitchToItsOwnValueKeepsTheOffer() = runBlocking {
        val settings = TurnipSettingsStore(defaults = defaults)
        settings.contributesClips = false

        val offered = offer(settings)

        assertTrue(offered)
    }
}
