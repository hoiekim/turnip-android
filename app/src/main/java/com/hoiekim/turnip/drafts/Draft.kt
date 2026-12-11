package com.hoiekim.turnip.drafts

import com.hoiekim.turnip.cliplist.ClipListItem
import com.hoiekim.turnip.cliplist.ClipListUuidSerializer
import com.hoiekim.turnip.foundation.TimeInterval
import com.hoiekim.turnip.foundation.uuidString
import com.hoiekim.turnip.pose.PoseFrameResult
import com.hoiekim.turnip.pose.PoseTrack
import com.hoiekim.turnip.processing.DetectedClips
import com.hoiekim.turnip.trickmodel.WindowEmbeddings
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonEncoder
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import java.time.Instant
import java.util.UUID
import kotlin.math.floor
import kotlin.math.roundToLong

/**
 * A camera take that isn't in the gallery (`docs/UIUX.md` § "Drafts"). It is written into the app's own storage
 * the moment recording stops, and stays there with the clips cut from it so far until Save Clips saves them, the
 * user deletes it, or a day after it was recorded. Save Clips saves the clips to the gallery, and the take itself
 * only when the clip list's Original tile is set to Keep.
 *
 * `draft.json` keeps iOS's `Codable` shape: dates as seconds since 2001-01-01 (`JSONEncoder`'s default), UUIDs
 * upper-case, and [exportAssetIDs] as the `[key, value, key, value…]` array a `[UUID: String]` encodes as.
 */
@Serializable
data class Draft(
    @Serializable(with = ClipListUuidSerializer::class)
    val id: UUID,
    /**
     * When the take was recorded: what the draft's day runs from, its clips' recording date in the Profile, and a
     * kept original's creation date in the gallery.
     */
    @Serializable(with = ReferenceDateSerializer::class)
    val recordedAt: Instant,
    val duration: TimeInterval,
    /** The Original tile's choice: whether Save Clips saves the take itself too. Off until the user keeps it. */
    val keepsOriginal: Boolean = false,
    /** The gallery identifier the take landed as, once a Save Clips with Keep on wrote it. */
    val originalAssetID: String? = null,
    /**
     * The clip library's source for the take's clips, set once a Save Clips wrote the original or a clip: the kept
     * original's gallery identifier, or [assetIdentifier] when the original went unkept. From then on Keep/Discard
     * holds, so every clip of the take names the same source.
     */
    val sourceAssetID: String? = null,
    /** The clips as the clip list last left them, the original not among them; `null` before the clip list. */
    val clips: List<ClipListItem>? = null,
    /**
     * The gallery identifier each clip saved so far landed as, by item id: a save cut short, even by the app being
     * killed, records these in the library on the next try rather than writing the clips again.
     */
    @Serializable(with = UuidKeyedStringsSerializer::class)
    val exportAssetIDs: Map<UUID, String> = emptyMap(),
    /**
     * Set once Save Clips has saved everything it was asked to, or the draft was deleted: the draft goes once its
     * screen closes, or at the next launch when the app is killed first.
     */
    val isFinished: Boolean = false,
) {
    val expiresAt: Instant get() = recordedAt.addingTimeInterval(lifetime)

    /**
     * What stands for the take where a video already in the gallery has its `MediaAsset.localIdentifier`: on
     * Home's screens, in the draft's own pose archive, and in the library and the contribution for clips of an
     * original that went unkept. Never a gallery identifier, which has no such prefix.
     */
    val assetIdentifier: String get() = assetIdentifierPrefix + id.uuidString

    companion object {
        /** How long a draft is kept after it was recorded. */
        const val lifetime: TimeInterval = 24.0 * 60 * 60

        const val assetIdentifierPrefix = "turnip-draft:"
    }
}

/**
 * What a draft keeps of the analysis its clips were cut from ([DetectedClips], without the clips, which the draft
 * keeps as the clip list left them): the pose Auto follow fits a crop to, the people a clip can belong to, and the
 * trick model's embeddings the personal layer reads at save. None is kept for a take that went to the clip list
 * unanalyzed, by "Clip it": it reopens on Processing, where the analysis can still run.
 */
