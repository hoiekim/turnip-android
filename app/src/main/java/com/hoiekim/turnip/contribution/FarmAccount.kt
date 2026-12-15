package com.hoiekim.turnip.contribution

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.credentials.CredentialManager
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.GetCredentialException
import androidx.credentials.exceptions.NoCredentialException
import com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.google.android.libraries.identity.googleid.GoogleIdTokenParsingException
import com.hoiekim.turnip.BuildConfig
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList

/**
 * The farm account: Sign in with Google exchanged for a farm session, sign-out, and account deletion
 * (`docs/CONTRIBUTION_DESIGN.md` §5.4, `BACKEND_DESIGN.md` §7.1). Contributing is the app's only signed-in action,
 * so nothing else reads this.
 *
 * iOS signs in with Apple; Android asks Credential Manager for a Sign in with Google ID token
 * ([GoogleSignInAuthorizer], [CredentialManagerGoogleSignIn]) and exchanges it at `POST /api/auth/google`
 * ([FarmClient.signIn]), with a fresh nonce per attempt whose SHA-256 goes in the Google request, as iOS's does in
 * the Apple one. Everything after — the farm session, sign-out, deletion, the Bearer header — is the same.
 *
 * The session token and the account it belongs to are kept in the Keystore-backed store ([FarmCredentials]);
 * [isSignedIn] mirrors whether a token is held. No scopes beyond the ID token are asked for: the farm keeps
 * nothing but the account's opaque `sub`, so asking for more would only collect it. Main thread, as iOS's
 * `@MainActor`.
 */
class FarmAccount(val client: FarmClient?, val credentials: FarmCredentials) {
    private var isSignedInState: Boolean by mutableStateOf(client != null && credentials.sessionToken != null)
    private val signInObservers = CopyOnWriteArrayList<(Boolean) -> Unit>()

    var isSignedIn: Boolean
        get() = isSignedInState
        private set(value) {
            isSignedInState = value
            signInObservers.forEach { it(value) }
        }
    var isWorking: Boolean by mutableStateOf(false)
        private set

    /** The raw nonce of the sign-in attempt in flight; its SHA-256 went on the Google request. */
    private var pendingNonce: String? = null

    /**
     * iOS's `$isSignedIn` publisher: [observer] hears the value now, then every assignment as it is made, an
     * unchanged one included. Compose reads [isSignedIn] as snapshot state; the outbox needs every sign-out and
     * sign-in in order, which snapshot observation can merge. Close the result to stop.
     */
    fun observeIsSignedIn(observer: (Boolean) -> Unit): AutoCloseable {
        signInObservers += observer
        observer(isSignedIn)
        return AutoCloseable { signInObservers -= observer }
    }

    /** Whether this build points at a farm at all. Without one, no farm control is shown. */
    val isAvailable: Boolean get() = client != null

    /**
     * The sign-in request's nonce, the counterpart of iOS's `prepare(_:)` hook: a fresh random nonce per attempt,
     * kept for [complete], whose lowercase hex SHA-256 is returned to go on the Google request.
     */
    fun prepare(): String {
        val nonce = ByteArray(32).also { random.nextBytes(it) }.base64URLEncodedString()
        pendingNonce = nonce
        return VideoIdentity.sha256Hex(nonce.toByteArray(Charsets.UTF_8))
    }

    /**
     * The sign-in button's action: [prepare], the system's Sign in with Google with that nonce, then [complete]. A
     * dismissed sheet is not an error.
     */
    suspend fun signIn(authorizer: GoogleSignInAuthorizer) {
        val hashedNonce = prepare()
        val credential = authorizer.authorize(hashedNonce) ?: return
        complete(credential)
    }

    /**
     * Hands the ID token to the farm right away, with the raw nonce of [prepare], and keeps the session it
     * returns: iOS's `complete(_:)`.
     */
    suspend fun complete(credential: GoogleSignInCredential) {
        val client = client ?: throw FarmError.Unauthenticated
        val userID = credential.subject ?: throw FarmError.Unauthenticated
        val nonce = pendingNonce ?: throw FarmError.Unauthenticated
        pendingNonce = null
        isWorking = true
        try {
            val grant = client.signIn(idToken = credential.idToken, nonce = nonce)
            signedIn(grant.sessionToken, userID)
        } finally {
            isWorking = false
        }
    }

