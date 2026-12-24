package com.hoiekim.turnip.contribution

import com.hoiekim.turnip.foundation.HttpRequest
import com.hoiekim.turnip.foundation.HttpResponse
import com.hoiekim.turnip.foundation.HttpTransport
import com.hoiekim.turnip.foundation.TimeInterval
import com.hoiekim.turnip.foundation.uuidString
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.net.URI
import java.security.MessageDigest
import java.util.Base64
import java.util.UUID
import kotlin.math.floor

/**
 * How a trick name was given (`BACKEND_DESIGN.md` §1.2.18): typed by hand, picked from the vocabulary's
 * suggestions, or kept from the trick model's pre-fill. Provenance for training, never who gave it.
 */
@Serializable
enum class LabelOrigin(val rawValue: String) {
    typed("typed"),
    vocabulary("vocabulary"),
    model("model"),
    ;

    companion object {
        fun fromRawValue(rawValue: String): LabelOrigin? = entries.firstOrNull { it.rawValue == rawValue }
    }
}

/** One trick name on a clip, with how it was given. A combo is several on one clip. */
@Serializable
data class ClipName(val name: String, val origin: LabelOrigin)

/**
 * A farm call that failed in a way the app reacts to by name, from the farm's error shape (`BACKEND_DESIGN.md`
 * §7.2). Transport failures stay `IOException`s. The message is iOS's `errorDescription`.
 */
sealed class FarmError(message: String) : Exception(message) {
    /** The session is gone or was never valid: discard it and sign in again. */
    data object Unauthenticated : FarmError("Your sign-in expired. Sign in again to contribute.")

    data object AccountBlocked : FarmError("This account can't contribute.")

    /** The video is already contributed under another source key; it stays local-only. */
    data object SourceAlreadyClaimed : FarmError("This video was already contributed from another install.")

    /** The uploaded pose hasn't been ingested yet. */
    data object BlobMissing : FarmError("The farm is still processing the pose. Try again in a minute.")

    /** The account hasn't agreed to the farm's current contribution disclosure: ask again. */
    data object ConsentRequired : FarmError("Agree to the contribution terms again to keep contributing.")

    /** Contribution is switched off in the request's country (`BACKEND_DESIGN.md` §7.2). */
    data object RegionUnavailable : FarmError(ContributionDisclosure.unavailableHere)

    /** Trick names the farm's vocabulary doesn't have (`BACKEND_DESIGN.md` §1.2.25). */
    data class UnknownLabel(val names: List<String>) :
        FarmError("Some trick names aren't in the shared vocabulary yet.")

    data class RateLimited(val retryAfter: TimeInterval?) : FarmError("Too many requests. Try again in a minute.")

    /**
     * The farm couldn't reach the identity provider to check a sign-in: iOS's `appleUnavailable`. Read from
     * `GOOGLE_UNAVAILABLE`, which the farm's `/api/auth/google` answers when Google's keys are out of reach, and
     * from `APPLE_UNAVAILABLE`, its Apple counterpart.
     */
    data object GoogleUnavailable : FarmError("Sign in with Google is unavailable. Try again later.")

    data class Rejected(val code: String, override val message: String) : FarmError(message)

    data class Http(val status: Int) : FarmError("The farm answered with an error ($status).")
}

/**
 * The turnip-farm REST API (`BACKEND_DESIGN.md` §7.3), as the calls the app makes. Holds no credentials: every
 * call that needs a session or a source key takes it as an argument.
 *
 * [storefrontCountry] is the ISO 3166-1 alpha-3 country the farm's region check reads, or null with none to read
 * (`CONTRIBUTION_DESIGN.md` §8): on Android the device's region ([ContributionRegion.currentCountryCode]). Sent
 * with the agreement and each source registration; the farm uses it and doesn't store it.
 */
