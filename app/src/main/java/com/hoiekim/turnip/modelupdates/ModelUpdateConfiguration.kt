package com.hoiekim.turnip.modelupdates

import com.hoiekim.turnip.BuildConfig
import java.net.URI

/**
 * The single build-time config point for OTA updates.
 *
 * Reads `TURNIP_MODEL_UPDATE_ENDPOINT`, the `BuildConfig` field the iOS app keeps as an Info.plist key (the Gradle
 * property `turnip.modelUpdateEndpoint`): the https base URL of a turnip-farm deployment, e.g.
 * `https://models.turnip.example`. The service polls `<baseURL>/api/models/current` against it.
 *
 * The build sets it to the farm's https base URL, so [endpoint] is non-null and the update service polls on launch and
 * on every foreground; the farm answers 404 NO_MODEL until it promotes its first model. When the value is blank or not
 * https, [endpoint] is `null` and `checkForUpdates` becomes a no-op with zero network traffic. https is enforced here
 * *and* in the client: defense in depth for model bytes the app will load and run.
 */
object ModelUpdateConfiguration {
    /** The `BuildConfig` field the endpoint is read from, the iOS Info.plist key's name. */
    const val buildConfigKey = "TURNIP_MODEL_UPDATE_ENDPOINT"

    /** The configured endpoint, or `null` when the value is blank or not an https URL: OTA updates stay disabled. */
    val endpoint: URI? get() = parseEndpoint(BuildConfig.TURNIP_MODEL_UPDATE_ENDPOINT)

    /** The raw-value → URL rule, factored pure so tests can exercise the absent/blank/non-https cases. */
    fun parseEndpoint(rawValue: String?): URI? {
        val raw = rawValue?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val url = try {
            URI(raw)
        } catch (_: Exception) {
            return null
        }
        return if (url.scheme?.lowercase() == "https") url else null
    }
}
