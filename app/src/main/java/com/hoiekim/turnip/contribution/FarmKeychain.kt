package com.hoiekim.turnip.contribution

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import androidx.core.content.edit
import com.hoiekim.turnip.foundation.AppEnvironment
import com.hoiekim.turnip.foundation.TurnipLog
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** String secrets by name. The Android Keystore-backed [KeychainSecretStore] in the app; a dictionary in tests. */
interface SecretStore {
    fun value(name: String): String?

    fun setValue(value: String, name: String)

    fun removeValue(name: String)

    /** Every stored name that starts with [prefix]. */
    fun names(prefix: String): List<String>
}

/**
 * The farm's credentials, by what they are rather than by stored name (`docs/CONTRIBUTION_DESIGN.md` §5.4): the
 * farm session token, the account the session was signed in as (the Sign in with Google subject; iOS keeps the
 * Apple user, for `getCredentialState(forUserID:)`), the account that agreed to contribute and the disclosure
 * version it agreed to, whether the farm has recorded that agreement, and one source key per contributed
 * `video_id`. The source keys are the only record of what this app contributed — the farm keeps no list of
 * anyone's sources — so they outlive sign-out and go only with account deletion.
 *
 * The names are iOS's Keychain accounts, `apple-user` included, so the two apps' stores read alike.
 */
data class FarmCredentials(val store: SecretStore) {
    val sessionToken: String? get() = store.value(sessionName)

    /** The signed-in account's ID: iOS's `appleUserID`, here the Google ID token's `sub`. */
    val userID: String? get() = store.value(userName)

    fun signedIn(sessionToken: String, userID: String) {
        store.setValue(sessionToken, sessionName)
        store.setValue(userID, userName)
    }

    fun signedOut() {
        store.removeValue(sessionName)
        store.removeValue(userName)
    }

    /**
     * Whether the confirmation sheet's disclosure has been agreed to. The farm asks for it once per account
     * (`BACKEND_DESIGN.md` §7.1), so it belongs to the account that agreed: a different signed-in account is asked
     * afresh. It outlives sign-out, and with no one signed in there is no other account to ask about. It counts
     * only for the disclosure version it was given to ([ContributionDisclosure.version]): an agreement to older
     * words, or one stored before versions were, is asked again.
     */
    val hasConsented: Boolean
        get() = hasConsented(ContributionDisclosure.version)

    fun hasConsented(version: Int): Boolean {
        val consenting = store.value(consentName) ?: return false
        if (store.value(consentVersionName) != version.toString()) return false
        return userID?.let { it == consenting } ?: true
    }

    /** A new agreement, which the farm hasn't recorded yet ([farmHasRecordedConsent]). */
    fun recordConsent(version: Int = ContributionDisclosure.version) {
        val userID = userID ?: return
        store.setValue(userID, consentName)
        store.setValue(version.toString(), consentVersionName)
        store.removeValue(farmConsentName)
    }

    fun withdrawConsent() {
        store.removeValue(consentName)
        store.removeValue(consentVersionName)
        store.removeValue(farmConsentName)
    }

    /**
     * Whether `POST /api/consent` has recorded the current agreement on the farm. Until it has, nothing is
     * uploaded: the outbox sends the agreement first (`BACKEND_DESIGN.md` §7.3).
     */
    val farmHasRecordedConsent: Boolean
        get() = hasConsented && store.value(farmConsentName) == ContributionDisclosure.version.toString()

    fun farmRecordedConsent(version: Int = ContributionDisclosure.version) {
        store.setValue(version.toString(), farmConsentName)
    }

    fun sourceKey(videoID: String): String? = store.value(sourceKeyPrefix + videoID)

    /**
     * The source's key, minted and stored the first time the source is contributed: 32 random bytes, base64url
     * without padding (the 43 characters the farm expects).
     */
    fun sourceKeyMintingIfNeeded(videoID: String): String {
        sourceKey(videoID)?.let { return it }
        val bytes = ByteArray(32).also { random.nextBytes(it) }
        val key = bytes.base64URLEncodedString()
        store.setValue(key, sourceKeyPrefix + videoID)
        return key
    }

    fun removeSourceKey(videoID: String) {
        store.removeValue(sourceKeyPrefix + videoID)
    }

