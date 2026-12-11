package com.hoiekim.turnip.contribution

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.hoiekim.turnip.foundation.AppEnvironment
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.security.KeyStore
import java.util.UUID

/**
 * The Keystore-backed [SecretStore] on a device: what the JVM tests fake with `MemorySecrets`. Values round-trip,
 * never sit in the preferences file in the clear, stay apart between services, and a value moved under another name
 * reads as missing.
 */
@RunWith(AndroidJUnit4::class)
class KeychainSecretStoreTests {
    private val service = "com.hoiekim.turnip.tests.${UUID.randomUUID()}"
    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    @Before
    fun setUp() {
        if (!AppEnvironment.isInstalled) AppEnvironment.install(context)
    }

    @After
    fun tearDown() {
        context.deleteSharedPreferences("turnip.keychain.$service")
        context.deleteSharedPreferences("turnip.keychain.$service.other")
        val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        keyStore.deleteEntry("turnip.keychain.$service")
        keyStore.deleteEntry("turnip.keychain.$service.other")
    }

    @Test
    fun aValueRoundTripsAndIsNotStoredInTheClear() {
        val store = KeychainSecretStore(service)
        store.setValue("session-secret", "session-token")

        assertEquals("session-secret", store.value("session-token"))
        assertEquals("session-secret", KeychainSecretStore(service).value("session-token"))
        val stored = context.getSharedPreferences("turnip.keychain.$service", Context.MODE_PRIVATE)
            .getString("session-token", null)
        assertNotEquals("session-secret", stored)
        assertEquals(false, stored.orEmpty().contains("session-secret"))
    }

    @Test
    fun namesListByPrefixAndRemovalForgets() {
        val store = KeychainSecretStore(service)
        store.setValue("a", "source-key.one")
        store.setValue("b", "source-key.two")
        store.setValue("c", "session-token")

        assertEquals(setOf("source-key.one", "source-key.two"), store.names("source-key.").toSet())
        store.removeValue("source-key.one")
        assertNull(store.value("source-key.one"))
        assertEquals(listOf("source-key.two"), store.names("source-key."))
    }

    @Test
    fun servicesKeepTheirOwnValues() {
        KeychainSecretStore(service).setValue("farm", "session-token")
        assertNull(KeychainSecretStore("$service.other").value("session-token"))
    }

    /** Each value is sealed to its name, so one copied under another name doesn't open. */
    @Test
    fun aValueMovedUnderAnotherNameReadsAsMissing() {
        val store = KeychainSecretStore(service)
        store.setValue("key-for-one", "source-key.one")
        val preferences = context.getSharedPreferences("turnip.keychain.$service", Context.MODE_PRIVATE)
        val sealed = preferences.getString("source-key.one", null)
        preferences.edit().putString("source-key.two", sealed).commit()

        assertNull(store.value("source-key.two"))
        assertEquals("key-for-one", store.value("source-key.one"))
    }

    /** Credentials over the real store keep what the farm account needs across a relaunch. */
    @Test
    fun credentialsSurviveARelaunch() {
        val credentials = FarmCredentials(KeychainSecretStore(service))
        credentials.signedIn(sessionToken = "tok", userID = "google-1")
        credentials.recordConsent()
        val key = credentials.sourceKeyMintingIfNeeded("video")

        val relaunched = FarmCredentials(KeychainSecretStore(service))
        assertEquals("tok", relaunched.sessionToken)
        assertEquals(true, relaunched.hasConsented)
        assertEquals(key, relaunched.sourceKey("video"))
        assertEquals(listOf("video"), relaunched.contributedVideoIDs)
    }
}
