package com.hoiekim.turnip.clipeditor

import com.hoiekim.turnip.foundation.CGFloat
import com.hoiekim.turnip.foundation.CGPoint
import com.hoiekim.turnip.foundation.TimeInterval
import com.hoiekim.turnip.trickdetection.CropRectCalculator
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.DoubleArraySerializer
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max

/**
 * A follow crop's framing at one moment: the source point at the marker's center, and the zoom and turn about it.
 */
@Serializable
data class FollowFraming(
    /** In the displayed (upright) frame's pixels. */
    @Serializable(with = CGPointSerializer::class)
    val center: CGPoint,
    /** Against the clip's crop rect filling the marker — `CropAdjustment.scale`'s meaning. */
    val scale: CGFloat,
    val rotationRadians: Double,
)

/**
 * One moment of a follow crop: the whole crop then — where the video sits under the marker, its zoom and its turn.
 */
@Serializable
data class FollowKeyframe(
    /** Source time, in seconds. */
    val time: TimeInterval,
    /** The crop's center, in the displayed (upright) frame's pixels. */
    @Serializable(with = CGPointSerializer::class)
    val center: CGPoint,
    /** The zoom ([FollowFraming.scale]). */
    val scale: CGFloat = 1.0,
    val rotationRadians: Double = 0.0,
    /**
     * Where Auto follow put this keyframe, and the zoom and turn it gave it; `null` for one the user added. They
     * differ from [center], [scale] and [rotationRadians] once the user has changed it, and removing a changed
     * keyframe returns it to all three.
     */
    @Serializable(with = CGPointSerializer::class)
    val autoCenter: CGPoint? = null,
    val autoScale: CGFloat? = null,
    val autoRotationRadians: Double? = null,
) {
    /** A keyframe at `framing`; marked as Auto follow's when `isAuto`. */
    constructor(time: TimeInterval, framing: FollowFraming, isAuto: Boolean = false) : this(
        time = time,
        center = framing.center,
        scale = framing.scale,
        rotationRadians = framing.rotationRadians,
        autoCenter = if (isAuto) framing.center else null,
        autoScale = if (isAuto) framing.scale else null,
        autoRotationRadians = if (isAuto) framing.rotationRadians else null,
    )

    val framing: FollowFraming get() = FollowFraming(center = center, scale = scale, rotationRadians = rotationRadians)

    /** This keyframe at `framing`'s center, zoom and turn, Auto follow's values kept: Swift's `framing` setter. */
    fun withFraming(framing: FollowFraming): FollowKeyframe =
        copy(center = framing.center, scale = framing.scale, rotationRadians = framing.rotationRadians)

    /** Auto follow's framing for this keyframe; `null` for one the user added. */
    val autoFraming: FollowFraming?
        get() {
            val autoCenter = autoCenter ?: return null
            val autoScale = autoScale ?: return null
            val autoRotationRadians = autoRotationRadians ?: return null
            return FollowFraming(center = autoCenter, scale = autoScale, rotationRadians = autoRotationRadians)
        }

    /**
     * True while the keyframe is exactly what Auto follow wrote — drawn hollow, and replaced by the next Auto
     * follow. A change to its position, zoom or turn fills it.
     */
    val isAutoFollows: Boolean get() = autoFraming == framing
}

/**
 * A crop that moves with the athlete (`docs/DESIGN.md` step 6, "Follow crop in the editor"): a few keyframes, each
 * the crop's center, zoom and turn at one moment. Every frame is a crop of the marker's ratio ([aspectRatio]),
 * zoomed and turned about its moving center.
 *
 * Between keyframes the center's two axes, the zoom (in proportion) and the turn each move on a monotone cubic
 * through all of them ([MonotoneCubic]), which eases out of the first keyframe and into the last and passes through
 * the ones between without stopping; before the first and after the last the crop holds.
 */
