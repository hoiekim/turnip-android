package com.hoiekim.turnip.personalization

import com.hoiekim.turnip.contribution.*
import com.hoiekim.turnip.trickdetection.*
import com.hoiekim.turnip.trickmodel.*
import kotlinx.serialization.Serializable
import kotlin.math.sqrt

/**
 * What the personal layer keeps of one clip under one model (`docs/PERSONALIZATION_DESIGN.md` §4.1). Comparable
 * only with embeddings of the same [modelVersion].
 */
@Serializable
data class ClipEmbedding(
    val modelVersion: String,
    /** Unit length, so a dot product is a cosine similarity. */
    val vector: List<Float>,
    /**
     * Every name the central model offers for the clip, surest first, a combo's classes split into their names:
     * the gate's central side (§5).
     */
    val centralNames: List<String>,
)

/**
 * A clip's embedding by `MODEL_CONTRACT.md` §3.5's rule: the mean of the rows whose windows lie wholly inside the
 * clip's, or the single most-overlapping row when none do, L2-normalized. `null` when there is no row, or its values
 * are all zero.
 */
fun WindowEmbeddings.clipEmbedding(window: TrickWindow): ClipEmbedding? {
    val indices = rowIndices(window)
    val vector = meanVector(indices) ?: return null
    return ClipEmbedding(modelVersion = modelVersion, vector = vector, centralNames = centralNames(indices))
}

/**
 * The same rule over canonical frames `[start, end)`: a segment's embedding, which the keep layer reads
 * (`docs/PERSONALIZATION_DESIGN.md` §4.3).
 */
fun WindowEmbeddings.embedding(start: Int, end: Int): List<Float>? = meanVector(rowIndices(start, end))

/** The rows §3.5 reads for [window]. */
fun WindowEmbeddings.rowIndices(window: TrickWindow): List<Int> {
    if (rows.isEmpty()) return emptyList()
    val stride = descriptor.windowStride
    val width = descriptor.windowFrames
    val (start, end) = ContributionPose.canonicalFrames(window, (rows.size - 1) * stride + width)
    return rowIndices(start, end)
}

private fun WindowEmbeddings.rowIndices(start: Int, end: Int): List<Int> {
    val stride = descriptor.windowStride
    val width = descriptor.windowFrames
    val inside = rows.indices.filter { start <= it * stride && it * stride + width <= end }
    if (inside.isNotEmpty()) return inside
    fun overlap(row: Int): Int = minOf(end, row * stride + width) - maxOf(start, row * stride)
    // `maxByOrNull` keeps the first of equal maxima, as Swift's `max(by:)` does: the earlier row.
    return rows.indices.maxByOrNull { overlap(it) }?.let { listOf(it) } ?: emptyList()
}

/** The mean of [indices]' rows at unit length; `null` with no row, or a mean of zeros. */
private fun WindowEmbeddings.meanVector(indices: List<Int>): List<Float>? {
    val width = indices.firstOrNull()?.let { rows[it].size } ?: return null
    val sum = FloatArray(width)
    for (index in indices) {
        for ((column, value) in rows[index].withIndex()) {
            sum[column] += value
        }
    }
    return sum.asList().unitLength
}

/**
 * Each name's score over [indices]: its class's mean probability, the highest of them for a name in several classes,
 * the way a combo shares its class with its names. Every clip gets a ranking from this, a "+" clip too, where a
 * segment would give one class's names at most and leave the gate's central side short of the three names §5 cuts
 * it at.
 */
private fun WindowEmbeddings.centralNames(indices: List<Int>): List<String> {
    val scores = HashMap<String, Float>()
    val names = mutableListOf<String>()
    for ((column, label) in descriptor.classes.withIndex()) {
        if (label == descriptor.backgroundClass) continue
        val mean = indices.fold(0f) { total, row -> total + probabilities[row][column] } / indices.size.toFloat()
        // Swift's `split` leaves out empty pieces.
        for (name in label.split(descriptor.comboSeparator).filter { it.isNotEmpty() }) {
            if (name !in scores) names.add(name)
            scores[name] = maxOf(scores[name] ?: 0f, mean)
        }
    }
    return names.withIndex()
        .sortedWith { lhs, rhs ->
            val lhsScore: Float = scores[lhs.value] ?: 0f
            val rhsScore: Float = scores[rhs.value] ?: 0f
            when {
                lhsScore != rhsScore -> if (lhsScore > rhsScore) -1 else 1
                else -> lhs.index.compareTo(rhs.index)
            }
        }
        .map { it.value }
}

/** Scaled to length one; `null` for a vector of zeros, which has no direction. */
val List<Float>.unitLength: List<Float>?
    get() {
        val length = sqrt(fold(0f) { total, value -> total + value * value })
        return if (length > 0) map { it / length } else null
    }

fun List<Float>.dot(other: List<Float>): Float {
    var total = 0f
    for (index in 0 until minOf(size, other.size)) {
        total += this[index] * other[index]
    }
    return total
}
