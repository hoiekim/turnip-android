package com.hoiekim.turnip.foundation

import java.math.BigInteger

/**
 * Core Media's rational time, kept by name: a frame grid counted in whole multiples of a frame duration
 * (`VideoFrameSampler.compositionFrameDuration`) must stay exact, which seconds in a [Double] can't promise.
 * Android's media APIs speak microseconds; [microseconds] and [fromMicroseconds] convert at the boundary.
 */
data class CMTime(val value: Long, val timescale: Int, val flags: Int = VALID) : Comparable<CMTime> {
    val isValid: Boolean get() = flags and VALID != 0
    val isNumeric: Boolean get() = isValid && flags and (POSITIVE_INFINITY or NEGATIVE_INFINITY or INDEFINITE) == 0
    val isIndefinite: Boolean get() = flags and INDEFINITE != 0
    val isPositiveInfinity: Boolean get() = flags and POSITIVE_INFINITY != 0

    val seconds: Double
        get() = when {
            !isValid || isIndefinite -> Double.NaN
            isPositiveInfinity -> Double.POSITIVE_INFINITY
            flags and NEGATIVE_INFINITY != 0 -> Double.NEGATIVE_INFINITY
            timescale == 0 -> Double.NaN
            else -> value.toDouble() / timescale
        }

    val microseconds: Long get() = rescaled(1_000_000).value

    /** This time on another timescale, rounded half away from zero as `CMTimeConvertScale`'s default. */
    fun convertScale(newTimescale: Int): CMTime = rescaled(newTimescale)

    private fun rescaled(newTimescale: Int): CMTime {
        if (!isNumeric || timescale == newTimescale) return copy(timescale = if (isNumeric) newTimescale else timescale)
        val num = BigInteger.valueOf(value).multiply(BigInteger.valueOf(newTimescale.toLong()))
        val den = BigInteger.valueOf(timescale.toLong())
        val (q, r) = num.divideAndRemainder(den)
        val twice = r.abs().shiftLeft(1)
        val rounded = if (twice >= den.abs()) q + BigInteger.valueOf(num.signum().toLong() * den.signum()) else q
        return CMTime(rounded.toLong(), newTimescale)
    }

    operator fun plus(other: CMTime): CMTime = combine(other) { a, b -> a + b }

    operator fun minus(other: CMTime): CMTime = combine(other) { a, b -> a - b }

    operator fun times(multiplier: Int): CMTime = if (!isNumeric) this else CMTime(value * multiplier, timescale)

    operator fun unaryMinus(): CMTime = if (!isNumeric) this else CMTime(-value, timescale)

    private inline fun combine(other: CMTime, op: (BigInteger, BigInteger) -> BigInteger): CMTime {
        if (!isNumeric) return this
        if (!other.isNumeric) return other
        if (timescale == other.timescale) {
            return CMTime(op(BigInteger.valueOf(value), BigInteger.valueOf(other.value)).toLong(), timescale)
        }
        // A common timescale, as Core Media picks one that holds both exactly when it fits.
        val lcm = lcm(timescale.toLong(), other.timescale.toLong())
        val scale = if (lcm <= Int.MAX_VALUE) lcm.toInt() else maxOf(timescale, other.timescale)
        val a = rescaled(scale)
        val b = other.rescaled(scale)
        return CMTime(op(BigInteger.valueOf(a.value), BigInteger.valueOf(b.value)).toLong(), scale)
    }

    override fun compareTo(other: CMTime): Int {
        if (isNumeric && other.isNumeric) {
            val lhs = BigInteger.valueOf(value).multiply(BigInteger.valueOf(other.timescale.toLong()))
            val rhs = BigInteger.valueOf(other.value).multiply(BigInteger.valueOf(timescale.toLong()))
            return lhs.compareTo(rhs)
        }
        return seconds.compareTo(other.seconds)
    }

    /** Equal when they name the same instant, whatever the timescale, as `CMTimeCompare(…) == 0`. */
    override fun equals(other: Any?): Boolean = other is CMTime && compareTo(other) == 0 && isValid == other.isValid

    override fun hashCode(): Int = seconds.hashCode()

    companion object {
        const val VALID = 1
        const val POSITIVE_INFINITY = 4
        const val NEGATIVE_INFINITY = 8
        const val INDEFINITE = 16

        val zero = CMTime(0, 1)
        val invalid = CMTime(0, 0, 0)
        val indefinite = CMTime(0, 0, VALID or INDEFINITE)
        val positiveInfinity = CMTime(0, 0, VALID or POSITIVE_INFINITY)

        /** `CMTime(seconds:preferredTimescale:)`: rounded to the nearest tick. */
        fun of(seconds: Double, preferredTimescale: Int): CMTime {
            if (seconds.isNaN()) return invalid
            if (seconds.isInfinite()) return if (seconds > 0) positiveInfinity else CMTime(0, 0, VALID or NEGATIVE_INFINITY)
            return CMTime(Math.round(seconds * preferredTimescale), preferredTimescale)
        }

        fun fromMicroseconds(us: Long): CMTime = CMTime(us, 1_000_000)

        fun minimum(a: CMTime, b: CMTime): CMTime = if (a <= b) a else b

        fun maximum(a: CMTime, b: CMTime): CMTime = if (a >= b) a else b

        private fun gcd(a: Long, b: Long): Long = if (b == 0L) kotlin.math.abs(a) else gcd(b, a % b)

        private fun lcm(a: Long, b: Long): Long = a / gcd(a, b) * b
    }
}

/** Core Media's time range: a start and a duration, half-open like `CMTimeRangeContainsTime`. */
data class CMTimeRange(val start: CMTime, val duration: CMTime) {
    val end: CMTime get() = start + duration
    val isEmpty: Boolean get() = duration.value == 0L

    fun containsTime(time: CMTime): Boolean = time >= start && time < end

    fun intersection(other: CMTimeRange): CMTimeRange {
        val s = CMTime.maximum(start, other.start)
        val e = CMTime.minimum(end, other.end)
        return if (e <= s) CMTimeRange(s, CMTime.zero) else CMTimeRange(s, e - s)
    }

    companion object {
        val zero = CMTimeRange(CMTime.zero, CMTime.zero)

        fun fromStartEnd(start: CMTime, end: CMTime) = CMTimeRange(start, end - start)
    }
}