class FarmClient(
    val baseURL: URI,
    val transport: HttpTransport,
    val storefrontCountry: suspend () -> String? = { null },
) {
    /**
     * `POST /api/auth/google`: the Sign in with Google ID token, whose `nonce` claim is the SHA-256 hex of
     * [nonce], exchanged for a farm session — the Android counterpart of iOS's `POST /api/auth/apple`, which sends
     * the Apple identity token, the authorization code and the raw nonce.
     *
     * The farm verifies the token against Google's keys, checks that its audience is the app's server client ID
     * (the farm's `GOOGLE_CLIENT_ID`) and that its `nonce` claim is `sha256_hex(nonce)` — as `/api/auth/apple`
     * checks Apple's — and answers with the same `{"session_token", "expires_at"}` (turnip-farm
     * `BACKEND_DESIGN.md` §7.3). A farm with no `GOOGLE_CLIENT_ID` answers `404`. Everything after it (the Bearer
     * session, sign-out, account deletion) is unchanged.
     */
    suspend fun signIn(idToken: String, nonce: String): SessionGrant {
        val body = buildJsonObject {
            put("id_token", idToken)
            put("nonce", nonce)
        }
        return decode(SessionGrant.serializer(), send("POST", "api/auth/google", body = body))
    }

    suspend fun signOut(session: String) {
        send("POST", "api/auth/signout", session = session)
    }

    /**
     * `POST /api/consent`: the farm's record of the agreement the sheet's Confirm gave, sent before anything is
     * uploaded. Only a user who confirmed they are 16 or older gets this far.
     */
    suspend fun recordConsent(disclosureVersion: Int, session: String) {
        val country = storefrontCountry()
        val body = buildJsonObject {
            put("disclosure_version", disclosureVersion)
            put("age_confirmed", true)
            // Left out when there is no country to read.
            if (country != null) put("storefront_country", country)
        }
        send("POST", "api/consent", body = body, session = session)
    }

    /**
     * `DELETE /api/account`: the account and every contribution linked to it (`BACKEND_DESIGN.md` §7.3).
     * `contributions=delete` gets a farm that still offers keeping them to do what a newer farm does regardless.
     */
    suspend fun deleteAccount(session: String) {
        send("DELETE", "api/account", query = listOf("contributions" to "delete"), session = session)
    }

    suspend fun registerSource(registration: SourceRegistrationRequest, session: String): SourceRegistration {
        val body = registration.copy(storefrontCountry = storefrontCountry())
        val response = send("POST", "api/sources", body = body.json(), session = session)
        return decode(SourceRegistration.serializer(), response)
    }

    /**
     * PUTs the gzipped TKP1 blob to the presigned staging URL. `Content-MD5` is the transport-integrity layer: R2
     * refuses bytes that don't match it. Of the two checksum headers the farm allows, it is the one that needs no
     * signing: the URL signs only `host`, and an S3-compatible store may refuse an `x-amz-*` header its signature
     * doesn't cover.
     */
    suspend fun uploadPose(blob: ByteArray, url: URI) {
        val md5 = Base64.getEncoder().encodeToString(MessageDigest.getInstance("MD5").digest(blob))
        val request = HttpRequest(
            method = "PUT",
            url = url,
            headers = mapOf("Content-Type" to "application/gzip", "Content-MD5" to md5),
            body = blob,
        )
        val status = transport.send(request).statusCode
        if (status !in 200 until 300) throw FarmError.Http(status)
    }

    suspend fun submitClips(clips: List<ClipSubmission>, session: String): List<SubmittedClip> {
        val body = buildJsonObject { put("clips", JsonArray(clips.map { it.json() })) }
        return decode(ClipsResponse.serializer(), send("POST", "api/clips", body = body, session = session)).clips
    }

    /**
     * `POST /api/labels/candidates`: names the vocabulary lacks, suggested on their own, with no clip or pose
     * (`BACKEND_DESIGN.md` §1.2.25). The farm skips names it already knows.
     */
    suspend fun suggestLabels(names: List<String>, session: String) {
        val body = buildJsonObject { put("names", JsonArray(names.map { JsonPrimitive(it) })) }
        send("POST", "api/labels/candidates", body = body, session = session)
    }

    /**
     * `POST /api/labels/synonyms`: pairs of names the user marked as one trick, as suggestions for the
     * vocabulary, with no clip or pose (`BACKEND_DESIGN.md` §1.2.29). The farm skips pairs its vocabulary already
     * has as one trick.
     */
    suspend fun suggestSynonyms(pairs: List<TrickSynonym>, session: String) {
        val synonyms = pairs.map { farmJson.encodeToJsonElement(TrickSynonym.serializer(), it) }
        val body = buildJsonObject { put("synonyms", JsonArray(synonyms)) }
        send("POST", "api/labels/synonyms", body = body, session = session)
    }

    suspend fun source(id: String, key: String, session: String): RemoteSource =
        decode(RemoteSource.serializer(), send("GET", "api/sources/$id", session = session, sourceKey = key))

    suspend fun deleteSource(id: String, key: String, session: String) {
        send("DELETE", "api/sources/$id", session = session, sourceKey = key)
    }

    /** The public vocabulary: no session goes with it, so the fetch is tied to no account. */
    suspend fun currentTaxonomy(): TrickVocabulary =
        decode(TrickVocabulary.serializer(), send("GET", "api/taxonomy/current"))

    private suspend fun send(
        method: String,
        path: String,
        query: List<Pair<String, String>> = emptyList(),
        body: JsonElement? = null,
        session: String? = null,
        sourceKey: String? = null,
    ): ByteArray {
        val headers = linkedMapOf("Accept" to "application/json")
        if (body != null) headers["Content-Type"] = "application/json"
        if (session != null) headers["Authorization"] = "Bearer $session"
        if (sourceKey != null) headers["Source-Key"] = sourceKey
        val request = HttpRequest(
            method = method,
            url = url(path, query),
            headers = headers,
            body = body?.toString()?.toByteArray(Charsets.UTF_8),
        )
        val response = transport.send(request)
        if (response.statusCode !in 200 until 300) throw error(response, response.body)
        return response.body
    }

    /** `baseURL.appendingPathComponent(path)` with the query items appended. */
    private fun url(path: String, query: List<Pair<String, String>>): URI {
        val base = baseURL.toString().trimEnd('/')
        val items = query.joinToString("&") { (name, value) -> "$name=$value" }
        return URI(if (items.isEmpty()) "$base/$path" else "$base/$path?$items")
    }

    private fun <Value> decode(serializer: KSerializer<Value>, data: ByteArray): Value =
        farmJson.decodeFromString(serializer, data.toString(Charsets.UTF_8))

    companion object {
        /**
         * The device's own HTTP stack. Nothing the farm answers is cached or kept in cookies on disk: the app
         * installs neither an HTTP response cache nor a cookie handler (iOS uses an ephemeral session for this).
         */
        fun live(baseURL: URI): FarmClient = FarmClient(
            baseURL = baseURL,
            transport = HttpTransport.default,
            storefrontCountry = { ContributionRegion.currentCountryCode() },
        )

        /**
         * The farm's `{"error": {"code", "message"}}` shape mapped to the cases the app handles by name; anything
         * else keeps its code and message.
         */
        fun error(response: HttpResponse, body: ByteArray): FarmError {
            val envelope = try {
                farmJson.decodeFromString(ErrorEnvelope.serializer(), body.toString(Charsets.UTF_8))
            } catch (_: Exception) {
                null
            }
            val error = envelope?.error ?: return if (response.statusCode == 401) {
                FarmError.Unauthenticated
            } else {
                FarmError.Http(response.statusCode)
            }
            errorsByCode[error.code]?.let { return it }
            return when (error.code) {
                "RATE_LIMITED" -> FarmError.RateLimited(retryAfter(response.header("Retry-After")))
                "UNKNOWN_LABEL" -> FarmError.UnknownLabel(error.details?.names ?: emptyList())
                else -> FarmError.Rejected(error.code, error.message ?: error.code)
            }
        }

        val retryAfterRange: ClosedFloatingPointRange<TimeInterval> = 1.0..3600.0

        /**
         * Parses a server `Retry-After` delay in seconds and clamps it to [retryAfterRange]. Non-finite,
         * non-positive, or unparseable headers return null so callers use their own backoff.
         */
        fun retryAfter(header: String?): TimeInterval? {
            val raw = header?.trim { it == '\t' || Character.getType(it) == Character.SPACE_SEPARATOR.toInt() }
                ?: return null
            // Swift's `TimeInterval(String)` reads a decimal number; Java also takes "NaN", "Infinity" and a
            // trailing type suffix, none of which Swift would.
            if (!decimalNumber.matches(raw)) return null
            val seconds = raw.toDoubleOrNull() ?: return null
            if (!seconds.isFinite() || seconds <= 0) return null
            return seconds.coerceIn(retryAfterRange)
        }

        private val decimalNumber = Regex("""[+-]?(\d+\.?\d*|\.\d+)([eE][+-]?\d+)?""")

        /** The codes whose case carries nothing from the response. */
        private val errorsByCode: Map<String, FarmError> = mapOf(
            "UNAUTHENTICATED" to FarmError.Unauthenticated,
            "ACCOUNT_BLOCKED" to FarmError.AccountBlocked,
            "SOURCE_ALREADY_CLAIMED" to FarmError.SourceAlreadyClaimed,
            "BLOB_MISSING" to FarmError.BlobMissing,
            "CONSENT_REQUIRED" to FarmError.ConsentRequired,
            "REGION_UNAVAILABLE" to FarmError.RegionUnavailable,
            "GOOGLE_UNAVAILABLE" to FarmError.GoogleUnavailable,
            "APPLE_UNAVAILABLE" to FarmError.GoogleUnavailable,
        )
    }
}

