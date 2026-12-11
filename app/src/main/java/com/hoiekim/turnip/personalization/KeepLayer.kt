package com.hoiekim.turnip.personalization

import com.hoiekim.turnip.trickmodel.*
import kotlinx.serialization.Serializable
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.ln1p
import kotlin.math.sqrt

/**
 * A segment the central model scores inside the band the keep layer decides (`docs/PERSONALIZATION_DESIGN.md` §4.3,
 * `MODEL_CONTRACT.md` §3.3 step 1), as decoded from `window_probs` before NMS and merging: its canonical frames, end
 * exclusive, its score, and its embedding by §4.1's rule.
 */
@Serializable
data class BandSegment(
    val startFrame: Int,
    val endFrame: Int,
    val score: Float,
    /** Unit length. */
    val vector: List<Float>,
)

/**
 * Every band segment of the run. Analysis, the save and the rebuild all read a run's segments through this, so what
 * the layer learns from is what it later decides.
 */
val WindowEmbeddings.bandSegments: List<BandSegment>
    get() = descriptor.segments(probabilities).mapNotNull { segment ->
        if (segment.score !in TrickProposalRules.personalBand) return@mapNotNull null
        val vector = embedding(segment.startFrame, segment.endFrame) ?: return@mapNotNull null
        BandSegment(
            startFrame = segment.startFrame,
            endFrame = segment.endFrame,
            score = segment.score,
            vector = vector,
        )
    }

/**
 * [layer]'s decision over this run's segments, `null` when there is none to make: no layer, or one fit under another
 * model version, which the analysis's own load may have activated.
 */
fun WindowEmbeddings.keepDecision(layer: PersonalKeepLayer?): ((TrickSegment) -> Boolean?)? {
    if (layer == null || layer.modelVersion != modelVersion) return null
    return { segment ->
        embedding(segment.startFrame, segment.endFrame)?.let { layer.keeps(segment.score, it) }
    }
}

/**
 * The keep layer's parameters: `p(keep) = σ(scale · logit(s) + offset + weights · e)`, where `s` is a segment's
 * central score and `e` its embedding (`docs/PERSONALIZATION_DESIGN.md` §4.3).
 */
data class KeepLayerParameters(
    val scale: Double,
    val offset: Double,
    val weights: List<Double>,
) {
    /** The logit of `p(keep)`; `null` for an embedding of another width than the layer's. */
    fun logit(score: Float, vector: List<Float>): Double? {
        if (vector.size != weights.size) return null
        var total = scale * KeepLayerParameters.logit(score) + offset
        for (index in weights.indices) {
            total += weights[index] * vector[index].toDouble()
        }
        return total
    }

    /** `θ`, in the order the fit's design matrix lays its columns out. */
    internal val theta: DoubleArray
        get() = DoubleArray(weights.size + 2) { index ->
            when (index) {
                0 -> scale
                1 -> offset
                else -> weights[index - 2]
            }
        }

    companion object {
        /** The central model itself, `p = s`: what the fit starts from and is pulled back toward. */
        fun prior(width: Int): KeepLayerParameters =
            KeepLayerParameters(scale = 1.0, offset = 0.0, weights = List(width) { 0.0 })

        /** A score's logit, the score clamped to `[0.01, 0.99]` so it stays finite. */
        fun logit(score: Float): Double {
            val clamped = minOf(maxOf(score.toDouble(), 0.01), 0.99)
            return ln(clamped / (1 - clamped))
        }

        internal fun fromTheta(theta: DoubleArray): KeepLayerParameters =
            KeepLayerParameters(scale = theta[0], offset = theta[1], weights = theta.drop(2))
    }
}

/**
 * The keep layer as analysis reads it, once it has passed its gate (§5): it decides whether a segment scoring inside
 * `TrickProposalRules.personalBand` is proposed. It is fit under one model version and means nothing under another.
 */
