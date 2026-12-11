package com.hoiekim.turnip.contribution

/**
 * Settings' Contribution section (`docs/CONTRIBUTION_DESIGN.md` §3.3, §5.4): the Contribute named clips switch, what
 * is still waiting to send, then Sign in with Google, sign out, and deleting the farm account with every
 * contribution. Shown only when the build points at a farm. Where contributing isn't offered (`ContributionRegion`),
 * the switch and sign-in are hidden, and an account already signed in can still sign out or be deleted.
 *
 * The static helpers the section's tests call; the composable itself comes with the Settings screen.
 */
object FarmAccountSection {
    /** The one way to delete the account, which deletes every contribution with it. */
    const val deletionTitle = "Delete My Account"

    /**
     * What is waiting, and what it waits for: a sign-in, or an agreement the farm asked for again
     * (`CONSENT_REQUIRED`), which the next save's contribution sheet asks for.
     */
    fun waitingMessage(count: Int, isSignedIn: Boolean, hasConsented: Boolean): String {
        val waiting = if (count == 1) "1 clip waiting to send." else "$count clips waiting to send."
        if (!isSignedIn) return "$waiting Sign in to finish."
        if (!hasConsented) return "$waiting ${ContributionDisclosure.agreeToFinish}"
        return waiting
    }
}

/**
 * The words the farm requires at contribution consent and again at account deletion (`BACKEND_DESIGN.md` §7.1), kept
 * in one place so the two can't drift apart.
 */
object ContributionDisclosure {
    const val payload = "Sends pose keypoints, the clip's start and end, and its trick names. " +
        "Your video never leaves this phone."
    const val linkWindow = "Contributions stay linked to your account until you delete it, or until it goes 24 months " +
        "without use."

    /**
     * Keeps "trained" where the rest of the contribution copy says "improve": it states what deletion can't undo,
     * models that already exist, rather than inviting any training (`CONTRIBUTION_DESIGN.md` §3.3).
     */
    const val deletionReach = "Deleting your account deletes all your contributions. Models already trained on them " +
        "stay as they are. Backups of the farm keep deleted data for up to 30 days."

    /** Labels come only from the vocabulary (`BACKEND_DESIGN.md` §1.2.25). */
    const val newNames = "Only trick names in Turnip's shared vocabulary go with a clip. A new name is sent on its " +
        "own, without the clip, as a suggestion to add to the vocabulary."
    const val consent = "Only clips marked as you are contributed. Clips marked as someone else stay on this phone."
    const val ongoing = "You're only asked this once. After you agree, the named clips of you in each video you save " +
        "are sent in the background without asking again. Turn off Contribute named clips in Settings to stop."
    const val unavailableHere = "Contributing clips isn't available in your country or region."

    /**
     * Android's counterpart of iOS's App Store account requirement: no country or region could be read off this
     * phone (`ContributionRegion.Availability.needsRegion`).
     */
    const val needsRegion = "Contributing clips needs a country or region set on this phone."

    /** Why contributing isn't offered, for Settings' footer. */
    fun unavailable(availability: ContributionRegion.Availability): String =
        if (availability == ContributionRegion.Availability.needsRegion) needsRegion else unavailableHere

    const val agreeToFinish = "Your next save asks you to agree to the contribution terms, then they send."
    const val ageConfirmation = "I'm 16 or older"
    const val ageRequirement = "You need to be 16 or older to contribute clips."
    const val contributeSwitch = "With Contribute named clips on, your first save asks before anything is sent. " +
        "After you agree, each save sends its named clips in the background, and an interrupted upload picks up " +
        "again by itself. Turning this off cancels what's still waiting."
    const val accountFooter = "Signing in lets you contribute named clips to help improve Turnip's trick detection. " +
        "Nothing else in the app needs an account."
    val accountDeletion: String
        get() = "$linkWindow $deletionReach"

    /**
     * What deletion reaches: every contribution, including ones this phone holds no key for, which the farm deletes
     * by the account they are linked to (`BACKEND_DESIGN.md` §7.3).
     */
    const val deletionSummary = "Deletes your account and all your contributions, including ones this phone can't " +
        "find, such as ones from an earlier install."

    /** The confirmation: what deletion reaches, then the disclosure again. */
    val deletionMessage: String
        get() = "$deletionSummary\n\n$accountDeletion"

    /**
     * The version of the words the sheet shows. An agreement counts only for the version it was given to
     * (`FarmCredentials.hasConsented`), so bumping this asks every account again on its next save. Bump it whenever
     * a line the sheet shows changes what the user agrees to. The farm records the version with the agreement
     * (`POST /api/consent`) and refuses uploads from an account that hasn't agreed to its current one
     * (`BACKEND_DESIGN.md` §7.3). Version 1 was the wording before clips of someone else stayed behind and before
     * the 16-or-older confirmation; versions 1 and 2 said contributions were unlinked 30 days after their last edit.
     * Version 3 keeps the link until the account is deleted. Its deletion words changed before any release, from
     * keeping short training segments to deleting everything, so the version stayed 3: no one had agreed to the
     * earlier version-3 words.
     *
     * On Android the words differ from iOS's only where they name the platform ("phone" for "iPhone"), which
     * changes nothing agreed to, so the version is the same.
     */
    const val version = 3
}