/**
 * How the farm's JSON is read and written: unknown keys ignored and a missing optional read as null, as
 * `JSONDecoder` does with `Decodable`; request bodies are built field by field with the farm's keys.
 */
internal val farmJson: Json = Json {
    ignoreUnknownKeys = true
    explicitNulls = false
}

/**
 * A JSON number as Foundation's `JSONEncoder` writes a `Double`: an integral value without a fraction ("10", not
 * Kotlin's "10.0"), anything else in its shortest round-tripping form.
 */
internal fun jsonNumber(value: Double): JsonPrimitive =
    if (value.isFinite() && value == floor(value) && kotlin.math.abs(value) < 1e15) {
        JsonPrimitive(value.toLong())
    } else {
        JsonPrimitive(value)
    }

@Serializable
private class ErrorEnvelope(val error: Body) {
    @Serializable
    class Body(val code: String, val message: String? = null, val details: Details? = null)

    /** The one detail the app reads: the names an `UNKNOWN_LABEL` refused. */
    @Serializable
    class Details(val names: List<String>? = null)
}

@Serializable
data class SessionGrant(@SerialName("session_token") val sessionToken: String)

/** `POST /api/sources`. */
data class SourceRegistrationRequest(
    val videoID: String,
    val sourceKey: String,
    /** Canonical 10 Hz frames (`POSE_FORMAT.md` §6), the space clip windows are validated in. */
    val frameCount: Int,
    /** The as-sent analysis rate, which the blob's header also carries. */
    val sampleRate: Double,
    /** Filled in by [FarmClient.registerSource] as it sends; left out of the body when null. */
    val storefrontCountry: String? = null,
    val poseEngine: String = com.hoiekim.turnip.pose.PoseEngineLoader.activeEngineIdentifier,
) {
    val keypointFormat: String = "tkp1"

    internal fun json(): JsonObject = buildJsonObject {
        put("video_id", videoID)
        put("source_key", sourceKey)
        put("frame_count", frameCount)
        put("sample_rate", jsonNumber(sampleRate))
        put("keypoint_format", keypointFormat)
        put("pose_engine", poseEngine)
        if (storefrontCountry != null) put("storefront_country", storefrontCountry)
    }
}

