package com.hoiekim.turnip.pose

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.colorspace.ColorSpaces
import com.hoiekim.turnip.foundation.CGFloat
import com.hoiekim.turnip.foundation.CGPoint
import com.hoiekim.turnip.foundation.TimeInterval
import com.hoiekim.turnip.trickdetection.TrickWindow
import com.hoiekim.turnip.trickdetection.median
import kotlin.math.abs
import kotlin.math.cbrt
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * A colour in CIE L\*a\*b\* (D65 white), where the distance between two colours follows how different they look
 * rather than how far apart their RGB values are.
 *
 * Built from sRGB components with `LabColor.red(red = …, green = …, blue = …)` (Swift's `init(red:green:blue:)`,
 * which differs from the memberwise init by labels alone) and from a Compose [Color] with `LabColor(color)` (Swift's
 * failable `init?(_: CGColor)`, a top-level factory function beside this class since a constructor can't return
 * null).
 */
data class LabColor(
    /** L\*: 0 is black, 100 white. */
    val lightness: Float,
    /** a\*: negative is green, positive red. */
    val greenRed: Float,
    /** b\*: negative is blue, positive yellow. */
    val blueYellow: Float,
) {
    /**
     * This colour in sRGB, clamped into it where it lies outside: what a swatch or a colour picker shows. Kept by
     * Swift's name (`cgColor`); a Compose [Color] here.
     */
    val cgColor: Color
        get() {
            val curvedY = (lightness + 16) / 116
            val curvedX = curvedY + greenRed / 500
            val curvedZ = curvedY - blueYellow / 200
            val scaledX = whiteX * uncurved(curvedX)
            val scaledY = uncurved(curvedY)
            val scaledZ = whiteZ * uncurved(curvedZ)
            val linearRed = 3.2404542f * scaledX - 1.5371385f * scaledY - 0.4985314f * scaledZ
            val linearGreen = -0.9692660f * scaledX + 1.8760108f * scaledY + 0.0415560f * scaledZ
            val linearBlue = 0.0556434f * scaledX - 0.2040259f * scaledY + 1.0572252f * scaledZ
            return Color(
                red = encoded(linearRed),
                green = encoded(linearGreen),
                blue = encoded(linearBlue),
                alpha = 1f,
                // Extended sRGB, not sRGB: Compose packs an sRGB colour into 8 bits a channel, which moves a Lab
                // colour by more than `ClipFilter`'s distances resolve; the extended space is kept in half floats,
                // closer to the floats a CGColor holds.
                colorSpace = ColorSpaces.ExtendedSrgb,
            )
        }

    /**
     * How different two colours look: the distance between them in L\*a\*b\*, with lightness counting
     * `1 / lightnessWeight` as much as hue. One shirt in shade and in sun, or lit from two sides, differs mostly in
     * lightness.
     */
    fun distance(other: LabColor): Float {
        val lightnessGap = (lightness - other.lightness) / lightnessWeight
        val greenRedGap = greenRed - other.greenRed
        val blueYellowGap = blueYellow - other.blueYellow
        return sqrt(lightnessGap * lightnessGap + greenRedGap * greenRedGap + blueYellowGap * blueYellowGap)
    }

    companion object {
        /** How much less a difference in lightness counts in [distance] than one in hue. */
        const val lightnessWeight: Float = 2f

        /**
         * The colour of sRGB components, each 0...1: Swift's `init(red:green:blue:)`, named after its label because
         * it differs from the primary constructor by labels alone.
         */
        fun red(red: Float, green: Float, blue: Float): LabColor {
            val linearRed = linearized(red)
            val linearGreen = linearized(green)
            val linearBlue = linearized(blue)
            val scaledX = (0.4124564f * linearRed + 0.3575761f * linearGreen + 0.1804375f * linearBlue) / whiteX
            val scaledY = 0.2126729f * linearRed + 0.7151522f * linearGreen + 0.0721750f * linearBlue
            val scaledZ = (0.0193339f * linearRed + 0.1191920f * linearGreen + 0.9503041f * linearBlue) / whiteZ
            val curvedX = curved(scaledX)
            val curvedY = curved(scaledY)
            val curvedZ = curved(scaledZ)
            return LabColor(
                lightness = 116 * curvedY - 16,
                greenRed = 500 * (curvedX - curvedY),
                blueYellow = 200 * (curvedY - curvedZ),
            )
        }

        /**
         * Each channel's median over [colors]: a stripe, a logo or an arm across the chest is outvoted by the shirt
         * around it. `null` for no colours.
         */
        fun median(colors: List<LabColor>): LabColor? {
            if (colors.isEmpty()) return null
            return LabColor(
                lightness = colors.map { it.lightness.toDouble() }.median.toFloat(),
                greenRed = colors.map { it.greenRed.toDouble() }.median.toFloat(),
                blueYellow = colors.map { it.blueYellow.toDouble() }.median.toFloat(),
            )
        }

        // sRGB ↔ XYZ ↔ L*a*b*

        /** The D65 white's X and Z, the sums of the sRGB-to-XYZ matrix's rows; its Y is 1. */
        internal const val whiteX: Float = 0.95047f
        internal const val whiteZ: Float = 1.08883f

        /** (6/29)³, where L\*a\*b\*'s cube root gives way to a straight line near black. */
        private const val linearLimit: Float = 216.0f / 24389.0f

        /** The straight line's slope, (29/3)³. */
        private const val linearSlope: Float = 24389.0f / 27.0f

        internal fun linearized(encoded: Float): Float =
            if (encoded <= 0.04045f) encoded / 12.92f else ((encoded + 0.055f) / 1.055f).pow(2.4f)

        private fun encoded(linear: Float): Float {
            val value = if (linear <= 0.0031308f) 12.92f * linear else 1.055f * linear.pow(1 / 2.4f) - 0.055f
            return value.coerceIn(0f, 1f)
        }

        internal fun curved(ratio: Float): Float =
            if (ratio > linearLimit) cbrt(ratio) else (linearSlope * ratio + 16) / 116

        private fun uncurved(curved: Float): Float {
            val cubed = curved * curved * curved
            return if (cubed > linearLimit) cubed else (116 * curved - 16) / linearSlope
        }
    }
}

