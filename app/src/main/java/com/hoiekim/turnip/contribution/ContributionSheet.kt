package com.hoiekim.turnip.contribution

/**
 * The contribution sheet's static helpers, which its tests call; the composable itself comes with the screens that
 * show it.
 */
object ContributionSheet {
    /**
     * Confirm needs a session, something to send, and the 16-or-older confirmation: the farm takes contributions only
     * from people who are 16 or older (`docs/CONTRIBUTION_DESIGN.md` §3.3).
     */
    fun canConfirm(isSignedIn: Boolean, plan: ContributionPlan, confirmsAge: Boolean): Boolean =
        isSignedIn && plan.source != null && confirmsAge
}
