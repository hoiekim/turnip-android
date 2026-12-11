package com.hoiekim.turnip.clipeditor

import com.hoiekim.turnip.foundation.CGFloat
import com.hoiekim.turnip.foundation.TimeInterval
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Auto follow's zoom (`docs/DESIGN.md` step 6): how wide the follow crop is at each pose sample, from the room the
 * athlete needs there.
 *
 * The room is the static calculator's box around one sample's joints, with the still crop's padding. Followed
 * sample by sample it would breathe with every tuck and extension, so:
 * 1. **Reach.** Each sample takes the largest room within [reachSeconds] either side of it, so the crop widens
 *    before a limb would leave it and stays wide until the limb is back.
 * 2. **Dead zone.** The width holds until the reach strays from it by more than [deadZone], in proportion, and then
 *    steps to the reach: smaller changes are ignored.
 * 3. **Smoothing.** Each step becomes an ease, a Gaussian of [smoothingSeconds] standard deviation. A widening one
 *    (a zoom out) is centered on its step, which the reach already puts ahead of the need. A narrowing one (a zoom
 *    in) is `1 / zoomInSpeed` times as wide, so the crop closes in at most [zoomInSpeed] times as fast as it opens
 *    out, and is centered one of its own deviations after its step, so it barely starts before the reach has let go.
 *
 * Widths move in proportion (on their logarithm), so 500 to 600 px moves like 1,000 to 1,200. The numbers were tuned
 * on the evaluation windows (`docs/DESIGN.md` step 6, "Zoom tuning").
 */
data class ZoomEnvelope(
    val reachSeconds: TimeInterval = 0.8,
    val smoothingSeconds: TimeInterval = 0.8,
    val deadZone: Double = 0.12,
    val zoomInSpeed: Double = 0.5,
    /**
     * How far, in proportion, Auto follow's reduced zoom curve may stray from a sample's own width before a keyframe
     * goes in at that sample ([AutoFollow]).
     */
    val zoomTolerance: CGFloat = 0.05,
) {
    /**
     * One width per sample at `times` (ascending), in `needs`' units, from each sample's room (`null` where a sample
     * located nothing: it takes its neighbours'). Empty when none located anything.
     */
    fun widths(times: List<TimeInterval>, needs: List<CGFloat?>): List<CGFloat> {
        val levels = levels(times, needs) ?: return emptyList()
        val first = levels.firstOrNull() ?: return emptyList()
        val steps = (1 until max(levels.size, 1)).mapNotNull { index ->
            val change = levels[index] - levels[index - 1]
            if (change == 0.0) null else Step(time = (times[index - 1] + times[index]) / 2, change = change)
        }
        return times.map { time ->
            var level = first
            for (step in steps) {
                val opens = step.change > 0
                val deviation = if (opens) smoothingSeconds else smoothingSeconds / zoomInSpeed
                val middle = if (opens) step.time else step.time + deviation
                level += step.change * 0.5 * (1 + erf((time - middle) / (deviation * sqrt(2.0))))
            }
            exp(level)
        }
    }

    /** How many times the dead zone lets the width change over these samples: how often the crop zooms. */
    fun zoomCount(times: List<TimeInterval>, needs: List<CGFloat?>): Int {
        val levels = levels(times, needs) ?: return 0
        return levels.zipWithNext().count { (a, b) -> a != b }
    }

    private data class Step(val time: TimeInterval, val change: Double)

    /** The logarithm of each sample's reach after the dead zone, a step function. */
    private fun levels(times: List<TimeInterval>, needs: List<CGFloat?>): List<Double>? {
        if (times.size != needs.size) return null
        val located = needs.indices.filter { (needs[it] ?: 0.0) > 0 }
        if (located.isEmpty()) return null
        fun value(sample: Int): Double = ln(needs[sample] ?: 1.0)
        val logs: List<Double> = times.indices.map { index ->
            val before = located.lastOrNull { it <= index }
            val after = located.firstOrNull { it >= index }
            when {
                before != null && after != null && before != after -> {
                    val progress = (times[index] - times[before]) / max(times[after] - times[before], 1e-9)
                    value(before) + (value(after) - value(before)) * progress
                }
                before != null -> value(before)
                after != null -> value(after)
                else -> 0.0
            }
        }
        val reach = times.indices.map { index ->
            times.indices
                .filter { abs(times[it] - times[index]) <= reachSeconds + 1e-9 }
                .maxOfOrNull { logs[it] } ?: logs[index]
        }
        val threshold = ln(1 + deadZone)
        var level = reach[0]
        return reach.map { value ->
            if (abs(value - level) > threshold) level = value
            level
        }
    }
}

/**
 * The error function, as the C library's `erf` (which Swift calls): fdlibm's `s_erf.c`, accurate to within an ulp,
 * since Kotlin's standard library has none.
 */
