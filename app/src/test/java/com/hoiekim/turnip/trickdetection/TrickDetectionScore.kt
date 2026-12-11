package com.hoiekim.turnip.trickdetection

import com.hoiekim.turnip.foundation.TimeInterval
import com.hoiekim.turnip.processing.ProcessedClip
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.buildClassSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull

/**
 * A hand-labelled trick: when it happened and, on footage with several people, who did it.
 *
 * `labels.json` writes one as `[start, end]` seconds, or as an object that also names the person:
 * `{"window": [start, end], "person": "teal shirt", "at": [x, y]}`. [person] is for whoever reads the labels. `at`
 * ([position]) is roughly where that person is mid-trick, as fractions of the displayed frame's width and height from
 * its top-left corner, the space a clip's [NormalizedRect] crop is in; a trick with `at` is caught only if one of the
 * clips covering it frames that point.
 */
@Serializable(with = LabelledTrickSerializer::class)
data class LabelledTrick(
    val window: ClosedFloatingPointRange<TimeInterval>,
    val person: String? = null,
    val position: Position? = null,
) {
    data class Position(
        val x: Float,
        val y: Float,
    )
}

/**
 * Decodes a [LabelledTrick] from either of `labels.json`'s forms, rejecting a window that isn't `[start, end]` with
 * start before end and an `at` that isn't `[x, y]` fractions of the frame. Decode-only, as iOS's `Decodable`
 * conformance is: nothing writes labels.
 */
object LabelledTrickSerializer : KSerializer<LabelledTrick> {
    override val descriptor: SerialDescriptor = buildClassSerialDescriptor("LabelledTrick")

    override fun deserialize(decoder: Decoder): LabelledTrick {
        val input = decoder as? JsonDecoder ?: throw SerializationException("A trick decodes from JSON only.")
        val element = input.decodeJsonElement()
        numbers(element)?.let { pair ->
            val window = window(pair) ?: throw SerializationException("A trick is [start, end], start before end.")
            return LabelledTrick(window = window)
        }
        val container = element as? JsonObject
            ?: throw SerializationException("A trick is [start, end] or an object with a window.")
        val windowElement = container["window"] ?: throw SerializationException("A trick needs a window.")
        val window = numbers(windowElement)?.let(::window)
            ?: throw SerializationException("A trick's window is [start, end], start before end.")
        var position: LabelledTrick.Position? = null
        val at = container["at"]
        if (at != null && at !is JsonNull) {
            val point = numbers(at)?.map { it.toFloat() }
            if (point == null || point.size != 2 || !point.all { it in 0f..1f }) {
                throw SerializationException("`at` is [x, y], each a fraction of the frame.")
            }
            position = LabelledTrick.Position(x = point[0], y = point[1])
        }
        return LabelledTrick(window = window, person = string(container["person"]), position = position)
    }

    override fun serialize(encoder: Encoder, value: LabelledTrick) {
        throw SerializationException("Labelled tricks are read from labels.json, never written.")
    }

    /** [element] as a list of numbers, iOS's `[TimeInterval]` decode: `null` for anything else. */
    private fun numbers(element: JsonElement): List<Double>? {
        if (element !is JsonArray) return null
        return element.map { item ->
            if (item !is JsonPrimitive || item.isString) return null
            item.doubleOrNull ?: return null
        }
    }

    private fun string(element: JsonElement?): String? {
        if (element == null || element is JsonNull) return null
        if (element !is JsonPrimitive || !element.isString) throw SerializationException("A trick's person is text.")
        return element.content
    }

    private fun window(pair: List<TimeInterval>): ClosedFloatingPointRange<TimeInterval>? {
        if (pair.size != 2 || !(pair[0] < pair[1])) return null
        return pair[0]..pair[1]
    }
}

/**
 * How a video's detected clips line up with its hand-labelled tricks — the measure the detection evaluation
 * (`TrickDetectionEvaluationTests`) reports.
 *
 * A trick is caught when one clip covers at least [caughtCoverage] of it, partial when a clip touches it but none
 * covers that much, and missed when no clip touches it. When the label says where the trick's person is, a caught
 * trick also needs one of the clips covering it to frame that point; when none does, the trick is caught by the wrong
 * person instead. A clip touching no labelled trick is a false positive. Coverage is per clip, not the union of clips:
 * a trick split across two clips is not one clip a user can keep.
 */
