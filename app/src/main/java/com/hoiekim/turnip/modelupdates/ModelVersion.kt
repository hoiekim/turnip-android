package com.hoiekim.turnip.modelupdates

import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder

/**
 * A trick-model release as the farm names it: `"trick-v1.3"`, or `"trick-v1.3-rb1"` for a rollback that re-promotes an
 * earlier artifact under a version of its own (`MODEL_CONTRACT.md` §5).
 *
 * An identifier, not an ordering. The client takes an update whenever the farm's current version differs from the one
 * it has (§4), so a rollback arrives like any other release. Encoded as the bare string.
 */
@Serializable(with = ModelVersionSerializer::class)
data class ModelVersion(
    /** The version exactly as the manifest served it. */
    val rawValue: String,
)

internal object ModelVersionSerializer : KSerializer<ModelVersion> {
    override val descriptor: SerialDescriptor =
        PrimitiveSerialDescriptor("com.hoiekim.turnip.modelupdates.ModelVersion", PrimitiveKind.STRING)

    override fun serialize(encoder: Encoder, value: ModelVersion) = encoder.encodeString(value.rawValue)

    override fun deserialize(decoder: Decoder): ModelVersion = ModelVersion(decoder.decodeString())
}
