package com.hoiekim.turnip.settings

import com.hoiekim.turnip.pose.*

/**
 * Whether the camera scores pose live while recording (`docs/LIVE_POSE.md`) or always defers to the
 * post-recording Processing pipeline. Every take already falls back to Processing when live inference doesn't
 * cover it end to end (model still loading, thermal backoff, dropped samples); this setting picks the starting
 * point between "try live first" (the shipped default) and "skip straight to Processing."
 */
enum class AnalysisMode(val rawValue: String) {
    realTime("realTime"),
    offline("offline"),
    ;

    val id: AnalysisMode get() = this

    val label: String
        get() = when (this) {
            realTime -> "Real-time"
            offline -> "Offline"
        }

    companion object {
        fun fromRawValue(rawValue: String): AnalysisMode? = entries.firstOrNull { it.rawValue == rawValue }
    }
}

/**
 * Whose tricks become clips: the person the pose model is surest of in each frame, or everyone it finds, each
 * followed across the take and given clips of their own (`docs/MULTI_PERSON.md`). The app follows everyone on
 * the camera and on Processing alike, and offers no choice; following one person is the pipeline's own default,
 * which the detection evaluation can still score.
 */
enum class PersonMode(val rawValue: String) {
    one("one"),
    everyone("everyone"),
    ;

    companion object {
        fun fromRawValue(rawValue: String): PersonMode? = entries.firstOrNull { it.rawValue == rawValue }
    }
}

/**
 * The app's user-configurable preferences, as a plain value — what [TurnipSettingsStore] persists and hands to
 * code that reads settings off the main thread. Kept separate from the store so defaulting and clamping are pure
 * and directly testable, the same split `VideoFrameSampler.stride` and `LivePoseFrameGate` use for their own math.
 *
 * A value class in the Swift struct's sense: every property is read-only and [copy] makes a changed one. Not a
 * Kotlin `data class`, because [analysisGranularity] is clamped on the way in (Swift's `private(set)`), and a data
 * class's generated `copy` would let an unclamped value past the initializer.
 */
class TurnipSettings(
    analysisMode: AnalysisMode = AnalysisMode.realTime,
    autoAddToAlbum: Boolean = false,
    albumName: String = defaultAlbumName,
    analysisGranularity: Int = defaultGranularity,
    contributesClips: Boolean = false,
    learnsFromClips: Boolean = true,
) {
    val analysisMode: AnalysisMode = analysisMode
    val autoAddToAlbum: Boolean = autoAddToAlbum
    val albumName: String = albumName
    val analysisGranularity: Int = clampedGranularity(analysisGranularity)

    /**
     * Whether a save, Clip List's or Name Clips', contributes the saved, named clips of an analyzed video to the
     * farm (`docs/CONTRIBUTION_DESIGN.md` §3.3). Off by default: contribution is opt-in, and the confirmation
     * sheet still asks once before anything is sent.
     */
    val contributesClips: Boolean = contributesClips

    /**
     * Whether the app keeps a personal layer over the trick model (`docs/PERSONALIZATION_DESIGN.md` §8). On by
     * default: it stays on the device, and with nothing to offer it falls back to the central model.
     */
    val learnsFromClips: Boolean = learnsFromClips

    /**
     * The album to save into, or null for the default behavior (no album — the video lands wherever an ordinary
     * gallery insert lands it). Null also when [autoAddToAlbum] is on but the name is blank, since an empty album
     * title isn't a usable destination.
     */
    val albumDestination: String?
        get() {
            if (!autoAddToAlbum) return null
            val trimmed = albumName.trim()
            return trimmed.ifEmpty { null }
        }

    /** A changed copy; the granularity goes through the same clamp as the initializer's. */
    fun copy(
        analysisMode: AnalysisMode = this.analysisMode,
        autoAddToAlbum: Boolean = this.autoAddToAlbum,
        albumName: String = this.albumName,
        analysisGranularity: Int = this.analysisGranularity,
        contributesClips: Boolean = this.contributesClips,
        learnsFromClips: Boolean = this.learnsFromClips,
    ): TurnipSettings = TurnipSettings(
        analysisMode, autoAddToAlbum, albumName, analysisGranularity, contributesClips, learnsFromClips,
    )

    override fun equals(other: Any?): Boolean = other is TurnipSettings &&
        analysisMode == other.analysisMode &&
        autoAddToAlbum == other.autoAddToAlbum &&
        albumName == other.albumName &&
        analysisGranularity == other.analysisGranularity &&
        contributesClips == other.contributesClips &&
        learnsFromClips == other.learnsFromClips

    override fun hashCode(): Int =
        listOf(analysisMode, autoAddToAlbum, albumName, analysisGranularity, contributesClips, learnsFromClips)
            .hashCode()

    override fun toString(): String = "TurnipSettings(analysisMode=$analysisMode, autoAddToAlbum=$autoAddToAlbum, " +
        "albumName=$albumName, analysisGranularity=$analysisGranularity, contributesClips=$contributesClips, " +
        "learnsFromClips=$learnsFromClips)"

    companion object {
        val granularityRange: IntRange = 1..30
        val defaultGranularity: Int = VideoFrameSampler.targetSamplesPerSecond
        const val defaultAlbumName: String = "Turnip"

        /**
         * Clamps to [granularityRange] so a corrupt or out-of-range stored value, or a future range change, can
         * never hand the sampler or the live frame gate a zero or unbounded rate.
         */
        fun clampedGranularity(value: Int): Int = minOf(maxOf(value, granularityRange.first), granularityRange.last)
    }
}
