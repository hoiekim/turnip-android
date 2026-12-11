package com.hoiekim.turnip.trickmodel

// Stub for the contribution part (docs/PORTING.md §7): Turnip/TrickModel/TrickProposals.swift, only the members
// contribution uses.
data class ModelProposal(
    val modelVersion: String,
    val suggestedNames: List<String>,
    val belowBarNames: List<String> = emptyList(),
    val suggestionsWithheld: Boolean,
)
