package com.hoiekim.turnip.personalization

import com.hoiekim.turnip.trickmodel.*

// Stubs for the trickmodel part (docs/PORTING.md §7): Personalization/KeepLayer.swift.

data class KeepLayerParameters(val scale: Double, val offset: Double, val weights: List<Double>)

data class PersonalKeepLayer(val modelVersion: String, val parameters: KeepLayerParameters)

fun WindowEmbeddings.keepDecision(layer: PersonalKeepLayer?): ((TrickSegment) -> Boolean?)? = TODO("stub")
