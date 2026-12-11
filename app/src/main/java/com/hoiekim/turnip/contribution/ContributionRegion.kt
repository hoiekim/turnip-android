package com.hoiekim.turnip.contribution

import android.telephony.TelephonyManager
import com.hoiekim.turnip.foundation.AppEnvironment
import com.hoiekim.turnip.settings.TurnipSettingsStore
import java.util.IllformedLocaleException
import java.util.Locale
import java.util.MissingResourceException

/**
 * Where contributing is offered (`docs/CONTRIBUTION_DESIGN.md` §8): not in the EU, the EEA or the UK, where the
 * maintainer has switched contribution off for now. The farm refuses consent and uploads from those countries
 * too, by the `storefront_country` the app sends, as a backstop (`BACKEND_DESIGN.md` §8.1).
 *
 * iOS reads the App Store storefront, the country of the Apple account. Android has no store country an app can
 * read, so the country is the device's region ([DeviceRegion]): the SIM's country, else the mobile network's,
 * else the locale's, sent as the same ISO 3166-1 alpha-3 code the farm's check reads. With no country to read,
 * contributing isn't offered either: the farm refuses a contribution that carries no `storefront_country`
 * (`403 REGION_UNAVAILABLE`), so offering it would only queue clips the farm turns away.
 */
object ContributionRegion {
    /**
     * Whether contributing is offered, and if not, why: the two reasons read differently, since a device with no
     * region set isn't in a country contributing is closed to.
     */
    enum class Availability {
        available,

        /** An EU, EEA or UK country. */
        unavailableHere,

        /** No country to read: iOS's `needsAppStoreAccount`. */
        needsRegion,
    }

    /** ISO 3166-1 alpha-3 codes, as the farm reads `storefront_country`. */
    val unavailableCountryCodes: Set<String> = setOf(
        // The EU's 27 member states.
        "AUT", "BEL", "BGR", "HRV", "CYP", "CZE", "DNK", "EST", "FIN", "FRA", "DEU", "GRC", "HUN", "IRL",
        "ITA", "LVA", "LTU", "LUX", "MLT", "NLD", "POL", "PRT", "ROU", "SVK", "SVN", "ESP", "SWE",
        // The rest of the EEA.
        "ISL", "LIE", "NOR",
        // The UK.
        "GBR",
    )

    fun availability(storefrontCountryCode: String?): Availability {
        val code = storefrontCountryCode ?: return Availability.needsRegion
        return if (code.uppercase() in unavailableCountryCodes) Availability.unavailableHere else Availability.available
    }

    fun isAvailable(storefrontCountryCode: String?): Boolean =
        availability(storefrontCountryCode) == Availability.available

    suspend fun currentAvailability(region: DeviceRegion = DeviceRegion.system): Availability =
        availability(currentCountryCode(region))

    suspend fun isAvailableOnCurrentStorefront(region: DeviceRegion = DeviceRegion.system): Boolean =
        currentAvailability(region) == Availability.available

    /**
     * Turns Contribute named clips off where contributing isn't offered, which also cancels what the outbox still
     * holds. Run on every foreground, since the switch may have been turned on in another country. Main thread.
     */
    suspend fun turnOffContributingIfUnavailable(settings: TurnipSettingsStore) {
        if (!settings.contributesClips || isAvailableOnCurrentStorefront()) return
        settings.contributesClips = false
    }

    /**
     * The device's country as ISO 3166-1 alpha-3, or null with none to read: the counterpart of iOS's
     * `Storefront.current?.countryCode`, and what goes to the farm as `storefront_country`.
     */
    suspend fun currentCountryCode(region: DeviceRegion = DeviceRegion.system): String? =
        countryCode(region.simCountryIso(), region.networkCountryIso(), region.localeCountry())

    /** The first of the SIM's, the network's and the locale's ISO 3166-1 alpha-2 codes there is, as alpha-3. */
    fun countryCode(sim: String?, network: String?, locale: String?): String? =
        listOf(sim, network, locale).firstNotNullOfOrNull { candidate -> candidate?.trim()?.let(::alpha3) }

    /** An ISO 3166-1 alpha-2 code, in any case, as alpha-3; null for anything else. */
    fun alpha3(alpha2: String): String? {
        if (alpha2.length != 2 || !alpha2.all { it in 'a'..'z' || it in 'A'..'Z' }) return null
        return try {
            Locale.Builder().setRegion(alpha2.uppercase()).build().isO3Country.uppercase().takeIf { it.length == 3 }
        } catch (_: IllformedLocaleException) {
            null
        } catch (_: MissingResourceException) {
            null
        }
    }
}

/**
 * Where the device is, as ISO 3166-1 alpha-2 codes in any case, blank or null when unknown. [system] reads the
 * telephony service and the default locale; tests answer for it.
 */
interface DeviceRegion {
    fun simCountryIso(): String?

    fun networkCountryIso(): String?

    fun localeCountry(): String?

    companion object {
        val system: DeviceRegion = TelephonyDeviceRegion
    }
}

/** The SIM's and the network's countries from [TelephonyManager], and the default locale's. */
private object TelephonyDeviceRegion : DeviceRegion {
    private val telephony: TelephonyManager?
        get() = if (AppEnvironment.isInstalled) {
            AppEnvironment.appContext.getSystemService(TelephonyManager::class.java)
        } else {
            null
        }

    override fun simCountryIso(): String? = telephony?.simCountryIso

    override fun networkCountryIso(): String? = telephony?.networkCountryIso

    override fun localeCountry(): String? = Locale.getDefault().country
}