data class PersonalKeepLayer(
    val modelVersion: String,
    val parameters: KeepLayerParameters,
) {
    /**
     * Whether a segment in the band is proposed, `p ≥ 0.5`; `null` when its embedding doesn't fit the layer, and the
     * central rule decides.
     */
    fun keeps(score: Float, vector: List<Float>): Boolean? = parameters.logit(score, vector)?.let { it >= 0 }

    companion object {
        /**
         * λ in the fit's penalty `λ‖θ − θ₀‖²`: moving any parameter by one costs one nat, the log loss of one example
         * the layer gives `p ≈ 0.37` for its own label, so a few examples can't pull the layer far from the central
         * model. *(Judgment call, §11.)*
         */
        const val penalty: Double = 1.0
    }
}

/**
 * Fits the keep layer by Newton's method on the log loss plus the penalty toward the central model
 * (`docs/PERSONALIZATION_DESIGN.md` §4.3). Each step solves one `(D + 2) × (D + 2)` system; iOS hands it to
 * Accelerate's LAPACK, here it is the same Cholesky solve in plain loops. The penalty keeps that system positive
 * definite, so a Cholesky solve always applies.
 */
object KeepLayerFit {
    const val maximumIterations = 50

    /**
     * The parameters for [examples], whose embeddings are [width] long; an example of another width is left out.
     * With no example, the prior.
     */
    fun fit(
        examples: List<KeepExample>,
        width: Int,
        penalty: Double = PersonalKeepLayer.penalty,
    ): KeepLayerParameters {
        val usable = examples.filter { it.vector.size == width }
        val prior = KeepLayerParameters.prior(width)
        if (usable.isEmpty()) return prior
        val problem = KeepLayerProblem(usable, prior = prior.theta, penalty = penalty)
        var theta = prior.theta
        var objective = problem.objective(theta)
        for (iteration in 0 until maximumIterations) {
            val step = problem.newtonStep(theta) ?: break
            // Halving the step until the objective doesn't rise keeps a separable set, where the full step can
            // overshoot, converging.
            var length = 1.0
            var moved = false
            while (length > 1e-8) {
                val candidate = DoubleArray(theta.size) { theta[it] - length * step[it] }
                val value = problem.objective(candidate)
                if (value <= objective) {
                    val largestMove = step.maxOfOrNull { abs(it) * length } ?: 0.0
                    theta = candidate
                    moved = largestMove > 1e-10 && objective - value > 1e-12 * (1 + abs(value))
                    objective = value
                    break
                }
                length /= 2
            }
            if (!moved) break
        }
        return KeepLayerParameters.fromTheta(theta)
    }

    /**
     * The mean log loss of [parameters] over [examples], the gate's measure (§5). Worked from the logit, so a
     * confident example can't make it infinite.
     */
    fun logLoss(parameters: KeepLayerParameters, examples: List<KeepExample>): Double {
        val losses = examples.mapNotNull { example ->
            parameters.logit(example.score, example.vector)?.let { softplus(it) - if (example.isKept) it else 0.0 }
        }
        return if (losses.isEmpty()) 0.0 else losses.fold(0.0) { total, loss -> total + loss } / losses.size
    }

    /** `log(1 + eᶻ)`, without overflow either way. */
    internal fun softplus(margin: Double): Double = maxOf(margin, 0.0) + ln1p(exp(-abs(margin)))

    internal fun sigmoid(margin: Double): Double = 1 / (1 + exp(-margin))
}