@Serializable
data class FollowCrop(
    /** In time order. */
    val keyframes: List<FollowKeyframe>,
    /**
     * Where the crop holds while there are no keyframes: after Reset follow, the frame's own center at the zoom
     * that shows all of it.
     */
    val resting: FollowFraming,
    /**
     * True while this is exactly what Auto follow wrote, so its toggle is on. Any pinch, turn, drag, keyframe
     * change or reshape clears it; a trim and Auto rotate don't.
     */
    val isAutoFollow: Boolean,
    /**
     * The crop's shape, width over height: the editor's marker and the exported clip. A box of this ratio around
     * the clip's crop rect (`ClipEditorViewModel.markerBox`) is what every framing's `scale` is measured against,
     * so reshaping a crop rewrites its framings too (`ClipEditorViewModel.resizeCrop`).
     */
    val aspectRatio: CGFloat = defaultAspectRatio,
) {
    /** The crop's framing over time. */
    val path: FollowPath get() = FollowPath(keyframes = keyframes, resting = resting)

    /**
     * True when every keyframe is still what Auto follow wrote — what lets a trim re-track the window. A follow
     * crop with no keyframes has nothing Auto follow wrote.
     */
    val isUntouchedAutoFollow: Boolean get() = keyframes.isNotEmpty() && keyframes.all { it.isAutoFollows }

    /**
     * This crop with every keyframe and the resting framing turned to `radians`: Auto rotate and Reset rotate.
     * A keyframe Auto follow wrote takes the turn as Auto follow's too, so it stays hollow and a removal keeps
     * the clip's level. Swift's mutating `setRotation(_:)`.
     */
    fun settingRotation(radians: Double): FollowCrop = copy(
        resting = resting.copy(rotationRadians = radians),
        keyframes = keyframes.map { keyframe ->
            keyframe.copy(
                rotationRadians = radians,
                autoRotationRadians = if (keyframe.autoRotationRadians != null) radians else null,
            )
        },
    )

    companion object {
        /** The shape every crop starts in: detection's own, 9:16. */
        val defaultAspectRatio: CGFloat = CropRectCalculator().targetAspectRatio.toDouble()
    }
}

/**
 * The framing a follow crop draws at each moment, built once from its keyframes so a caller sampling every frame
 * doesn't refit the curves per sample.
 */
class FollowPath(keyframes: List<FollowKeyframe>, private val resting: FollowFraming) {
    private val x: MonotoneCubic?
    private val y: MonotoneCubic?

    /** On the scale's logarithm, so equal zoom ratios take equal time: 1× to 2× as long as 2× to 4×. */
    private val logScale: MonotoneCubic?

    /**
     * Unwrapped: the turn moves between the keyframes' own values, a whole turn included, never the shorter way
     * round.
     */
    private val rotation: MonotoneCubic?

    /**
     * The span over which the crop moves: from the first keyframe to the last. Outside it the crop holds. `null`
     * with fewer than two keyframes.
     */
    val movingSpan: ClosedFloatingPointRange<TimeInterval>?

    init {
        // Swift's `sorted` is not guaranteed stable either; knots at one time keep the first (`MonotoneCubic`).
        val sorted = keyframes.sortedBy { it.time }
        val times = sorted.map { it.time }
        fun curve(value: (FollowKeyframe) -> Double): MonotoneCubic? =
            if (sorted.isEmpty()) null else MonotoneCubic(times = times, values = sorted.map(value))
        x = curve { it.center.x }
        y = curve { it.center.y }
        logScale = curve { ln(max(it.scale, java.lang.Double.MIN_NORMAL)) }
        rotation = curve { it.rotationRadians }
        val first = times.firstOrNull()
        val last = times.lastOrNull()
        movingSpan = if (first != null && last != null && last > first) first..last else null
    }

    fun framing(time: TimeInterval): FollowFraming {
        val x = x ?: return resting
        val y = y ?: return resting
        val logScale = logScale ?: return resting
        val rotation = rotation ?: return resting
        return FollowFraming(
            center = CGPoint(x.value(time), y.value(time)),
            scale = exp(logScale.value(time)),
            rotationRadians = rotation.value(time),
        )
    }

