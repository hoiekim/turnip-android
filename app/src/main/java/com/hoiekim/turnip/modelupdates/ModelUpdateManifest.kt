package com.hoiekim.turnip.modelupdates

import com.hoiekim.turnip.foundation.*
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.net.URI

/**
 * The trick-model manifest turnip-farm serves at `<baseURL>/api/models/current` (`MODEL_CONTRACT.md` §1).
 *
 * Decodes only the fields the update acts on. The rest (`output_desc`, `vocabulary`, `name_metrics` and the others)
 * stays in [json], the document exactly as served, which the store keeps beside the artifact for whatever reads it
 * later. The farm's descriptor and metric fields are free-form JSONB, so a change in their shape can't stop a model
 * from arriving.
 *
 * `r2_key` is never decoded: it names the artifact's place in the farm's bucket, slashes and all, and the store names
 * its files after [version] instead.
 *
 * Decodes the farm's manifest on construction; anything that doesn't decode is [ModelUpdateError.InvalidManifest].
 */
class ModelUpdateManifest(
    /** The manifest exactly as the farm served it. */
    val json: ByteArray,
) {
    val version: ModelVersion

    /**
     * The presigned R2 GET the artifact downloads from. It expires 15 minutes after the farm served it, so the copy
     * kept in [json] is provenance, never something to fetch.
     */
    val url: URI

    /** Lowercase hex SHA-256 of the artifact's bytes, checked before anything is staged. */
    val sha256: String

    /** The artifact's length in bytes, checked with [sha256]; `null` when the farm has none. */
    val byteSize: Int?

    /** The oldest app version the model works with, as dotted numbers (`"0.2.0"`); `null` when it works with all. */
    val minClientVersion: String?

    /** Pose engines the model was validated on (`input_desc.pose_engine`); `null` on pre-migration manifests. */
    val poseEngines: List<String>?

    init {
        val fields = try {
            TurnipJson.decodeFromString(ManifestFields.serializer(), json.decodeToString(throwOnInvalidSequence = true))
        } catch (_: Exception) {
            throw ModelUpdateError.InvalidManifest
        }
        version = fields.version
        url = try {
            URI(fields.url)
        } catch (_: Exception) {
            throw ModelUpdateError.InvalidManifest
        }
        sha256 = fields.sha256
        byteSize = fields.byteSize
        minClientVersion = fields.minClientVersion
        poseEngines = parsePoseEngines(fields.inputDesc)
    }

    /**
     * Whether an app at [clientVersion] (its `versionName`, iOS's `CFBundleShortVersionString`) may take this model:
     * the manifest names no minimum, or the app is at least that minimum, compared as dotted numbers with missing
     * components counting as 0 (`"1.1"` is `"1.1.0"`). A version on either side that isn't dotted numbers can't be
     * compared, so the model is skipped.
     */
    fun admits(clientVersion: String?): Boolean {
        val minClientVersion = minClientVersion ?: return true
        val minimum = numericComponents(minClientVersion) ?: return false
        val client = clientVersion?.let(::numericComponents) ?: return false
        val width = maxOf(minimum.size, client.size)
        val padded = { parts: List<Long> -> parts + List(width - parts.size) { 0L } }
        val a = padded(client)
        val b = padded(minimum)
        // `!client.lexicographicallyPrecedes(minimum)`
        for (i in 0 until width) {
            if (a[i] != b[i]) return a[i] > b[i]
        }
        return true
    }

    /**
     * Whether this model was validated on [poseEngine] (`MODEL_CONTRACT.md` §1). When `input_desc.pose_engine` is
     * absent (pre-migration manifests), any engine is admitted.
     */
    fun admitsPoseEngine(poseEngine: String): Boolean {
        val allowed = poseEngines
        if (allowed.isNullOrEmpty()) return true
        return poseEngine in allowed
    }

    private companion object {
        /** Extracts `pose_engine` from `input_desc`, whether served as a JSON object or a JSONB string. */
        fun parsePoseEngines(inputDesc: JsonElement?): List<String>? {
            val obj = when (inputDesc) {
                is JsonObject -> inputDesc
                is JsonPrimitive -> if (inputDesc.isString) {
                    runCatching { TurnipJson.parseToJsonElement(inputDesc.content) as? JsonObject }.getOrNull()
                } else {
                    null
                }
                else -> null
            } ?: return null
            val array = obj["pose_engine"] as? JsonArray ?: return null
            return array.mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.contentOrNull }
        }

        /** Each dot-separated part as a number (Swift's 64-bit `Int`), or `null` when any part isn't all ASCII digits. */
        fun numericComponents(version: String): List<Long>? {
            val parts = version.split(".")
            val numbers = parts.mapNotNull { part -> if (part.all { it in '0'..'9' }) part.toLongOrNull() else null }
            return if (numbers.size == parts.size) numbers else null
        }
    }
}

/** The manifest fields the update acts on, under the farm's keys. */
@Serializable
private class ManifestFields(
    val version: ModelVersion,
    val url: String,
    val sha256: String,
    @SerialName("byte_size") val byteSize: Int? = null,
    @SerialName("min_client_version") val minClientVersion: String? = null,
    @SerialName("input_desc") val inputDesc: JsonElement? = null,
)
