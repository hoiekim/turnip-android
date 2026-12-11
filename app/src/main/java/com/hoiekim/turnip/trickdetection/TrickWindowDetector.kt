package com.hoiekim.turnip.trickdetection

import com.hoiekim.turnip.foundation.TimeInterval
import kotlinx.serialization.Serializable

/**
 * A detected trick's time range in the source video, in seconds.
 *
 * [endTime] carries the trailing buffer and can therefore sit past the last sampled frame; the pipeline clamps it to
 * the asset's duration before any consumer sees it ([clamped]), and clip trimming clamps it again on the way out. Two
 * windows may overlap where their buffers meet — each is a standalone clip of its own trick, not a partition of the
 * video.
 */
@Serializable
data class TrickWindow(
    val startTime: TimeInterval,
    val endTime: TimeInterval,
) {
    /**
     * This window intersected with `[0, duration]`, or `null` when the intersection is empty. The detector's trailing
     * buffer can leave [endTime] past the asset's duration, and every consumer that reads the window raw then
     * disagrees with the export, which clamps on the way out ([ClipExporter.trimmedRange]): the triage card labels a
     * longer clip than the file that exports. Clamping once at the pipeline boundary makes every consumer see the
     * same window.
     *
     * This deliberately mirrors `trimmedRange`, not `ClipEditorViewModel.clamped(window, duration)`: the editor's
     * clamp keeps a draggable clip at least `minimumClipDuration` long, which is editor UX — the pipeline must not
     * invent length a window never had, so a window with nothing inside the asset is dropped (callers use
     * `mapNotNull`) rather than stretched to a minimum.
     */
    fun clamped(duration: TimeInterval): TrickWindow? {
        val start = maxOf(0.0, startTime)
        val end = minOf(duration, endTime)
        if (!(start < end)) return null
        return TrickWindow(startTime = start, endTime = end)
    }
}

/**
 * One trick the detector found: its window, and how sure the detector is that it is one, 0...1
 * ([TrickWindowDetector.confidence]).
 */
data class DetectedWindow(
    val window: TrickWindow,
    val confidence: Float,
)

/**
 * Peak-detects the motion signal into trick windows (docs/DESIGN.md's pipeline step 5).
 *
 * A trick has to stand out from what the athlete is doing around it, not clear one fixed bar: each sample's speed is
 * divided by the median speed within [baselineHalfWindow] of it, so bouncing on a sprung floor or walking back to the
 * start sets the level a burst is measured against. A burst starts above [entryRatio] and holds while it stays above
 * [exitRatio], which keeps a trick whole through the moments mid-trick that read slower than its peak. Speeds at or
 * below [minimumSpeed] never count as motion, whatever the ratio — a still athlete's keypoint jitter over a near-zero
 * median would otherwise read as a burst.
 *
 * Every duration is in seconds, so the analysis granularity setting changes how finely the signal is sampled and
 * nothing else.
 */