    val contributedVideoIDs: List<String>
        get() = store.names(sourceKeyPrefix).map { it.drop(sourceKeyPrefix.length) }

    private companion object {
        const val sessionName = "session-token"
        const val userName = "apple-user"
        const val consentName = "consenting-apple-user"
        const val consentVersionName = "consent-disclosure-version"
        const val farmConsentName = "farm-consent-version"
        const val sourceKeyPrefix = "source-key."
        val random = SecureRandom()
    }
}

/**
 * The Keychain's counterpart: string secrets under one [service], each value sealed with AES-GCM under a 256-bit
 * key that lives in the Android Keystore and never leaves it, and kept in a private SharedPreferences file of that
 * service. The key needs no user authentication or unlocked screen, so background uploads can read the session
 * as iOS's `kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly` lets them, and a value copied to another device is
 * unreadable there, as `ThisDeviceOnly` asks for both the session token and the source keys. Each value is bound
 * to its name (the GCM associated data), so one can't be moved under another name.
 *
 * A value that can't be decrypted — the Keystore key is gone, or the file was altered — reads as missing, which
 * every caller already handles: a missing source key is an expected state (`CONTRIBUTION_DESIGN.md` §5.4).
 */
class KeychainSecretStore(val service: String = "com.hoiekim.turnip.farm") : SecretStore {
    private val alias = "turnip.keychain.$service"
    private val prefs: SharedPreferences by lazy {
        AppEnvironment.appContext.getSharedPreferences(alias, Context.MODE_PRIVATE)
    }

    @Volatile
    private var key: SecretKey? = null

    override fun value(name: String): String? {
        val stored = prefs.getString(name, null) ?: return null
        return try {
            open(stored, name)
        } catch (e: GeneralSecurityException) {
            logger.error("Couldn't read a secret", e)
            null
        } catch (e: IllegalArgumentException) {
            logger.error("Couldn't read a secret", e)
            null
        }
    }

    override fun setValue(value: String, name: String) {
        val sealed = try {
            seal(value, name)
        } catch (e: GeneralSecurityException) {
            logger.error("Couldn't keep a secret", e)
            return
        }
        // Written through to disk before returning, as `SecItemAdd` is: a source key minted just before its
        // source is registered must survive the app being killed right after.
        prefs.edit(commit = true) { putString(name, sealed) }
    }

    override fun removeValue(name: String) {
        prefs.edit(commit = true) { remove(name) }
    }

    override fun names(prefix: String): List<String> = prefs.all.keys.filter { it.startsWith(prefix) }

    private fun seal(value: String, name: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, secretKey())
        cipher.updateAAD(associatedData(name))
        val iv = cipher.iv
        val sealed = cipher.doFinal(value.toByteArray(Charsets.UTF_8))
        return Base64.getEncoder().encodeToString(byteArrayOf(iv.size.toByte()) + iv + sealed)
    }

    private fun open(stored: String, name: String): String {
        val bytes = Base64.getDecoder().decode(stored)
        require(bytes.isNotEmpty()) { "empty value" }
        val ivLength = bytes[0].toInt()
        require(ivLength in 1 until bytes.size) { "malformed value" }
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, secretKey(), GCMParameterSpec(TAG_BITS, bytes, 1, ivLength))
        cipher.updateAAD(associatedData(name))
        val opened = cipher.doFinal(bytes, 1 + ivLength, bytes.size - 1 - ivLength)
        return opened.toString(Charsets.UTF_8)
    }

    private fun associatedData(name: String): ByteArray = "$service\u0000$name".toByteArray(Charsets.UTF_8)

    private fun secretKey(): SecretKey = key ?: synchronized(this) {
        key ?: loadOrCreateKey().also { key = it }
    }

    private fun loadOrCreateKey(): SecretKey {
        val keyStore = KeyStore.getInstance(KEYSTORE).apply { load(null) }
        (keyStore.getKey(alias, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(KEY_BITS)
                .build(),
        )
        return generator.generateKey()
    }

    private companion object {
        const val KEYSTORE = "AndroidKeyStore"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val KEY_BITS = 256
        const val TAG_BITS = 128
        val logger = TurnipLog("FarmKeychain")
    }
}

/** Base64url without padding (RFC 4648 §5). */
fun ByteArray.base64URLEncodedString(): String = Base64.getUrlEncoder().withoutPadding().encodeToString(this)
