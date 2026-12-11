package com.hoiekim.turnip.contribution

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * `FarmAccountSection.waitingMessage` pins (`docs/CONTRIBUTION_DESIGN.md` §5.4): Settings' waiting row says what a
 * stuck queue waits for, a sign-in first, then an agreement the farm asked for again.
 */
class FarmAccountSectionTests {
    @Test
    fun aQueueThatCanSendSaysOnlyWhatWaits() {
        assertEquals(
            "1 clip waiting to send.",
            FarmAccountSection.waitingMessage(count = 1, isSignedIn = true, hasConsented = true),
        )
        assertEquals(
            "3 clips waiting to send.",
            FarmAccountSection.waitingMessage(count = 3, isSignedIn = true, hasConsented = true),
        )
    }

    @Test
    fun aSignedOutQueueAsksForASignIn() {
        val message = FarmAccountSection.waitingMessage(count = 2, isSignedIn = false, hasConsented = false)
        assertTrue(message.endsWith("Sign in to finish."))
        assertFalse(message.contains(ContributionDisclosure.agreeToFinish))
    }

    /** The farm answered `CONSENT_REQUIRED`, so the agreement here was withdrawn: the row says the next save asks. */
    @Test
    fun aQueueWaitingForTheAgreementSaysSo() {
        val message = FarmAccountSection.waitingMessage(count = 2, isSignedIn = true, hasConsented = false)
        val waiting = "2 clips waiting to send."
        assertEquals("$waiting ${ContributionDisclosure.agreeToFinish}", message)
    }
}