internal fun erf(x: Double): Double {
    if (x.isNaN()) return x
    if (x.isInfinite()) return if (x > 0) 1.0 else -1.0
    val ax = abs(x)
    if (ax < 0.84375) {
        if (ax < 3.7252902984e-09) return x + ERF_EFX * x // |x| < 2**-28
        val z = x * x
        val r = PP0 + z * (PP1 + z * (PP2 + z * (PP3 + z * PP4)))
        val s = 1.0 + z * (QQ1 + z * (QQ2 + z * (QQ3 + z * (QQ4 + z * QQ5))))
        return x + x * (r / s)
    }
    if (ax < 1.25) {
        val s = ax - 1.0
        val p = PA0 + s * (PA1 + s * (PA2 + s * (PA3 + s * (PA4 + s * (PA5 + s * PA6)))))
        val q = 1.0 + s * (QA1 + s * (QA2 + s * (QA3 + s * (QA4 + s * (QA5 + s * QA6)))))
        return if (x >= 0) ERX + p / q else -ERX - p / q
    }
    if (ax >= 6) return if (x >= 0) 1.0 else -1.0
    val s = 1.0 / (ax * ax)
    val r: Double
    val ss: Double
    if (ax < 1 / 0.35) {
        r = RA0 + s * (RA1 + s * (RA2 + s * (RA3 + s * (RA4 + s * (RA5 + s * (RA6 + s * RA7))))))
        ss = 1.0 + s * (SA1 + s * (SA2 + s * (SA3 + s * (SA4 + s * (SA5 + s * (SA6 + s * (SA7 + s * SA8)))))))
    } else {
        r = RB0 + s * (RB1 + s * (RB2 + s * (RB3 + s * (RB4 + s * (RB5 + s * RB6)))))
        ss = 1.0 + s * (SB1 + s * (SB2 + s * (SB3 + s * (SB4 + s * (SB5 + s * (SB6 + s * SB7))))))
    }
    // `ax` with its low 32 bits cleared, so `z * z` is exact.
    val z = java.lang.Double.longBitsToDouble(java.lang.Double.doubleToRawLongBits(ax) and -0x100000000L)
    val tail = exp(-z * z - 0.5625) * exp((z - ax) * (z + ax) + r / ss)
    return if (x >= 0) 1.0 - tail / ax else tail / ax - 1.0
}

private const val ERX = 8.45062911510467529297e-01
private const val ERF_EFX = 1.28379167095512586316e-01
private const val PP0 = 1.28379167095512558561e-01
private const val PP1 = -3.25042107247001499370e-01
private const val PP2 = -2.84817495755985104766e-02
private const val PP3 = -5.77027029648944159157e-03
private const val PP4 = -2.37630166566501626084e-05
private const val QQ1 = 3.97917223959155352819e-01
private const val QQ2 = 6.50222499887672944485e-02
private const val QQ3 = 5.08130628187576562776e-03
private const val QQ4 = 1.32494738004321644526e-04
private const val QQ5 = -3.96022827877536812320e-06
private const val PA0 = -2.36211856075265944077e-03
private const val PA1 = 4.14856118683748331666e-01
private const val PA2 = -3.72207876035701323847e-01
private const val PA3 = 3.18346619901161753674e-01
private const val PA4 = -1.10894694282396677476e-01
private const val PA5 = 3.54783043256182359371e-02
private const val PA6 = -2.16637559486879084300e-03
private const val QA1 = 1.06420880400844228286e-01
private const val QA2 = 5.40397917702171048937e-01
private const val QA3 = 7.18286544141962662868e-02
private const val QA4 = 1.26171219808761642112e-01
private const val QA5 = 1.36370839120290507362e-02
private const val QA6 = 1.19844998467991074170e-02
private const val RA0 = -9.86494403484714822705e-03
private const val RA1 = -6.93858572707181764372e-01
private const val RA2 = -1.05586262253232909814e+01
private const val RA3 = -6.23753324503260060396e+01
private const val RA4 = -1.62396669462573470355e+02
private const val RA5 = -1.84605092906711035994e+02
private const val RA6 = -8.12874355063065934246e+01
private const val RA7 = -9.81432934416914548592e+00
private const val SA1 = 1.96512716674392571292e+01
private const val SA2 = 1.37657754143519042600e+02
private const val SA3 = 4.34565877475229228821e+02
private const val SA4 = 6.45387271733267880336e+02
private const val SA5 = 4.29008140027567833386e+02
private const val SA6 = 1.08635005541779435134e+02
private const val SA7 = 6.57024977031928170135e+00
private const val SA8 = -6.04244152148580987438e-02
private const val RB0 = -9.86494292470009928597e-03
private const val RB1 = -7.99283237680523006574e-01
private const val RB2 = -1.77579549177547519889e+01
private const val RB3 = -1.60636384855821916062e+02
private const val RB4 = -6.37566443368389627722e+02
private const val RB5 = -1.02509513161107724954e+03
private const val RB6 = -4.83519191608651397019e+02
private const val SB1 = 3.03380607434824582924e+01
private const val SB2 = 3.25792512996573918826e+02
private const val SB3 = 1.53672958608443695994e+03
private const val SB4 = 3.19985821950859553908e+03
private const val SB5 = 2.55305040643316442583e+03
private const val SB6 = 4.74528541206955367215e+02
private const val SB7 = -2.24409524465858183362e+01
