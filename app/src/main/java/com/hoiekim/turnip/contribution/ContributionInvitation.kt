package com.hoiekim.turnip.contribution

import com.hoiekim.turnip.settings.TurnipSettingsStore

/**
 * The one save that offers contributing to someone who hasn't found Settings' Contribute named clips switch
 * (`docs/CONTRIBUTION_DESIGN.md` §3.3): the contribution sheet opens on "Help improve Turnip?" before its
 * agreement. Offered once per install, and only where contributing is offered at all ([ContributionRegion]). A
 * user who changed the switch in Settings has already been offered it
 * (`TurnipSettingsStore.hasBeenOfferedContributing`).
 */
object ContributionInvitation {
    /**
     * Whether this save offers contributing, recording the offer when it does: true once, and never where
     * contributing isn't offered. The save decides first whether its clips could be contributed at all
     * (`ClipListViewModel.saveClips`), so a save with nothing to send doesn't use the offer up. Main thread.
     */
    suspend fun offerOnce(
        settings: TurnipSettingsStore = TurnipSettingsStore.shared,
        availability: suspend () -> ContributionRegion.Availability = { ContributionRegion.currentAvailability() },
    ): Boolean {
        if (settings.hasBeenOfferedContributing || availability() != ContributionRegion.Availability.available) {
            return false
        }
        return settings.recordContributingOffered()
    }
}
