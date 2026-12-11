package com.hoiekim.turnip.modelupdates

// Stubs for the personalization part (docs/PORTING.md §7): only the members it uses, mirroring the Swift
// declarations. Deleted at merge and replaced by the real port; everything with logic is TODO("stub").

/** Turnip/ModelUpdates/ModelVersion.swift */
data class ModelVersion(val rawValue: String)

/** Turnip/ModelUpdates/ModelUpdateStore.swift */
class ModelUpdateStore private constructor() {
    fun activeModel(): StagedModel? = TODO("stub")

    class StagedModel private constructor() {
        val version: ModelVersion get() = TODO("stub")
    }

    companion object {
        val production: ModelUpdateStore? get() = TODO("stub")
    }
}
