package com.hoiekim.turnip.processing

import com.hoiekim.turnip.personalization.PersonalKeepLayer
import com.hoiekim.turnip.trickmodel.TrickModel

// Stubs for the personalization part (docs/PORTING.md §7): only the members it uses, mirroring the Swift
// declarations. Deleted at merge and replaced by the real port; everything with logic is TODO("stub").

/** Turnip/Processing/ProcessingPipeline.swift (every parameter defaulted; only these two are passed). */
class ProcessingPipeline(
    val loadTrickModel: suspend () -> TrickModel? = TODO("stub"),
    val loadKeepLayer: suspend () -> PersonalKeepLayer? = TODO("stub"),
)