data class TrickWindowDetector(
    val entryRatio: Float = 2f,
    val exitRatio: Float = 1.4f,
    /** Torso lengths per second. */
    val minimumSpeed: Float = 2.5f,
    /**
     * Half-width of the window the baseline is the median speed over. A burst longer than about this raises its own
     * baseline, so a single trick or combo that keeps going for much longer can fall below [entryRatio] partway
     * through.
     */
    val baselineHalfWindow: TimeInterval = 5.0,
    /** Seconds of measured samples a baseline needs inside its window. */
    val minimumBaselineCoverage: TimeInterval = 1.0,
    /** A burst shorter than this is a glitch, not a trick. */
    val minimumSustainedSeconds: TimeInterval = 0.3,
    /** Unbroken quiet needed to call two bursts separate tricks. */
    val minimumQuietSeconds: TimeInterval = 1.0,
    /** Seconds of buffer added before the detected motion starts. */
    val leadingBufferSeconds: TimeInterval = 1.0,
    /**
     * Seconds of buffer added after the detected motion ends. Larger than [leadingBufferSeconds]: the motion signal
     * reads quiet as soon as the athlete slows on landing, which is consistently earlier than the trick visually reads
     * as complete — absorbing the landing and any follow-through still takes another beat. A short trailing buffer
     * cuts clips before the landing lands.
     */
    val trailingBufferSeconds: TimeInterval = 3.0,
) {
    fun detectWindows(samples: List<MotionSample>): List<TrickWindow> = detect(samples).map { it.window }

    /**
     * The trick windows in [samples], in video order, each with how sure the detector is of it ([confidence]).
     */
    fun detect(samples: List<MotionSample>): List<DetectedWindow> {
        val states = states(samples)
        val sustained = runsOfMotion(states).filter { run ->
            samples[run.last].endTime - samples[run.first].startTime >= minimumSustainedSeconds - DURATION_TOLERANCE
        }
        return merging(sustained, states, samples).map { burst ->
            DetectedWindow(
                window = TrickWindow(
                    startTime = maxOf(0.0, samples[burst.first].startTime - leadingBufferSeconds),
                    endTime = samples[burst.last].endTime + trailingBufferSeconds,
                ),
                confidence = confidence(peakSpeed = burst.mapNotNull { samples[it].speed }.maxOrNull() ?: 0f),
            )
        }
    }

    /**
     * How sure the detector is that a burst peaking at [peakSpeed] is a trick: the share of that speed past
     * [minimumSpeed], `1 - minimumSpeed / peakSpeed`. A burst only just past the floor — someone walking off, or
     * gesturing — reads near 0, and the share climbs towards 1 as the peak does: a flip moves the body many torso
     * lengths a second. It ranks clips for Clip List's filter (`docs/UIUX.md` § "Clip List"); it is not a
     * probability, and nothing in detection reads it.
     */
    fun confidence(peakSpeed: Float): Float {
        if (!(peakSpeed > minimumSpeed)) return 0f
        return 1 - minimumSpeed / peakSpeed
    }

    /**
     * A sample with no speed — or no baseline to measure it against — is evidence of neither motion nor rest: it
     * never contributes to the quiet stretch that would split two tricks, and a single unknown inside a burst does
     * not end it — only a second consecutive unknown, or a quiet sample, does.
     */
    private enum class SampleState {
        /** Above [entryRatio]: can start a burst. */
        bursting,

        /** Above [exitRatio]: can continue one. */
        moving,
        quiet,
        unknown,
    }

    private fun states(samples: List<MotionSample>): List<SampleState> {
        val baselines = baselines(samples)
        return samples.zip(baselines) { sample, baseline ->
            val speed = sample.speed ?: return@zip SampleState.unknown
            if (!(speed > minimumSpeed)) return@zip SampleState.quiet
            if (baseline == null) return@zip SampleState.unknown
            val ratio = speed / maxOf(baseline, java.lang.Float.MIN_NORMAL)
            if (ratio > entryRatio) return@zip SampleState.bursting
            if (ratio > exitRatio) SampleState.moving else SampleState.quiet
        }
    }

    /**
     * The median known speed within [baselineHalfWindow] of each sample, by end time; null where the window holds
     * less than [minimumBaselineCoverage] of measured samples.
     */
    private fun baselines(samples: List<MotionSample>): List<Float?> {
        val times = samples.map { it.endTime }
        val required = maxOf(3, (minimumBaselineCoverage / samples.typicalSpacing).roundedAwayFromZero().toInt())
        var lower = 0
        var upper = 0
        return times.map { time ->
            while (times[lower] < time - baselineHalfWindow) lower += 1
            while (upper < times.size && times[upper] <= time + baselineHalfWindow) upper += 1
            val known = samples.subList(lower, upper).mapNotNull { it.speed?.toDouble() }
            if (known.size >= required) known.median.toFloat() else null
        }
    }

    /**
     * A burst opens on a `bursting` sample and runs through `moving` and `bursting` ones. A single unknown sample
     * inside it does not close it: it is one frame pair of missing evidence — pose lost to blur mid-trick, typically —
     * not evidence of rest, and closing at it would split a real trick below the sustained minimum and drop it. A
     * second consecutive unknown, or a quiet sample, closes the burst at its last measured sample.
     */
    private fun runsOfMotion(states: List<SampleState>): List<IntRange> {
        val runs = mutableListOf<IntRange>()
        var start: Int? = null
        var lastMoving = 0
        var bridgedUnknown = false

        for ((index, state) in states.withIndex()) {
            val begin = start
            when {
                state == SampleState.bursting && begin == null -> {
                    start = index
                    lastMoving = index
                }
                (state == SampleState.bursting || state == SampleState.moving) && begin != null -> {
                    lastMoving = index
                    bridgedUnknown = false
                }
                state == SampleState.unknown && begin != null && !bridgedUnknown -> {
                    bridgedUnknown = true
                }
                (state == SampleState.unknown || state == SampleState.quiet) && begin != null -> {
                    runs.add(begin..lastMoving)
                    start = null
                    bridgedUnknown = false
                }
                else -> Unit
            }
        }
        start?.let { runs.add(it..lastMoving) }
        return runs
    }

    private fun merging(
        bursts: List<IntRange>,
        states: List<SampleState>,
        samples: List<MotionSample>,
    ): List<IntRange> {
        val merged = mutableListOf<IntRange>()
        for (burst in bursts) {
            val previous = merged.lastOrNull()
            if (previous == null) {
                merged.add(burst)
                continue
            }
            val between = (previous.last + 1) until burst.first
            if (longestQuietStretch(states, between, samples) >= minimumQuietSeconds - DURATION_TOLERANCE) {
                merged.add(burst)
            } else {
                merged[merged.size - 1] = previous.first..burst.last
            }
        }
        return merged
    }

    /**
     * Measures the longest unbroken quiet stretch rather than the gap between bursts, so motion too short to be its
     * own trick still counts against the separation it sits in.
     */
    private fun longestQuietStretch(
        states: List<SampleState>,
        range: IntRange,
        samples: List<MotionSample>,
    ): TimeInterval {
        var longest = 0.0
        var current = 0.0
        for (index in range) {
            if (states[index] == SampleState.quiet) {
                current += samples[index].endTime - samples[index].startTime
                longest = maxOf(longest, current)
            } else {
                current = 0.0
            }
        }
        return longest
    }

    private companion object {
        /** Durations are compared with this much slack: ten 0.1 s samples sum to just under 1 s. */
        const val DURATION_TOLERANCE: TimeInterval = 1e-6
    }
}