@Serializable
data class SourceRegistration(
    @SerialName("source_id") val sourceID: String,
    @Serializable(with = URISerializer::class) @SerialName("upload_url") val uploadURL: URI,
    /** The canonical blob is already stored: skip the PUT. */
    @SerialName("blob_present") val blobPresent: Boolean,
)

/**
 * One clip in a `POST /api/clips` batch. A heuristic or hand-made clip has no proposing model, so its provenance is
 * the farm's defaults: no model version, no suggested names, not withheld. The farm refuses a name with
 * `origin: model` on a clip without a model version.
 */
data class ClipSubmission(
    val clipID: UUID,
    val sourceID: String,
    val sourceKey: String,
    val startFrame: Int,
    val endFrame: Int,
    val autoDetected: Boolean,
    val proposalModelVersion: String? = null,
    val suggestedNames: List<String> = emptyList(),
    val suggestionsWithheld: Boolean = false,
    val labels: List<ClipName>,
) {
    /** Every key written, `proposal_model_version` as an explicit null when there is none. */
    internal fun json(): JsonObject = buildJsonObject {
        // The farm reads clip ids as lowercase UUIDs; Foundation prints them uppercase.
        put("clip_id", clipID.uuidString.lowercase())
        put("source_id", sourceID)
        put("source_key", sourceKey)
        put("start_frame", startFrame)
        put("end_frame", endFrame)
        put("auto_detected", autoDetected)
        put("proposal_model_version", proposalModelVersion)
        put("suggested_names", JsonArray(suggestedNames.map { JsonPrimitive(it) }))
        put("suggestions_withheld", suggestionsWithheld)
        put("labels", JsonArray(labels.map { farmJson.encodeToJsonElement(ClipName.serializer(), it) }))
    }
}

@Serializable
private class ClipsResponse(val clips: List<SubmittedClip>)

@Serializable
data class SubmittedClip(@SerialName("clip_id") val clipID: String, val labels: List<ClipName>)

/** `GET /api/sources/:id`: what the farm holds for a source this app has the key to. */
@Serializable
data class RemoteSource(val source: RemoteSourceRecord, val clips: List<RemoteClip>)

@Serializable
data class RemoteSourceRecord(
    val id: String,
    @SerialName("frame_count") val frameCount: Int,
    /** The ingested blob's digest; null until the farm has processed the upload. */
    val sha256: String? = null,
)

@Serializable
data class RemoteClip(
    val id: String,
    @SerialName("start_frame") val startFrame: Int,
    @SerialName("end_frame") val endFrame: Int,
    val labels: List<ClipName>,
)

/** A URL as its string, as `Codable` reads a `URL`. */
internal object URISerializer : KSerializer<URI> {
    override val descriptor: SerialDescriptor =
        PrimitiveSerialDescriptor("com.hoiekim.turnip.contribution.URI", PrimitiveKind.STRING)

    override fun serialize(encoder: Encoder, value: URI) = encoder.encodeString(value.toString())

    override fun deserialize(decoder: Decoder): URI = URI(decoder.decodeString())
}