    fun signedIn(sessionToken: String, userID: String) {
        credentials.signedIn(sessionToken, userID)
        isSignedIn = true
    }

    /**
     * Ends the farm session and forgets it. The source keys stay: they are how this app can still manage, or
     * delete, what it contributed after signing back in.
     */
    suspend fun signOut() {
        val session = credentials.sessionToken
        if (client != null && session != null) {
            try {
                client.signOut(session)
            } catch (_: Exception) {
                // `try?`: the session is forgotten here whatever the farm answers.
            }
        }
        sessionEnded()
    }

    /** A `401` anywhere: the session is gone on the farm's side, so drop it here too. */
    fun sessionEnded() {
        credentials.signedOut()
        isSignedIn = false
    }

    /**
     * Withdraws the agreement to contribute, then deletes every source this app holds a key for, then the account,
     * then the keys and the session (`BACKEND_DESIGN.md` §7.3 "Client first"). A source the farm no longer has
     * under its key answers `404` and only loses its key; any other failure stops before the account goes, so a
     * retry finds every source still deletable. The farm then deletes every other source linked to the account,
     * such as ones whose keys an earlier install held, which only the account call can reach. So a `401` is never
     * success: the dead session is dropped and [AccountDeletionError.SignInExpired] says the account is still
     * there, with the keys of every source not yet deleted kept for the retry.
     */
    suspend fun deleteAccount() {
        val client = client ?: return
        val session = credentials.sessionToken ?: return
        credentials.withdrawConsent()
        isWorking = true
        try {
            for (videoID in credentials.contributedVideoIDs) {
                val key = credentials.sourceKey(videoID) ?: continue
                try {
                    client.deleteSource(videoID, key, session)
                } catch (e: FarmError.Rejected) {
                    // Already gone, or never registered under this key: nothing left to delete.
                    if (e.code != "NOT_FOUND") throw e
                }
                credentials.removeSourceKey(videoID)
            }
            client.deleteAccount(session)
        } catch (_: FarmError.Unauthenticated) {
            sessionEnded()
            throw AccountDeletionError.SignInExpired
        } finally {
            isWorking = false
        }
        sessionEnded()
    }

    /**
     * Launch and foreground check, iOS's `verifyAppleCredential()` (`BACKEND_DESIGN.md` §7.1). iOS asks Sign in
     * with Apple whether the credential was revoked or vanished; Google offers apps no such check. What still
     * applies is the other half: a session the store no longer holds — its Keystore key gone, say — ends the
     * signed-in state here too. Nothing on Google's side ends a farm session: the farm doesn't subscribe to
     * Google's account events, so a session outlives a Google-side sign-out until the user signs out here,
     * deletes the account, or the session expires. Once it is gone, the next call's `401` signs the app out.
     */
    suspend fun verifyCredential() {
        if (isSignedIn && credentials.sessionToken == null) sessionEnded()
    }

    companion object {
        val shared: FarmAccount by lazy {
            FarmAccount(
                client = FarmConfiguration.endpoint?.let { FarmClient.live(it) },
                credentials = FarmCredentials(KeychainSecretStore()),
            )
        }

        private val random = SecureRandom()
    }
}

/** Why Delete My Account stopped with the account still on the farm. */
sealed class AccountDeletionError(message: String) : Exception(message) {
    data object SignInExpired : AccountDeletionError(
        "Your account wasn't deleted because your sign-in expired. Sign in again, then delete your account.",
    )
}