    fun center(time: TimeInterval): CGPoint {
        val x = x ?: return resting.center
        val y = y ?: return resting.center
        return CGPoint(x.value(time), y.value(time))
    }
}

/**
 * A monotone cubic Hermite curve through `(time, value)` knots — Fritsch–Carlson's family, with the weighted
 * harmonic mean of the neighbouring slopes as each knot's tangent (the form that stays monotone on uneven spacing).
 * It never swings past a knot: between two knots it stays within their values, and at a knot where the value turns
 * back its speed is zero. Its speed is also zero at the first and last knot, so a crop holding still before and
 * after them eases into and out of the move; with two knots it is the ease-in-out cubic. Before the first knot and
 * after the last it holds that knot's value.
 */
class MonotoneCubic(times: List<Double>, values: List<Double>) {
    private val times: List<Double>
    private val values: List<Double>
    private val tangents: List<Double>

    /** `times` ascending; knots at the same time keep the first. */
    init {
        require(times.size == values.size) { "one value per knot" }
        val knotTimes = mutableListOf<Double>()
        val knotValues = mutableListOf<Double>()
        for ((time, value) in times.zip(values)) {
            val previous = knotTimes.lastOrNull()
            if (previous == null || time > previous) {
                knotTimes.add(time)
                knotValues.add(value)
            }
        }
        this.times = knotTimes
        this.values = knotValues
        tangents = tangents(knotTimes, knotValues)
    }

    fun value(time: Double): Double {
        val first = times.firstOrNull() ?: return 0.0
        val last = times.last()
        if (time <= first) return values[0]
        if (time >= last) return values[values.size - 1]
        // The last knot at or before `time`; binary search, since export samples every frame.
        var low = 0
        var high = times.size - 1
        while (high - low > 1) {
            val middle = (low + high) / 2
            if (times[middle] <= time) low = middle else high = middle
        }
        val span = times[high] - times[low]
        val progress = (time - times[low]) / span
        val squared = progress * progress
        val cubed = squared * progress
        val startWeight = 2 * cubed - 3 * squared + 1
        val startTangentWeight = cubed - 2 * squared + progress
        val endWeight = -2 * cubed + 3 * squared
        val endTangentWeight = cubed - squared
        return startWeight * values[low] + startTangentWeight * span * tangents[low] +
            endWeight * values[high] + endTangentWeight * span * tangents[high]
    }

    private companion object {
        fun tangents(times: List<Double>, values: List<Double>): List<Double> {
            val count = times.size
            if (count <= 2) return List(count) { 0.0 }
            val spans = (0 until count - 1).map { times[it + 1] - times[it] }
            val slopes = (0 until count - 1).map { (values[it + 1] - values[it]) / spans[it] }
            val result = DoubleArray(count)
            for (index in 1 until count - 1) {
                val before = slopes[index - 1]
                val after = slopes[index]
                if (!(before * after > 0)) continue
                val beforeWeight = 2 * spans[index] + spans[index - 1]
                val afterWeight = spans[index] + 2 * spans[index - 1]
                result[index] = (beforeWeight + afterWeight) / (beforeWeight / before + afterWeight / after)
            }
            return result.toList()
        }
    }
}

/**
 * A [CGPoint] as Foundation's `Codable` writes one, an `[x, y]` array, so a follow crop stored in a draft keeps the
 * shape iOS gives it.
 */
object CGPointSerializer : KSerializer<CGPoint> {
    private val delegate = DoubleArraySerializer()

    override val descriptor: SerialDescriptor = SerialDescriptor("com.hoiekim.turnip.CGPoint", delegate.descriptor)

    override fun serialize(encoder: Encoder, value: CGPoint) {
        encoder.encodeSerializableValue(delegate, doubleArrayOf(value.x, value.y))
    }

    override fun deserialize(decoder: Decoder): CGPoint {
        val values = decoder.decodeSerializableValue(delegate)
        require(values.size == 2) { "a point is two numbers" }
        return CGPoint(values[0], values[1])
    }
}