@Serializable
data class DraftAnalysis(
    val poseFrames: List<PoseFrameResult> = emptyList(),
    val people: List<PoseTrack> = emptyList(),
    val windowEmbeddings: List<WindowEmbeddings> = emptyList(),
) {
    constructor(detection: DetectedClips) : this(detection.poseFrames, detection.people, detection.windowEmbeddings)

    /** The analysis as a reopened draft's clip list takes it: its clips are the draft's own. */
    val detection: DetectedClips
        get() = DetectedClips(
            clips = emptyList(),
            poseFrames = poseFrames,
            people = people,
            windowEmbeddings = windowEmbeddings,
        )
}

/** Seconds from 1970 to 2001-01-01, Foundation's reference date. */
private const val REFERENCE_DATE_EPOCH_SECONDS = 978_307_200L

/** `Date.timeIntervalSinceReferenceDate`. */
internal val Instant.timeIntervalSinceReferenceDate: Double
    get() = (epochSecond - REFERENCE_DATE_EPOCH_SECONDS) + nano / 1e9

/** `Date(timeIntervalSinceReferenceDate:)`. */
internal fun instantSinceReferenceDate(seconds: Double): Instant {
    val whole = floor(seconds)
    var nanos = ((seconds - whole) * 1e9).roundToLong()
    var epochSecond = whole.toLong() + REFERENCE_DATE_EPOCH_SECONDS
    if (nanos >= 1_000_000_000L) {
        epochSecond += 1
        nanos -= 1_000_000_000L
    }
    return Instant.ofEpochSecond(epochSecond, nanos)
}

/** `Date.addingTimeInterval(_:)`. */
internal fun Instant.addingTimeInterval(interval: TimeInterval): Instant =
    plusNanos((interval * 1e9).roundToLong())

/** The instant as a `Date` holds it — a `Double` of seconds — so what is written reads back equal. */
internal fun Instant.asDate(): Instant = instantSinceReferenceDate(timeIntervalSinceReferenceDate)

/** A `Date` as `JSONEncoder` writes one by default: seconds since the reference date. */
internal object ReferenceDateSerializer : KSerializer<Instant> {
    override val descriptor: SerialDescriptor =
        PrimitiveSerialDescriptor("com.hoiekim.turnip.drafts.Date", PrimitiveKind.DOUBLE)

    override fun serialize(encoder: Encoder, value: Instant) =
        encoder.encodeDouble(value.timeIntervalSinceReferenceDate)

    override fun deserialize(decoder: Decoder): Instant = instantSinceReferenceDate(decoder.decodeDouble())
}

/**
 * A `[UUID: String]` as `JSONEncoder` writes it: UUID isn't a `String` or `Int` key, so the dictionary goes out as
 * one flat array of alternating keys and values. Reads a keyed object too.
 */
internal object UuidKeyedStringsSerializer : KSerializer<Map<UUID, String>> {
    override val descriptor: SerialDescriptor = JsonArray.serializer().descriptor

    override fun serialize(encoder: Encoder, value: Map<UUID, String>) {
        val json = encoder as? JsonEncoder ?: throw SerializationException("JSON only")
        val flat = value.flatMap { (key, string) -> listOf(JsonPrimitive(key.uuidString), JsonPrimitive(string)) }
        json.encodeJsonElement(JsonArray(flat))
    }

    override fun deserialize(decoder: Decoder): Map<UUID, String> {
        val json = decoder as? JsonDecoder ?: throw SerializationException("JSON only")
        return when (val element = json.decodeJsonElement()) {
            is JsonArray -> {
                if (element.size % 2 != 0) throw SerializationException("Odd key-value array")
                element.chunked(2).associate { (key, value) -> uuid(key.jsonPrimitive.content) to string(value) }
            }
            is JsonObject -> element.entries.associate { (key, value) -> uuid(key) to string(value) }
            else -> throw SerializationException("Not a dictionary: $element")
        }
    }

    private fun uuid(string: String): UUID = try {
        UUID.fromString(string)
    } catch (e: IllegalArgumentException) {
        throw SerializationException("Not a UUID: ${e.message}")
    }

    private fun string(element: kotlinx.serialization.json.JsonElement): String =
        element.jsonPrimitive.contentOrNull ?: throw SerializationException("Not a string: $element")
}