class TrickDetectionScore(clips: List<ProcessedClip>, tricks: List<LabelledTrick>) {
    enum class Outcome(val rawValue: Char) {
        caught('C'),
        wrongPerson('W'),
        partial('P'),
        missed('M'),
    }

    /** One outcome per labelled trick, in label order. */
    val outcomes: List<Outcome> = tricks.map { trick ->
        val length = trick.window.endInclusive - trick.window.start
        val coverages = clips.map { overlap(it.window, trick.window) / length }
        val catching = clips.zip(coverages).filter { it.second >= caughtCoverage - 1e-9 }.map { it.first }
        if (catching.isNotEmpty()) {
            val position = trick.position ?: return@map Outcome.caught
            return@map if (catching.any { frames(it.cropRect, position) }) Outcome.caught else Outcome.wrongPerson
        }
        if (coverages.any { it > 0 }) Outcome.partial else Outcome.missed
    }

    val falsePositives: Int = clips.count { clip -> tricks.all { overlap(clip.window, it.window) <= 0 } }

    /**
     * Labelled tricks touched by more than one clip: one trick cut into several clips, whether split in time or framed
     * once per person who was tracked through it.
     */
    val duplicates: Int = tricks.count { trick -> clips.count { overlap(it.window, trick.window) > 0 } > 1 }

    /** Total clip length, buffers included and not clamped to the video's duration. */
    val clipSeconds: TimeInterval =
        clips.fold(0.0) { total, clip -> total + clip.window.endTime - clip.window.startTime }

    val caught: Int get() = count(Outcome.caught)
    val wrongPerson: Int get() = count(Outcome.wrongPerson)
    val partial: Int get() = count(Outcome.partial)
    val missed: Int get() = count(Outcome.missed)

    /** Outcomes in label order, then the false positives and duplicates, e.g. `PPMCW+1fp+0dup`. */
    val summary: String
        get() = outcomes.map { it.rawValue }.joinToString("") + "+${falsePositives}fp+${duplicates}dup"

    private fun count(outcome: Outcome): Int = outcomes.count { it == outcome }

    override fun equals(other: Any?): Boolean = other is TrickDetectionScore &&
        outcomes == other.outcomes &&
        falsePositives == other.falsePositives &&
        duplicates == other.duplicates &&
        clipSeconds == other.clipSeconds

    override fun hashCode(): Int = listOf(outcomes, falsePositives, duplicates, clipSeconds).hashCode()

    override fun toString(): String = "TrickDetectionScore($summary, clipSeconds=$clipSeconds)"

    companion object {
        const val caughtCoverage = 0.8

        /**
         * Scores windows as full-frame clips against tricks that don't say who did them. iOS's second initializer; a
         * factory here, since on the JVM it would erase to the same constructor signature as the first.
         */
        operator fun invoke(
            windows: List<TrickWindow>,
            tricks: List<ClosedFloatingPointRange<TimeInterval>>,
        ): TrickDetectionScore {
            val fullFrame = NormalizedRect(minX = 0f, maxX = 1f, minY = 0f, maxY = 1f)
            return TrickDetectionScore(
                clips = windows.map { ProcessedClip(window = it, cropRect = fullFrame) },
                tricks = tricks.map { LabelledTrick(window = it) },
            )
        }

        private fun overlap(window: TrickWindow, trick: ClosedFloatingPointRange<TimeInterval>): TimeInterval =
            maxOf(0.0, minOf(window.endTime, trick.endInclusive) - maxOf(window.startTime, trick.start))

        private fun frames(crop: NormalizedRect, position: LabelledTrick.Position): Boolean =
            position.x in crop.minX..crop.maxX && position.y in crop.minY..crop.maxY
    }
}

/** Scores summed over several videos. */
data class TrickDetectionTally(
    var caught: Int = 0,
    var wrongPerson: Int = 0,
    var partial: Int = 0,
    var missed: Int = 0,
    var falsePositives: Int = 0,
    var duplicates: Int = 0,
    var clipSeconds: TimeInterval = 0.0,
) {
    fun add(score: TrickDetectionScore) {
        caught += score.caught
        wrongPerson += score.wrongPerson
        partial += score.partial
        missed += score.missed
        falsePositives += score.falsePositives
        duplicates += score.duplicates
        clipSeconds += score.clipSeconds
    }

    val summary: String
        get() = "caught $caught  wrong person $wrongPerson  partial $partial  missed $missed  " +
            "false positives $falsePositives  duplicates $duplicates  " +
            "clip seconds ${clipSeconds.roundedAwayFromZero().toInt()}"
}
