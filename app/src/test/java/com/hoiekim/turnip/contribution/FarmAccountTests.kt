package com.hoiekim.turnip.contribution

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

/**
 * Android only: Sign in with Google in place of iOS's Sign in with Apple (`FarmAccount`). The nonce's hash goes on
 * the Google request and the raw nonce to the farm; a dismissed sheet is no error; the account that signed in is the
 * token's `sub`. iOS tests none of this, since its sign-in runs through the system button.
 */
class FarmAccountTests {
    private val grant = ScriptedFarm.Reply(
        status = 200,
        body = """{"session_token":"tok","expires_at":"2027-01-01T00:00:00Z"}""",
    )

    private fun idToken(payload: String): String {
        val encoder = Base64.getUrlEncoder().withoutPadding()
        return listOf("""{"alg":"RS256"}""", payload, "signature")
            .joinToString(".") { encoder.encodeToString(it.encodeToByteArray()) }
    }

    /** The Google request carries the nonce's SHA-256; the farm gets the raw nonce to check it against the token. */
    @Test
    fun signInSendsTheRawNonceWhoseHashWentToGoogle() = runBlocking {
        val farm = ScriptedFarm(listOf(grant))
        val credentials = FarmCredentials(MemorySecrets())
        val account = FarmAccount(client = farm.client, credentials = credentials)
        var hashedNonce: String? = null

        account.signIn { nonce ->
            hashedNonce = nonce
            GoogleSignInCredential(idToken("""{"sub":"google-1","nonce":"$nonce"}"""))
        }

        val body = unwrap(farm.requests.singleOrNull()).jsonBody()
        val rawNonce = unwrap(body["nonce"]?.toString()?.trim('"'))
        assertEquals(VideoIdentity.sha256Hex(rawNonce.encodeToByteArray()), hashedNonce)
        assertNotEquals(rawNonce, hashedNonce)
        assertTrue(account.isSignedIn)
        assertFalse(account.isWorking)
        assertEquals("tok", credentials.sessionToken)
        assertEquals("google-1", credentials.userID)
    }

    /** Each attempt has a nonce of its own. */
    @Test
    fun everyAttemptGetsAFreshNonce() {
        val account = FarmAccount(
            client = ScriptedFarm(emptyList()).client,
            credentials = FarmCredentials(MemorySecrets()),
        )
        assertNotEquals(account.prepare(), account.prepare())
        assertEquals(64, account.prepare().length)
    }

    /** Dismissing Google's sheet is no error, and nothing reaches the farm. */
    @Test
    fun aDismissedSheetSignsNoOneIn() = runBlocking {
        val farm = ScriptedFarm(emptyList())
        val account = FarmAccount(client = farm.client, credentials = FarmCredentials(MemorySecrets()))

        account.signIn { null }

        assertEquals(emptyList<String>(), farm.calls)
        assertFalse(account.isSignedIn)
    }

    /** A token with no account in it, or a completion with no attempt under way, isn't a sign-in. */
    @Test
    fun aCredentialWithoutAnAccountOrANonceIsRefused() = runBlocking {
        val farm = ScriptedFarm(listOf(grant))
        val signingIn = FarmAccount(client = farm.client, credentials = FarmCredentials(MemorySecrets()))
        val notSigningIn = FarmAccount(client = farm.client, credentials = FarmCredentials(MemorySecrets()))

        val noAccount = caught("a token without a sub signed in") {
            signingIn.signIn { GoogleSignInCredential(idToken("""{"nonce":"n"}""")) }
        }
        val noAttempt = caught("a completion with no nonce signed in") {
            notSigningIn.complete(GoogleSignInCredential(idToken("""{"sub":"google-1"}""")))
        }

        assertEquals(FarmError.Unauthenticated, noAccount)
        assertEquals(FarmError.Unauthenticated, noAttempt)
        assertEquals(emptyList<String>(), farm.calls)
        assertFalse(signingIn.isSignedIn)
        assertFalse(notSigningIn.isSignedIn)
    }

    /** The farm's refusal of the token leaves the app signed out and says why. */
    @Test
    fun aFarmThatRefusesTheTokenLeavesTheAppSignedOut() = runBlocking {
        val unavailable = """{"error":{"code":"GOOGLE_UNAVAILABLE","message":"m"}}"""
        val farm = ScriptedFarm(listOf(ScriptedFarm.Reply(503, unavailable)))
        val account = FarmAccount(client = farm.client, credentials = FarmCredentials(MemorySecrets()))

        val error = caught("a refused token signed in") {
            account.signIn { GoogleSignInCredential(idToken("""{"sub":"google-1"}""")) }
        }

        assertEquals(FarmError.GoogleUnavailable, error)
        assertFalse(account.isSignedIn)
        assertFalse(account.isWorking)
    }

    /** Without a farm in the build there is nothing to sign in to. */
    @Test
    fun noFarmNoSignIn() = runBlocking {
        val account = FarmAccount(client = null, credentials = FarmCredentials(MemorySecrets()))
        assertFalse(account.isAvailable)
        val error = caught("signed in with no farm") {
            account.signIn { GoogleSignInCredential(idToken("""{"sub":"google-1"}""")) }
        }
        assertEquals(FarmError.Unauthenticated, error)
    }

    /** What still applies of iOS's credential check: a session the store lost ends the signed-in state. */
    @Test
    fun verifyingSignsOutASessionTheStoreNoLongerHolds() = runBlocking {
        val store = MemorySecrets()
        val credentials = FarmCredentials(store)
        credentials.signedIn(sessionToken = "tok", userID = "google-1")
        val account = FarmAccount(client = ScriptedFarm(emptyList()).client, credentials = credentials)

        account.verifyCredential()
        assertTrue(account.isSignedIn)

        store.removeValue("session-token")
        account.verifyCredential()
        assertFalse(account.isSignedIn)
    }

    @Test
    fun theSubjectIsReadFromTheTokensPayload() {
        assertEquals("google-1", GoogleSignInCredential(idToken("""{"sub":"google-1"}""")).subject)
        assertNull(GoogleSignInCredential(idToken("""{"sub":""}""")).subject)
        assertNull(GoogleSignInCredential("not a token").subject)
        assertNull(GoogleSignInCredential("a.%%%.c").subject)
    }

    /** A build without a server client ID can't sign in. */
    @Test
    fun aBlankClientIDLeavesSignInUnavailable() {
        assertNull(GoogleSignInConfiguration.parseClientID(""))
        assertNull(GoogleSignInConfiguration.parseClientID("  "))
        assertNull(GoogleSignInConfiguration.parseClientID(null))
        assertEquals(
            "id.apps.googleusercontent.com",
            GoogleSignInConfiguration.parseClientID(" id.apps.googleusercontent.com "),
        )
        assertEquals(
            "Sign in with Google isn't available in this build.",
            GoogleSignInError(GoogleSignInError.Code.unconfigured).message,
        )
    }
}
