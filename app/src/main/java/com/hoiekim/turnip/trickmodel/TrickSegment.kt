package com.hoiekim.turnip.trickmodel

import com.hoiekim.turnip.contribution.*
import com.hoiekim.turnip.trickdetection.*
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder

/**
 * One trick the model found (`MODEL_CONTRACT.md` §3.2): canonical 10 Hz frames, end exclusive, the confidence that a
 * trick is there, and every name it offers, highest first, each with its own confidence.
 */
data class TrickSegment(
    val startFrame: Int,
    val endFrame: Int,
    val score: Float,
    val trickNames: List<String>,
    /** One per entry of [trickNames], in the same order. */
    val nameScores: List<Float>,
) {
    /** The segment's window in seconds of the canonical timeline, which starts with the video. */
    val window: TrickWindow
        get() {
            val rate = ContributionPose.canonicalRate.toDouble()
            return TrickWindow(startTime = startFrame / rate, endTime = endFrame / rate)
        }
}

/**
 * What decoding the baseline's window classifier needs to know about it (`MODEL_CONTRACT.md` §3.2.1): its classes and
 * the window grid its rows sit on. Kept with a draft's analysis (`DraftStore`), the combo separator encoded as a
 * one-character string.
 */
@Serializable(with = TrickModelDescriptorSerializer::class)
data class TrickModelDescriptor(
    val classes: List<String>,
    val windowFrames: Int,
    val windowStride: Int,
    val backgroundClass: String = "background",
    /** What joins a combo's names into one class, `"cork+gainer"`. */
    val comboSeparator: Char = '+',
) {
    /** The number of windows over [frameCount] canonical frames; 0 when even one doesn't fit. */
    fun windowCount(frameCount: Int): Int =
        if (frameCount < windowFrames) 0 else (frameCount - windowFrames) / windowStride + 1

    /**
     * Decodes `window_probs`, one softmax row per window, into segments: each window takes its most probable class,
     * and a run of consecutive windows with the same class other than the background becomes one segment from the
     * first window's start to the last one's end. This is the decoding training scores with. A segment's `score` is
     * the mean of its winning class's probability over the run, and each of its names carries that same score, since
     * a combo's names share one class.
     */
    fun segments(rows: List<List<Float>>): List<TrickSegment> {
        /** Consecutive windows won by one class: the first and last window, and the class's probability summed. */
        class Run(val label: String, val first: Int, var last: Int, var total: Float)

        val segments = mutableListOf<TrickSegment>()
        var run: Run? = null

        fun closeRun() {
            val open = run ?: return
            if (open.label == backgroundClass) return
            val score = open.total / (open.last - open.first + 1).toFloat()
            // Swift's `split(separator:)`: empty pieces are left out.
            val names = open.label.split(comboSeparator).filter { it.isNotEmpty() }
            segments += TrickSegment(
                startFrame = open.first * windowStride,
                endFrame = open.last * windowStride + windowFrames,
                score = score,
                trickNames = names,
                nameScores = names.map { score },
            )
        }

        rows.forEachIndexed { index, row ->
            // The first of equal maxima, as numpy's argmax breaks a tie in training.
            var best = -1
            for (column in row.indices) {
                if (best < 0 || row[best] < row[column]) best = column
            }
            if (best < 0 || best !in classes.indices) return@forEachIndexed
            val label = classes[best]
            val open = run
            if (open != null && open.label == label && open.last == index - 1) {
                open.last = index
                open.total += row[best]
            } else {
                closeRun()
                run = Run(label, index, index, row[best])
            }
        }
        closeRun()
        return segments
    }
}

@Serializable
private class TrickModelDescriptorSurrogate(
    val classes: List<String>,
    val windowFrames: Int,
    val windowStride: Int,
    val backgroundClass: String,
    val comboSeparator: String,
)

/** Every key required on decode, as the Swift `init(from:)` decodes them, and the separator exactly one character. */
internal object TrickModelDescriptorSerializer : KSerializer<TrickModelDescriptor> {
    override val descriptor: SerialDescriptor = TrickModelDescriptorSurrogate.serializer().descriptor

    override fun serialize(encoder: Encoder, value: TrickModelDescriptor) {
        encoder.encodeSerializableValue(
            TrickModelDescriptorSurrogate.serializer(),
            TrickModelDescriptorSurrogate(
                value.classes, value.windowFrames, value.windowStride, value.backgroundClass,
                value.comboSeparator.toString(),
            ),
        )
    }

    override fun deserialize(decoder: Decoder): TrickModelDescriptor {
        val surrogate = decoder.decodeSerializableValue(TrickModelDescriptorSurrogate.serializer())
        val separator = surrogate.comboSeparator.singleOrNull()
            ?: throw SerializationException("comboSeparator: Expected one character")
        return TrickModelDescriptor(
            surrogate.classes, surrogate.windowFrames, surrogate.windowStride, surrogate.backgroundClass, separator,
        )
    }
}