/** The fit's data: one row per example, `[logit(s), 1, e…]`, and its label. */
private class KeepLayerProblem(
    examples: List<KeepExample>,
    private val prior: DoubleArray,
    private val penalty: Double,
) {
    private val rows = examples.size
    private val columns = prior.size
    private val design = DoubleArray(rows * columns)
    private val labels = DoubleArray(rows)

    init {
        for ((row, example) in examples.withIndex()) {
            design[row * columns] = KeepLayerParameters.logit(example.score)
            design[row * columns + 1] = 1.0
            for ((column, value) in example.vector.withIndex()) {
                design[row * columns + 2 + column] = value.toDouble()
            }
            labels[row] = if (example.isKept) 1.0 else 0.0
        }
    }

    /** `Xθ`. */
    private fun margins(theta: DoubleArray): DoubleArray = DoubleArray(rows) { row ->
        var total = 0.0
        for (column in 0 until columns) {
            total += design[row * columns + column] * theta[column]
        }
        total
    }

    /** The summed log loss plus `λ‖θ − θ₀‖²`. */
    fun objective(theta: DoubleArray): Double {
        val margins = margins(theta)
        var loss = 0.0
        for (row in 0 until rows) {
            loss = loss + KeepLayerFit.softplus(margins[row]) - labels[row] * margins[row]
        }
        var distance = 0.0
        for (index in theta.indices) {
            distance += (theta[index] - prior[index]) * (theta[index] - prior[index])
        }
        return loss + penalty * distance
    }

    /**
     * `H⁻¹g` at [theta]: the gradient `Xᵀ(p − y) + 2λ(θ − θ₀)` through the Hessian `Xᵀ diag(p(1 − p)) X + 2λI`.
     * `null` when the solve fails.
     */
    fun newtonStep(theta: DoubleArray): DoubleArray? {
        val margins = margins(theta)
        val residuals = DoubleArray(rows)
        val weighted = design.copyOf()
        for (row in 0 until rows) {
            val probability = KeepLayerFit.sigmoid(margins[row])
            residuals[row] = probability - labels[row]
            val root = sqrt(probability * (1 - probability))
            for (column in 0 until columns) {
                weighted[row * columns + column] *= root
            }
        }
        // The gradient starts as the penalty's, and `Xᵀ(p − y)` is added to it (`dgemv` with β = 1 on iOS).
        val gradient = DoubleArray(columns) { 2 * penalty * (theta[it] - prior[it]) }
        for (column in 0 until columns) {
            var total = 0.0
            for (row in 0 until rows) {
                total += design[row * columns + column] * residuals[row]
            }
            gradient[column] += total
        }
        // The upper triangle of `WᵀW`, row-major (`dsyrk` on iOS), then the penalty on the diagonal.
        val hessian = DoubleArray(columns * columns)
        for (i in 0 until columns) {
            for (j in i until columns) {
                var total = 0.0
                for (row in 0 until rows) {
                    total += weighted[row * columns + i] * weighted[row * columns + j]
                }
                hessian[i * columns + j] = total
            }
        }
        for (index in 0 until columns) {
            hessian[index * columns + index] += 2 * penalty
        }
        return solve(hessian, gradient, columns)
    }

    /**
     * Solves `A x = b` for a symmetric positive definite `A` by Cholesky, as LAPACK's `dposv`: `A` holds its upper
     * triangle row-major. `null` when `A` isn't positive definite (a pivot at or below zero, or not a number), or the
     * solution isn't finite.
     */
    private fun solve(matrix: DoubleArray, vector: DoubleArray, size: Int): DoubleArray? {
        // The lower factor `L`, `A = L Lᵀ`, row-major; `A(i, j)` for `i ≥ j` is the upper triangle's `A(j, i)`.
        val lower = DoubleArray(size * size)
        for (j in 0 until size) {
            var pivot = matrix[j * size + j]
            for (k in 0 until j) {
                pivot -= lower[j * size + k] * lower[j * size + k]
            }
            if (pivot <= 0 || pivot.isNaN()) return null
            val diagonal = sqrt(pivot)
            lower[j * size + j] = diagonal
            for (i in j + 1 until size) {
                var total = matrix[j * size + i]
                for (k in 0 until j) {
                    total -= lower[i * size + k] * lower[j * size + k]
                }
                lower[i * size + j] = total / diagonal
            }
        }
        val solution = vector.copyOf()
        for (i in 0 until size) {
            var total = solution[i]
            for (k in 0 until i) {
                total -= lower[i * size + k] * solution[k]
            }
            solution[i] = total / lower[i * size + i]
        }
        for (i in size - 1 downTo 0) {
            var total = solution[i]
            for (k in i + 1 until size) {
                total -= lower[k * size + i] * solution[k]
            }
            solution[i] = total / lower[i * size + i]
        }
        return if (solution.all { it.isFinite() }) solution else null
    }
}
