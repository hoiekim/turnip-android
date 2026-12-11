package com.hoiekim.turnip.settings

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.hoiekim.turnip.foundation.KeyValueStore

/**
 * Persists [TurnipSettings] to the app's [KeyValueStore] (`UserDefaults` on iOS, under the same keys), the standard
 * mechanism for a handful of small preference values rather than a bespoke file format. Also keeps one flag that
 * is not a preference: whether contributing has been offered ([hasBeenOfferedContributing]).
 *
 * Compose state, read on the main thread, so `SettingsView` binds straight to its properties. Every other consumer
 * (`CameraCaptureViewModel`, the Home/Processing wiring, `ClipListViewModel`) is on the main thread at the point it
 * needs a setting — arming a recording, starting a pipeline run, saving a clip are all user-driven — so they read
 * [current] there and pass the plain [TurnipSettings] value down instead of holding a reference to this store.
 *
 * [defaults] is injectable so tests exercise a real round trip against an isolated store rather than the app's
 * shared one.
 */
class TurnipSettingsStore(private val defaults: KeyValueStore = KeyValueStore.standard) {
    private object Key {
        const val analysisMode = "settings.analysisMode"
        const val autoAddToAlbum = "settings.autoAddToAlbum"
        const val albumName = "settings.albumName"
        const val analysisGranularity = "settings.analysisGranularity"
        const val contributesClips = "settings.contributesClips"
        const val learnsFromClips = "settings.learnsFromClips"
        const val hasBeenOfferedContributing = "settings.hasBeenOfferedContributing"
    }

    private val loaded = TurnipSettings(
        analysisMode = defaults.getString(Key.analysisMode)?.let(AnalysisMode::fromRawValue) ?: AnalysisMode.realTime,
        autoAddToAlbum = defaults.getBoolean(Key.autoAddToAlbum) ?: false,
        albumName = defaults.getString(Key.albumName) ?: TurnipSettings.defaultAlbumName,
        analysisGranularity = defaults.getInt(Key.analysisGranularity) ?: TurnipSettings.defaultGranularity,
        contributesClips = defaults.getBoolean(Key.contributesClips) ?: false,
        learnsFromClips = defaults.getBoolean(Key.learnsFromClips) ?: true,
    )

    private var analysisModeState by mutableStateOf(loaded.analysisMode)
    private var autoAddToAlbumState by mutableStateOf(loaded.autoAddToAlbum)
    private var albumNameState by mutableStateOf(loaded.albumName)
    private var analysisGranularityState by mutableStateOf(loaded.analysisGranularity)
    private var contributesClipsState by mutableStateOf(loaded.contributesClips)
    private var learnsFromClipsState by mutableStateOf(loaded.learnsFromClips)

    var analysisMode: AnalysisMode
        get() = analysisModeState
        set(value) {
            analysisModeState = value
            defaults.putString(Key.analysisMode, value.rawValue)
        }

    var autoAddToAlbum: Boolean
        get() = autoAddToAlbumState
        set(value) {
            autoAddToAlbumState = value
            defaults.putBoolean(Key.autoAddToAlbum, value)
        }

    var albumName: String
        get() = albumNameState
        set(value) {
            albumNameState = value
            defaults.putString(Key.albumName, value)
        }

    /** Set through [setAnalysisGranularity], which clamps. */
    val analysisGranularity: Int get() = analysisGranularityState

    var contributesClips: Boolean
        get() = contributesClipsState
        set(value) {
            val oldValue = contributesClipsState
            contributesClipsState = value
            defaults.putBoolean(Key.contributesClips, value)
            if (value != oldValue) recordContributingOffered()
        }

    var learnsFromClips: Boolean
        get() = learnsFromClipsState
        set(value) {
            learnsFromClipsState = value
            defaults.putBoolean(Key.learnsFromClips, value)
        }

    /**
     * Whether contributing has been offered: by the one save that offers it (`ContributionInvitation`), or by
     * Settings. Any change to Contribute named clips counts, since the switch only ever starts moving by being
     * turned on there or by agreeing to that offer. Once true, no save offers it again. Not a preference, so not
     * in [TurnipSettings], and not observed state.
     */
    var hasBeenOfferedContributing: Boolean = defaults.getBoolean(Key.hasBeenOfferedContributing) ?: false
        private set(value) {
            field = value
            defaults.putBoolean(Key.hasBeenOfferedContributing, value)
        }

    /**
     * Records that contributing has been offered. False when it already had been, so of two callers only one sees
     * the offer as its own.
     */
    fun recordContributingOffered(): Boolean {
        if (hasBeenOfferedContributing) return false
        hasBeenOfferedContributing = true
        return true
    }

    /**
     * The Settings screen's stepper goes through this rather than a plain setter, so an out-of-range value (a bug
     * in a future control, or a raced write) can never reach storage unclamped.
     */
    fun setAnalysisGranularity(value: Int) {
        val clamped = TurnipSettings.clampedGranularity(value)
        if (clamped == analysisGranularityState) return
        analysisGranularityState = clamped
        defaults.putInt(Key.analysisGranularity, clamped)
    }

    /**
     * A plain snapshot for a call site that isn't binding to individual properties — read once at the point a
     * setting takes effect (Record tap, pipeline start, gallery save) rather than held onto, so a mid-session
     * change is picked up by the next action instead of needing every reader to also observe this store.
     */
    val current: TurnipSettings
        get() = TurnipSettings(
            analysisMode = analysisMode,
            autoAddToAlbum = autoAddToAlbum,
            albumName = albumName,
            analysisGranularity = analysisGranularity,
            contributesClips = contributesClips,
            learnsFromClips = learnsFromClips,
        )

    companion object {
        val shared: TurnipSettingsStore by lazy { TurnipSettingsStore() }
    }
}
