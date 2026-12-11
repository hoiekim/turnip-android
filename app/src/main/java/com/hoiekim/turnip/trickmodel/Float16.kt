package com.hoiekim.turnip.trickmodel

import kotlin.math.abs

/**
 * IEEE 754 binary16, the precision turnip-ml's export runs most of the trick model in (`FP16ComputePrecision`):
 * conversion from float32 rounding to nearest, ties to even, as a cast to fp16 does on Apple hardware, and back,
 * which is exact. [MLProgram] rounds every value an fp16-typed op produces through [round], so its results track
 * Core ML's fp16 run rather than float32 math. Written out because `Float.floatToFloat16` (Java 20) isn't on every
 * Android release and `android.util.Half` isn't on the JVM the unit tests run on.
 */
internal object Float16 {
    /** [value] as the nearest binary16 value, back in float32. */
    fun round(value: Float): Float = toFloat(fromFloat(value))

    /** The binary16 bit pattern nearest [value] (ties to even), in the low 16 bits. */
    fun fromFloat(value: Float): Int {
        val bits = value.toRawBits()
        val sign = (bits ushr 16) and 0x8000
        if (value.isNaN()) {
            // A quiet NaN keeping the sign and the payload's high bits.
            return sign or 0x7e00 or ((bits ushr 13) and 0x03ff)
        }
        val magnitude = abs(value)
        // binary16's largest finite value is 65504; from half an ulp above it, the value rounds to infinity.
        if (magnitude >= 65520f) return sign or 0x7c00
        // Half the smallest subnormal (2^-24) and below round to zero, ties included (even is zero).
        if (magnitude <= MIN_SUBNORMAL_HALF) return sign
        var exponent = Math.getExponent(value)
        var shift = 13
        var significand = bits and 0x007f_ffff
        if (exponent < -14) {
            // A binary16 subnormal: the implicit bit joins the significand and the extra shift keeps the scale.
            shift += -14 - exponent
            exponent = -15
            significand = significand or 0x0080_0000
        }
        var truncated = significand ushr shift
        val lsb = significand and (1 shl shift)
        val roundBit = significand and (1 shl (shift - 1))
        val sticky = significand and ((1 shl (shift - 1)) - 1)
        if (roundBit != 0 && (lsb or sticky) != 0) truncated++
        // A carry out of the significand lands in the exponent, which is how rounding up across a binade works.
        return sign or (((exponent + 15) shl 10) + truncated)
    }

    /** The float32 value of the binary16 bit pattern [bits] (low 16 bits). */
    fun toFloat(bits: Int): Float {
        val sign = if (bits and 0x8000 != 0) -1f else 1f
        val exponent = (bits ushr 10) and 0x1f
        val significand = bits and 0x03ff
        return when (exponent) {
            0 -> sign * significand * SUBNORMAL_UNIT
            0x1f -> if (significand == 0) sign * Float.POSITIVE_INFINITY else Float.NaN
            else -> Float.fromBits(((bits and 0x8000) shl 16) or ((exponent - 15 + 127) shl 23) or (significand shl 13))
        }
    }

    /** 2^-24, the smallest binary16 subnormal. */
    private val SUBNORMAL_UNIT = Math.scalb(1f, -24)

    /** 2^-25. */
    private val MIN_SUBNORMAL_HALF = Math.scalb(1f, -25)
}
