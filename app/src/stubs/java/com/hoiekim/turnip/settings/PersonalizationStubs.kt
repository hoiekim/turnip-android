package com.hoiekim.turnip.settings

import com.hoiekim.turnip.foundation.KeyValueStore

// Stubs for the personalization part (docs/PORTING.md §7): only the members it uses, mirroring the Swift
// declarations. Deleted at merge and replaced by the real port; everything with logic is TODO("stub").

/** Turnip/Settings/TurnipSettingsStore.swift (`@MainActor final class TurnipSettingsStore: ObservableObject`). */
class TurnipSettingsStore(defaults: KeyValueStore = KeyValueStore.standard) {
    var learnsFromClips: Boolean
        get() = TODO("stub")
        set(value) = TODO("stub")

    companion object {
        val shared: TurnipSettingsStore get() = TODO("stub")
    }
}

/** Turnip/Settings/TurnipSettings.swift (every parameter defaulted). */
class TurnipSettings