/**
 * The colour of [color], converted to sRGB first and clamped into it; `null` when it can't be converted (Swift's
 * failable `init?(_: CGColor)`).
 */
fun LabColor(color: Color): LabColor? {
    val converted = try {
        color.convert(ColorSpaces.ExtendedSrgb)
    } catch (_: IllegalArgumentException) {
        return null
    }
    val components = listOf(converted.red, converted.green, converted.blue)
    if (components.any { it.isNaN() }) return null
    val clamped = components.map { it.coerceIn(0f, 1f) }
    return LabColor.red(red = clamped[0], green = clamped[1], blue = clamped[2])
}

/**
 * One frame of a person to read the colour of their top from: when it is, and where their shoulders and hips are
 * then, normalized like [PoseKeypoint] (display orientation, y down).
 */
data class TorsoSample(
    val timestamp: TimeInterval,
    val leftShoulder: CGPoint,
    val rightShoulder: CGPoint,
    val leftHip: CGPoint,
    val rightHip: CGPoint,
    /** The least confident of the four joints. */
    val confidence: Float,
) {
    /**
     * Hips below shoulders: the person isn't upside down, mid-flip, where the joints run ahead of a blurred body and
     * a reading lands off the clothes.
     */
    val isUpright: Boolean
        get() = leftHip.y + rightHip.y > leftShoulder.y + rightShoulder.y

    /**
     * Where the colour is read: a grid across the torso, kept in from its edges so it lands on the top rather than
     * the arms beside it or the waistband below.
     */
    val readingPoints: List<CGPoint>
        get() = downFractions.flatMap { down ->
            acrossFractions.map { across ->
                val top = point(leftShoulder, rightShoulder, across)
                val bottom = point(leftHip, rightHip, across)
                point(top, bottom, down)
            }
        }

    companion object {
        /** Shoulder to shoulder and hip to hip. */
        private val acrossFractions: List<CGFloat> = listOf(0.2, 0.35, 0.5, 0.65, 0.8)

        /** Shoulders to hips. */
        private val downFractions: List<CGFloat> = listOf(0.15, 0.3, 0.45, 0.6, 0.75)

        private fun point(start: CGPoint, end: CGPoint, fraction: CGFloat): CGPoint =
            CGPoint(x = start.x + (end.x - start.x) * fraction, y = start.y + (end.y - start.y) * fraction)

        /**
         * The frames of [frames] inside [window] to read a person's top from: up to [count] whose whole torso is
         * located, upright ones first and then the surest, each at least [spacing] from the others so one moment of
         * an arm across the chest can't decide the colour. In time order.
         */
        fun picks(
            frames: List<PoseFrameResult>,
            window: TrickWindow,
            count: Int = 2,
            spacing: TimeInterval = 0.5,
        ): List<TorsoSample> {
            val candidates = frames
                .filter { it.timestamp >= window.startTime && it.timestamp <= window.endTime }
                .mapNotNull { TorsoSample(frame = it) }
                .sortedWith { lhs, rhs ->
                    when {
                        lhs.isUpright != rhs.isUpright -> if (lhs.isUpright) -1 else 1
                        lhs.confidence != rhs.confidence -> rhs.confidence.compareTo(lhs.confidence)
                        else -> lhs.timestamp.compareTo(rhs.timestamp)
                    }
                }
            val picked = mutableListOf<TorsoSample>()
            for (candidate in candidates) {
                if (picked.size < count && picked.all { abs(it.timestamp - candidate.timestamp) >= spacing }) {
                    picked.add(candidate)
                }
            }
            return picked.sortedBy { it.timestamp }
        }
    }
}

/**
 * The torso in [frame], or `null` unless all four of its corners are located ([PoseKeypoint.confidenceThreshold]):
 * Swift's failable `TorsoSample(frame:)`.
 */
fun TorsoSample(frame: PoseFrameResult): TorsoSample? {
    fun located(name: String): PoseKeypoint? =
        frame.keypoints.firstOrNull { it.name == name && it.confidence > PoseKeypoint.confidenceThreshold }
    val leftShoulder = located("left_shoulder") ?: return null
    val rightShoulder = located("right_shoulder") ?: return null
    val leftHip = located("left_hip") ?: return null
    val rightHip = located("right_hip") ?: return null
    return TorsoSample(
        timestamp = frame.timestamp,
        leftShoulder = CGPoint(leftShoulder.x.toDouble(), leftShoulder.y.toDouble()),
        rightShoulder = CGPoint(rightShoulder.x.toDouble(), rightShoulder.y.toDouble()),
        leftHip = CGPoint(leftHip.x.toDouble(), leftHip.y.toDouble()),
        rightHip = CGPoint(rightHip.x.toDouble(), rightHip.y.toDouble()),
        confidence = listOf(leftShoulder, rightShoulder, leftHip, rightHip).minOf { it.confidence },
    )
}
