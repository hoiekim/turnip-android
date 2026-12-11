package com.hoiekim.turnip.settings

import com.hoiekim.turnip.foundation.KeyValueStore

// Stub for the contribution part (docs/PORTING.md §7): Turnip/Settings/TurnipSettingsStore.swift, only the members
// contribution uses. `contributesClips` must be Compose snapshot state in the real port: the outbox observes it
// with `snapshotFlow`, as the Swift outbox subscribes to `$contributesClips`.
class TurnipSettingsStore(defaults: KeyValueStore = KeyValueStore.standard) {
    var contributesClips: Boolean
        get() = TODO("stub")
        set(value) = TODO("stub")

    val hasBeenOfferedContributing: Boolean
        get() = TODO("stub")

    fun recordContributingOffered(): Boolean = TODO("stub")

    companion object {
        val shared: TurnipSettingsStore by lazy { TODO("stub") }
    }
}
