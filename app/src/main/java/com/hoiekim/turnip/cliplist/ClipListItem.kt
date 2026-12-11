package com.hoiekim.turnip.cliplist

import com.hoiekim.turnip.clipeditor.FollowCrop
import com.hoiekim.turnip.contribution.ClipName
import com.hoiekim.turnip.foundation.uuidString
import com.hoiekim.turnip.trickdetection.ClipDurationFormatter
import com.hoiekim.turnip.trickdetection.NormalizedRect
import com.hoiekim.turnip.trickdetection.TrickWindow
import com.hoiekim.turnip.trickmodel.ModelProposal
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import java.util.UUID

/**
 * One clip's data: a detected trick window plus its computed crop rect (docs/DESIGN.md pipeline steps 5-6).
 * Identified by a stable [id] (not the window times) so view state survives an edit that changes the window.
 *
 * [isSaved] records that this clip's video has already been written to the gallery by
 * `ClipListViewModel.save()`, so a Save Clips retried after a partial failure re-exports only the clips still
 * missing from the library: without it the save loop's predicate matches every clip again and the ones that
 * already landed get written a second time, which nothing in the app can undo. It resets when the editor
 * commits different geometry (`ClipListViewModel.applyEditorResult`), since an edited clip is no longer the one
 * that was saved; opening a clip and closing it unchanged leaves it set.
 *
 * [followCrop] is the clip's framing, the crop moving with the athlete (`docs/UIUX.md` § "Clip Detail / Editor").
 * A clip whose [followCrop] is still `null` shows Auto follow's crop for its window, worked out where it is drawn
 * (`ClipListViewModel.followCrop`).
 *
 * [names] and [isMe] are what Name Clips gives a clip: its trick names with how each was given, and whether it
 * shows the user. [isAutoDetected] says the window is still the one detection proposed — the farm's
 * `auto_detected` — and goes off for a clip added by hand or retrimmed in the editor. [proposal] is how the trick
 * model proposed the clip, `null` when it didn't; it stays with the clip through every edit, since it records what
 * the model offered, not what the clip is now. [proposedFrames] stays with it for the same reason: the canonical
 * frames the model proposed (half-open, as Swift's `Range<Int>`), which a trashed proposal leaves behind for the
 * personal layer (`docs/PERSONALIZATION_DESIGN.md` §3). It is never contributed.
 *
 * [confidence] is how sure detection was that the clip holds a trick, what Clip List's filters read
 * ([ClipFilter]). It stays with the clip through every edit. `null` for a clip detection didn't propose — the
 * original, and one added by hand — which no filter hides.
 *
 * [isOriginal] marks the one item — always `ClipListViewModel.items[0]` — that stands for the source video
 * rather than a derived clip: it carries the full-video window and full-frame crop, and is never paged through,
 * opened in the editor, saved or removed.
 *
 * Its JSON (a draft's `draft.json` keeps its clips) has iOS's `Codable` shape: the UUID upper-case, a missing
 * optional left out, and [proposedFrames] as `[lowerBound, upperBound]`.
 */
@Serializable
data class ClipListItem(
    @Serializable(with = ClipListUuidSerializer::class)
    val id: UUID = UUID.randomUUID(),
    val window: TrickWindow,
    val cropRect: NormalizedRect,
    val followCrop: FollowCrop? = null,
    val isSaved: Boolean = false,
    val isOriginal: Boolean = false,
    /**
     * Whose trick this is, when the video was analyzed following everyone (`DetectedClips.people`): its crop,
     * follow path and the editor's Auto follow read only that person's pose. `null` for the original, a clip
     * added by hand, and every clip of a video analyzed following one person, which read every scored frame.
     */
    val personID: Int? = null,
    val names: List<ClipName> = emptyList(),
    val isMe: Boolean = true,
    val isAutoDetected: Boolean = false,
    val proposal: ModelProposal? = null,
    @Serializable(with = SwiftRangeSerializer::class)
    val proposedFrames: IntRange? = null,
    val confidence: Float? = null,
) {
    /**
     * "2.4s"-style duration label for the card, via the one shared clip-duration formatter — the triage card and
     * the editor must render the same window identically.
     */
    val durationLabel: String
        get() = ClipDurationFormatter.string(window.endTime - window.startTime)
}

/** A UUID as Foundation encodes one: its upper-case string. */
object ClipListUuidSerializer : KSerializer<UUID> {
    override val descriptor: SerialDescriptor =
        PrimitiveSerialDescriptor("com.hoiekim.turnip.cliplist.UUID", PrimitiveKind.STRING)

    override fun serialize(encoder: Encoder, value: UUID) = encoder.encodeString(value.uuidString)

    override fun deserialize(decoder: Decoder): UUID = try {
        UUID.fromString(decoder.decodeString())
    } catch (e: IllegalArgumentException) {
        throw SerializationException("Not a UUID: ${e.message}")
    }
}

/** A half-open `Range<Int>` as Swift encodes one: `[lowerBound, upperBound]`. */
object SwiftRangeSerializer : KSerializer<IntRange> {
    private val delegate = ListSerializer(Int.serializer())

    override val descriptor: SerialDescriptor = delegate.descriptor

    override fun serialize(encoder: Encoder, value: IntRange) =
        encoder.encodeSerializableValue(delegate, listOf(value.first, value.last + 1))

    override fun deserialize(decoder: Decoder): IntRange {
        val bounds = decoder.decodeSerializableValue(delegate)
        if (bounds.size != 2 || bounds[1] < bounds[0]) throw SerializationException("Not a range: $bounds")
        return bounds[0] until bounds[1]
    }
}
