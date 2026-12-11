package com.hoiekim.turnip.contribution

import com.hoiekim.turnip.BuildConfig
import java.net.URI
import java.net.URISyntaxException

/**
 * Where the app's turnip-farm lives: the `TURNIP_FARM_ENDPOINT` build config field (iOS's Info.plist key of the
 * same name), the https base URL every contribution call and the vocabulary fetch resolve against
 * (`docs/CONTRIBUTION_DESIGN.md` §5). Kept apart from the model update endpoint so pointing contribution at a
 * farm doesn't also switch on the model poll, which waits on a promoted model.
 *
 * A blank or non-https value leaves [endpoint] null: every farm feature then stays hidden and the app makes no
 * farm call at all.
 */
object FarmConfiguration {
    const val buildConfigField = "TURNIP_FARM_ENDPOINT"

    val endpoint: URI?
        get() = parseEndpoint(BuildConfig.TURNIP_FARM_ENDPOINT)

    fun parseEndpoint(rawValue: String?): URI? {
        val raw = rawValue?.trim()
        if (raw.isNullOrEmpty()) return null
        val url = try {
            URI(raw)
        } catch (_: URISyntaxException) {
            return null
        }
        if (url.scheme?.lowercase() != "https" || url.host.isNullOrEmpty()) return null
        return url
    }
}
