package com.hoiekim.turnip.contribution

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * `ContributionRegion` pins (`docs/CONTRIBUTION_DESIGN.md` §8): contributing isn't offered in the EU, the EEA or the
 * UK, nor with no country to read, which the farm refuses, and is offered elsewhere. The two refusals say different
 * things. iOS reads the App Store storefront; Android reads the device's region, so the storefront code here is the
 * device's country as alpha-3.
 */
class ContributionRegionTests {
    @Test
    fun everyEUEEAAndUKStorefrontIsUnavailable() {
        val codes = listOf(
            "AUT", "BEL", "BGR", "HRV", "CYP", "CZE", "DNK", "EST", "FIN", "FRA", "DEU", "GRC", "HUN", "IRL",
            "ITA", "LVA", "LTU", "LUX", "MLT", "NLD", "POL", "PRT", "ROU", "SVK", "SVN", "ESP", "SWE",
            "ISL", "LIE", "NOR", "GBR",
        )
        assertEquals(codes.toSet(), ContributionRegion.unavailableCountryCodes)
        for (code in codes) {
            assertFalse(code, ContributionRegion.isAvailable(storefrontCountryCode = code))
        }
    }

    @Test
    fun lowercaseCodesMatchToo() {
        assertFalse(ContributionRegion.isAvailable(storefrontCountryCode = "gbr"))
    }

    @Test
    fun otherStorefrontsAreAvailable() {
        for (code in listOf("USA", "CAN", "KOR", "JPN", "AUS", "CHE")) {
            assertTrue(code, ContributionRegion.isAvailable(storefrontCountryCode = code))
        }
    }

    /** Fails closed: the farm refuses a contribution with no `storefront_country`. */
    @Test
    fun noStorefrontIsUnavailable() {
        assertFalse(ContributionRegion.isAvailable(storefrontCountryCode = null))
        assertEquals(
            ContributionRegion.Availability.needsRegion,
            ContributionRegion.availability(storefrontCountryCode = null),
        )
    }

    @Test
    fun eachStorefrontGetsItsReason() {
        assertEquals(ContributionRegion.Availability.available, ContributionRegion.availability("USA"))
        assertEquals(ContributionRegion.Availability.unavailableHere, ContributionRegion.availability("FRA"))
        assertEquals(ContributionRegion.Availability.unavailableHere, ContributionRegion.availability("gbr"))
    }

    /** A user with no country to read isn't told their country is closed to contributing. */
    @Test
    fun noStorefrontIsNotCalledACountryRefusal() {
        assertEquals(
            ContributionDisclosure.needsRegion,
            ContributionDisclosure.unavailable(ContributionRegion.Availability.needsRegion),
        )
        assertEquals(
            ContributionDisclosure.unavailableHere,
            ContributionDisclosure.unavailable(ContributionRegion.Availability.unavailableHere),
        )
        assertNotEquals(ContributionDisclosure.unavailableHere, ContributionDisclosure.needsRegion)
    }

    // Android additions: where the country comes from.

    private class FixedRegion(val sim: String?, val network: String?, val locale: String?) : DeviceRegion {
        override fun simCountryIso(): String? = sim

        override fun networkCountryIso(): String? = network

        override fun localeCountry(): String? = locale
    }

    /** The SIM's country first, then the network's, then the locale's, each as the farm's alpha-3. */
    @Test
    fun theCountryIsTheFirstOneTheDeviceKnows() = runBlocking {
        assertEquals("KOR", ContributionRegion.currentCountryCode(FixedRegion("kr", "us", "FR")))
        assertEquals("USA", ContributionRegion.currentCountryCode(FixedRegion("", "us", "FR")))
        assertEquals("FRA", ContributionRegion.currentCountryCode(FixedRegion(null, " ", "FR")))
        assertNull(ContributionRegion.currentCountryCode(FixedRegion(null, "", "")))
        assertEquals(
            ContributionRegion.Availability.unavailableHere,
            ContributionRegion.currentAvailability(FixedRegion("gb", null, "US")),
        )
        assertEquals(
            ContributionRegion.Availability.needsRegion,
            ContributionRegion.currentAvailability(FixedRegion(null, null, null)),
        )
    }

    @Test
    fun onlyATwoLetterRegionCodeConverts() {
        assertEquals("CHE", ContributionRegion.alpha3("ch"))
        assertNull(ContributionRegion.alpha3("USA"))
        assertNull(ContributionRegion.alpha3("1A"))
        assertNull(ContributionRegion.alpha3(""))
    }
}
