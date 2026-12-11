package com.hoiekim.turnip.clipeditor

import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import com.hoiekim.turnip.foundation.CGSize
import com.hoiekim.turnip.foundation.CMTime
import com.hoiekim.turnip.foundation.TimeInterval
import com.hoiekim.turnip.trickdetection.TrickWindow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The camera's roll over a clip window, read off the picture itself: the tilt of the horizon found in frames sampled
 * across the window, and the one rotation that levels it (`docs/UIUX.md` § "Clip Detail / Editor", Auto rotate). The
 * fallback for a video with no `RollTrack` (every imported one): the horizon in the image stands in for the roll —
 * right on sky-over-ground, a guess in a gym (`ClipLeveler` prefers the roll track). The roll can drift during a
 * clip; the leveling rotation cancels the mean tilt over the window.
 *
 * Angles here are in the editor's screen convention — `CropAdjustment.rotationRadians`'s space, y down, a positive
 * angle turning clockwise — so a tilt converts to a rotation by negation and nothing else. A horizon whose right end
 * sits lower on screen reads positive (`HorizonLevelerTests` pins this on synthetic frames).
 *
 * Android has no counterpart of Vision's horizon request, so the horizon is our own estimate ([horizonTilt]): the
 * longest strong straight edge within [maximumTilt] of level, found on a downscaled luminance image by a Hough vote
 * over its edges and then fitted to sub-pixel edge positions column by column.
 *
 * The suspending functions never run on their caller's thread: the frame decode and the estimate stay on
 * `Dispatchers.Default`, and only angles come back.
 */
object HorizonLeveler {
    /**
     * How many frames are sampled across the window. The horizon moves slowly next to the athlete, so a handful of
     * frames averages the drift; each one is a seek and a decode.
     */
    const val sampleCount = 8

    /**
     * Decoded-frame bound: the horizon is a whole-frame feature, so a small decode finds it as well as a
     * native-resolution one, in a fraction of the time and memory.
     */
    val maximumSampleSize = CGSize(640.0, 640.0)

    /**
     * Seek tolerance per sample, as on iOS: a frame near the sample time is as good as the exact one for a horizon.
     * `MediaMetadataRetriever` takes no tolerance — it seeks to the exact frame (`OPTION_CLOSEST`) or to a sync frame
     * that may lie a whole group of pictures away, outside the window — so the decode here is exact and this bound
     * documents what the sampling allows.
     */
    val seekTolerance: CMTime = CMTime.of(0.25, 600)

    /**
     * The rotation that levels the window's horizon, or `null` when no sampled frame shows one the detector finds
     * (an indoor clip, a frame filled by the athlete). Throws only on cancellation; an undecodable sample is skipped.
     */
    suspend fun levelingRotation(asset: String, window: TrickWindow): Double? =
        levelingRotation(horizonTilts(asset, window))

    /**
     * The per-frame horizon tilts across `window`, one per sampled frame the detector found a horizon in, in the
     * screen convention. Frames are decoded in display orientation (`MediaMetadataRetriever` applies the track's
     * rotation): the tilt has to be measured in the space the editor rotates in, and a portrait recording is stored
     * on its side.
     */
    suspend fun horizonTilts(asset: String, window: TrickWindow): List<Double> = withContext(Dispatchers.Default) {
        val tilts = mutableListOf<Double>()
        val retriever = MediaMetadataRetriever()
        try {
            val opened = runCatching { retriever.setAssetSource(asset) }.isSuccess
            for (time in sampleTimes(window)) {
                currentCoroutineContext().ensureActive()
                if (!opened) continue
                val sampleTime = CMTime.of(time, 600)
                val image = runCatching {
                    retriever.getScaledFrameAtTime(
                        sampleTime.microseconds,
                        MediaMetadataRetriever.OPTION_CLOSEST,
                        maximumSampleSize.width.toInt(),
                        maximumSampleSize.height.toInt(),
                    )
                }.getOrNull() ?: continue
                val tilt = horizonTilt(image)
                image.recycle()
                if (tilt != null) {
                    tilts.add(tilt)
                }
            }
        } finally {
            runCatching { retriever.release() }
        }
        tilts
    }

    /**
     * `count` times spread evenly across `window`: the midpoints of `count` equal sub-ranges, so the samples sit inside
     * the clip rather than on its edges, where the seek tolerance could reach a frame outside the window.
     */
    fun sampleTimes(window: TrickWindow, count: Int = sampleCount): List<TimeInterval> {
        val length = window.endTime - window.startTime
        if (!(count > 0 && length > 0)) return emptyList()
        return (0 until count).map { index -> window.startTime + length * (index.toDouble() + 0.5) / count.toDouble() }
    }

