package com.hoiekim.turnip.settings

import com.hoiekim.turnip.foundation.KeyValueStore

// Stubs for the cliplist part (docs/PORTING.md §7): deleted at merge, replaced by the real port.

data class TurnipSettings(
    val autoAddToAlbum: Boolean = false,
    val albumName: String = defaultAlbumName,
    val contributesClips: Boolean = false,
    val learnsFromClips: Boolean = true,
) {
    val albumDestination: String? get() = TODO("stub")

    companion object {
        const val defaultAlbumName = "Turnip"
    }
}

class TurnipSettingsStore(defaults: KeyValueStore = KeyValueStore.standard) {
    var contributesClips: Boolean
        get() = TODO("stub")
        set(@Suppress("UNUSED_PARAMETER") value) = TODO("stub")

    val hasBeenOfferedContributing: Boolean get() = TODO("stub")

    val current: TurnipSettings get() = TODO("stub")

    companion object {
        val shared: TurnipSettingsStore get() = TODO("stub")
    }
}