/** What Sign in with Google hands back: the ID token the farm verifies. */
data class GoogleSignInCredential(val idToken: String) {
    /**
     * The token's `sub`, Google's stable, opaque ID for the account — what iOS keeps as the Apple user. Read
     * without checking the signature, which is the farm's job; here it only says which account agreed to
     * contribute. Null for a token that isn't a JWT with a `sub`.
     */
    val subject: String?
        get() = try {
            val payload = idToken.split('.').getOrNull(1) ?: return null
            val json = Base64.getUrlDecoder().decode(payload).toString(Charsets.UTF_8)
            val subject = farmJson.parseToJsonElement(json).jsonObject["sub"]?.jsonPrimitive?.contentOrNull
            subject?.takeIf { it.isNotEmpty() }
        } catch (_: IllegalArgumentException) {
            null
        }
}

/**
 * The system's Sign in with Google, behind an interface because Credential Manager needs an Activity to show its
 * UI, so [FarmAccount] stays testable on the JVM. Takes the nonce for the request — the SHA-256 hex of the raw
 * nonce [FarmAccount.prepare] keeps — and returns the credential, or null when the user dismissed the sheet;
 * throws [GoogleSignInError] otherwise.
 */
fun interface GoogleSignInAuthorizer {
    suspend fun authorize(nonce: String): GoogleSignInCredential?
}

/** The app's OAuth web client ID that Google issues the ID token for: `TURNIP_GOOGLE_SERVER_CLIENT_ID`. */
object GoogleSignInConfiguration {
    val serverClientID: String?
        get() = parseClientID(BuildConfig.TURNIP_GOOGLE_SERVER_CLIENT_ID)

    /** Null for a blank value, which leaves sign-in unavailable. */
    fun parseClientID(rawValue: String?): String? = rawValue?.trim()?.takeIf { it.isNotEmpty() }
}

/**
 * [GoogleSignInAuthorizer] over Credential Manager's Sign in with Google (`GetSignInWithGoogleOption`, the flow a
 * "Sign in with Google" button starts) for the app's server client ID. [context] must be an Activity: the system
 * shows its account picker over it. A build without a client ID can't sign in, and says so.
 */
class CredentialManagerGoogleSignIn(
    private val context: Context,
    private val serverClientID: String? = GoogleSignInConfiguration.serverClientID,
) : GoogleSignInAuthorizer {
    override suspend fun authorize(nonce: String): GoogleSignInCredential? {
        val clientID = serverClientID ?: throw GoogleSignInError(GoogleSignInError.Code.unconfigured)
        val option = GetSignInWithGoogleOption.Builder(clientID).setNonce(nonce).build()
        val request = GetCredentialRequest.Builder().addCredentialOption(option).build()
        val credential = try {
            CredentialManager.create(context).getCredential(context, request).credential
        } catch (_: GetCredentialCancellationException) {
            return null
        } catch (e: NoCredentialException) {
            throw GoogleSignInError(GoogleSignInError.Code.noAccount, e)
        } catch (e: GetCredentialException) {
            throw GoogleSignInError(GoogleSignInError.Code.failed, e)
        }
        if (credential !is CustomCredential ||
            credential.type != GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL
        ) {
            throw GoogleSignInError(GoogleSignInError.Code.failed)
        }
        return try {
            GoogleSignInCredential(GoogleIdTokenCredential.createFrom(credential.data).idToken)
        } catch (e: GoogleIdTokenParsingException) {
            throw GoogleSignInError(GoogleSignInError.Code.failed, e)
        }
    }
}

/** Sign in with Google's own failure, in words (iOS's `AppleSignInError`). */
class GoogleSignInError(val code: Code, cause: Throwable? = null) : Exception(describe(code), cause) {
    enum class Code {
        /** The build has no server client ID. */
        unconfigured,

        /** No Google Account on the device to sign in with. */
        noAccount,
        failed,
    }

    private companion object {
        fun describe(code: Code): String = when (code) {
            Code.unconfigured -> "Sign in with Google isn't available in this build."
            Code.noAccount ->
                "Sign in with Google didn't finish. Check that this phone is signed in to a Google Account, then " +
                    "try again."
            Code.failed -> "Sign in with Google didn't work. Try again."
        }
    }
}