    /** The tilt of the horizon in `image`, in the screen convention, or `null` when the detector finds none. */
    fun horizonTilt(image: Bitmap): Double? {
        val width = image.width
        val height = image.height
        if (width <= 0 || height <= 0) return null
        val pixels = IntArray(width * height)
        image.getPixels(pixels, 0, width, 0, 0, width, height)
        return horizonTilt(pixels, width, height)
    }

    /**
     * The tilt of the horizon in an image of `width`×`height` pixels, `pixels` row by row from the top as
     * `0xAARRGGBB` (`Bitmap.getPixels`'s layout), in the screen convention; `null` when the detector finds none.
     *
     * Unlike Vision, which reports no horizon for one already level, a level horizon reads as a tilt near zero:
     * it counts toward the mean as the level frame it is.
     *
     * The image is box-averaged down to [analysisDimension] on its long side and turned to luminance; Sobel gradients
     * pick out its edges. Each edge pixel whose gradient points within [maximumTilt] of vertical votes, weighted by
     * its strength, for the lines through it at angles near its own edge's, and the strongest line wins. It counts as
     * a horizon only if strong edges lie along it across at least [minimumCoverage] of the image's width — a short
     * edge is a ledge or a limb, not the horizon. Its tilt is then fitted by least squares to the edge's sub-pixel
     * position in each column near the line, dropping columns where something else crosses it.
     */
    fun horizonTilt(pixels: IntArray, width: Int, height: Int): Double? {
        if (width < 8 || height < 8 || pixels.size < width * height) return null
        val factor = max(1, ceil(max(width, height).toDouble() / analysisDimension).toInt())
        val w = width / factor
        val h = height / factor
        if (w < 8 || h < 8) return null
        val luminance = DoubleArray(w * h)
        for (y in 0 until h) {
            for (x in 0 until w) {
                var sum = 0.0
                for (dy in 0 until factor) {
                    val row = (y * factor + dy) * width
                    for (dx in 0 until factor) {
                        val argb = pixels[row + x * factor + dx]
                        val red = (argb shr 16) and 0xFF
                        val green = (argb shr 8) and 0xFF
                        val blue = argb and 0xFF
                        sum += 0.299 * red + 0.587 * green + 0.114 * blue
                    }
                }
                luminance[y * w + x] = sum / (factor * factor)
            }
        }

        // Sobel gradients on the interior; the border stays zero.
        val gx = DoubleArray(w * h)
        val gy = DoubleArray(w * h)
        val magnitude = DoubleArray(w * h)
        var total = 0.0
        var counted = 0
        for (y in 1 until h - 1) {
            for (x in 1 until w - 1) {
                fun at(dx: Int, dy: Int) = luminance[(y + dy) * w + x + dx]
                val horizontal = (at(1, -1) + 2 * at(1, 0) + at(1, 1)) - (at(-1, -1) + 2 * at(-1, 0) + at(-1, 1))
                val vertical = (at(-1, 1) + 2 * at(0, 1) + at(1, 1)) - (at(-1, -1) + 2 * at(0, -1) + at(1, -1))
                val index = y * w + x
                gx[index] = horizontal
                gy[index] = vertical
                magnitude[index] = sqrt(horizontal * horizontal + vertical * vertical)
                total += magnitude[index]
                counted++
            }
        }
        val threshold = max(minimumEdgeStrength, 2 * total / max(counted, 1))

        // The Hough vote: a line at tilt θ is the points with ρ = −x·sin θ + y·cos θ.
        val angleCount = (2 * maximumTilt / angleStep).roundToInt() + 1
        fun angle(bin: Int) = -maximumTilt + bin * angleStep
        val sines = DoubleArray(angleCount) { sin(angle(it)) }
        val cosines = DoubleArray(angleCount) { cos(angle(it)) }
        val rhoOffset = w
        val rhoCount = w + h + 2
        val votes = DoubleArray(angleCount * rhoCount)
        val spread = (voteSpread / angleStep).roundToInt()
        for (y in 1 until h - 1) {
            for (x in 1 until w - 1) {
                val index = y * w + x
                if (magnitude[index] < threshold || gy[index] == 0.0) continue
                // The edge runs across its gradient: a gradient (−sin θ, cos θ) is an edge at tilt θ.
                val edgeTilt = atan(-gx[index] / gy[index])
                if (abs(edgeTilt) > maximumTilt + voteSpread) continue
                val center = ((edgeTilt + maximumTilt) / angleStep).roundToInt()
                for (bin in max(0, center - spread)..min(angleCount - 1, center + spread)) {
                    val rho = (-x * sines[bin] + y * cosines[bin]).roundToInt() + rhoOffset
                    if (rho in 0 until rhoCount) votes[bin * rhoCount + rho] += magnitude[index]
                }
            }
        }
        var best = -1
        for (index in votes.indices) {
            if (votes[index] > 0 && (best < 0 || votes[index] > votes[best])) best = index
        }
        if (best < 0) return null
        val bestAngle = angle(best / rhoCount)
        val bestRho = (best % rhoCount - rhoOffset).toDouble()
        val sine = sin(bestAngle)
        val cosine = cos(bestAngle)

        // The edge's sub-pixel row in each column near the line, by its strength across the line.
        val xs = mutableListOf<Double>()
        val ys = mutableListOf<Double>()
        for (x in 1 until w - 1) {
            val lineY = (bestRho + x * sine) / cosine
            val nearest = lineY.roundToInt()
            var peakRow = -1
            var peak = 0.0
            fun across(row: Int): Double {
                val index = row * w + x
                return abs(-gx[index] * sine + gy[index] * cosine)
            }
            for (row in max(1, nearest - searchBand)..min(h - 2, nearest + searchBand)) {
                val strength = across(row)
                if (strength > peak) {
                    peak = strength
                    peakRow = row
                }
            }
            if (peakRow < 0 || peak < threshold) continue
            var offset = 0.0
            if (peakRow > 1 && peakRow < h - 2) {
                val above = across(peakRow - 1)
                val below = across(peakRow + 1)
                val curvature = above - 2 * peak + below
                if (curvature < 0) offset = min(max((above - below) / (2 * curvature), -0.5), 0.5)
            }
            xs.add(x.toDouble())
            ys.add(peakRow + offset)
        }
        val required = minimumCoverage * (w - 2)
        if (xs.size < required) return null

        // Least squares, twice dropping columns that sit off the fit.
        var keep = BooleanArray(xs.size) { true }
        var slope = 0.0
        for (pass in 0..2) {
            val fit = fitLine(xs, ys, keep) ?: return null
            slope = fit.second
            if (pass == 2) break
            val residuals = xs.indices.map { abs(ys[it] - (fit.first + fit.second * xs[it])) }
            val kept = xs.indices.filter { keep[it] }
            val rms = sqrt(kept.sumOf { residuals[it] * residuals[it] } / kept.size)
            val limit = max(outlierFloor, 2.5 * rms)
            keep = BooleanArray(xs.size) { residuals[it] <= limit }
            if (keep.count { it } < required) return null
        }
        val tilt = atan(slope)
        return if (abs(tilt) <= maximumTilt + voteSpread) tilt else null
    }

    /**
     * The rotation that cancels the mean of `tilts`: a horizon tilted clockwise on screen levels under a
     * counterclockwise turn of the same size. A plain mean — a clip's roll stays within a few degrees of level, far
     * from the ±90° wrap where a line's angle would need circular averaging. `null` for no tilts.
     */
    fun levelingRotation(tilts: List<Double>): Double? {
        if (tilts.isEmpty()) return null
        return -(tilts.fold(0.0) { sum, tilt -> sum + tilt } / tilts.size.toDouble())
    }

    /**
     * The steepest horizon the detector reads, either way: a handheld clip's roll lives within a few degrees of
     * level, and a steeper straight edge is far more often a ramp, a rail or a roofline than the horizon.
     */
    const val maximumTilt: Double = PI / 9

    /** The analysis image's long side, in pixels. */
    private const val analysisDimension = 320

    /** The Hough vote's angle resolution: a quarter of a degree. */
    private const val angleStep: Double = PI / 720

    /** How far either side of its own edge's angle an edge pixel votes: two degrees. */
    private const val voteSpread: Double = PI / 90

    /** The weakest Sobel response that counts as an edge, in luminance levels. */
    private const val minimumEdgeStrength = 24.0

    /** The fraction of the image's width a horizon's edge has to run along. */
    private const val minimumCoverage = 0.5

    /** How many rows either side of the voted line a column's edge is looked for in. */
    private const val searchBand = 3

    /** The residual, in analysis pixels, below which a column always counts as on the line. */
    private const val outlierFloor = 1.0

    /** The intercept and slope of the least-squares line `y = a + b·x` through the kept points. */
    private fun fitLine(xs: List<Double>, ys: List<Double>, keep: BooleanArray): Pair<Double, Double>? {
        var count = 0
        var sumX = 0.0
        var sumY = 0.0
        for (index in xs.indices) {
            if (!keep[index]) continue
            count++
            sumX += xs[index]
            sumY += ys[index]
        }
        if (count < 2) return null
        val meanX = sumX / count
        val meanY = sumY / count
        var covariance = 0.0
        var variance = 0.0
        for (index in xs.indices) {
            if (!keep[index]) continue
            covariance += (xs[index] - meanX) * (ys[index] - meanY)
            variance += (xs[index] - meanX) * (xs[index] - meanX)
        }
        if (!(variance > 0)) return null
        val slope = covariance / variance
        return Pair(meanY - slope * meanX, slope)
    }
}
