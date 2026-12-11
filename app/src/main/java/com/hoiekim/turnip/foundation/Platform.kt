package com.hoiekim.turnip.foundation

import android.annotation.SuppressLint
import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import androidx.core.content.edit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.serialization.json.Json
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * The application context, for the app-wide singletons the iOS app reaches as `.shared` (its stores read
 * `UserDefaults.standard` and `FileManager.default` the same way). `TurnipApplication.onCreate` sets it before
 * anything else runs; JVM tests that touch a singleton set their own or inject the dependency instead.
 */
@SuppressLint("StaticFieldLeak") // It holds the application context, which lives as long as the process.
object AppEnvironment {
    @Volatile
    private var context: Context? = null

    val appContext: Context
        get() = checkNotNull(context) { "AppEnvironment.install(context) has not run" }

    val isInstalled: Boolean get() = context != null

    fun install(context: Context) {
        this.context = context.applicationContext
    }

    /** The process-wide scope `Task.detached` work runs in on iOS: it outlives every screen. */
    val appScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
}

/**
 * The device log under a category, as `os.Logger(subsystem: "com.hoiekim.turnip", category:)`. Plain JVM tests
 * run with Android's default return values, so these log calls are silent there.
 */
class TurnipLog(private val category: String) {
    private val tag = "Turnip.$category".take(MAX_TAG)

    fun debug(message: String) = guard { Log.d(tag, message) }

    fun info(message: String) = guard { Log.i(tag, message) }

    fun notice(message: String) = guard { Log.i(tag, message) }

    fun error(message: String, error: Throwable? = null) = guard { Log.e(tag, message, error) }

    fun fault(message: String, error: Throwable? = null) = guard { Log.wtf(tag, message, error) }

    private inline fun guard(block: () -> Unit) {
        try {
            block()
        } catch (_: RuntimeException) {
            // android.util.Log is a stub outside a device or Robolectric.
        }
    }

    private companion object {
        const val MAX_TAG = 23
    }
}

/**
 * The slice of `UserDefaults` the app uses: typed reads that tell "never written" apart from a stored value
 * (the iOS stores read `defaults.object(forKey:) as? Bool` for that), and writes. [SharedPreferencesStore] backs
 * it on the device; [InMemoryKeyValueStore] stands in for a suite in tests, as `UserDefaults(suiteName:)` does.
 */
interface KeyValueStore {
    fun contains(key: String): Boolean

    fun getString(key: String): String?

    fun getBoolean(key: String): Boolean?

    fun getInt(key: String): Int?

    fun getLong(key: String): Long?

    fun getDouble(key: String): Double?

    fun putString(key: String, value: String?)

    fun putBoolean(key: String, value: Boolean)

    fun putInt(key: String, value: Int)

    fun putLong(key: String, value: Long)

    fun putDouble(key: String, value: Double)

    fun remove(key: String)

    fun keys(): Set<String>

    companion object {
        /** The app's standard store, `UserDefaults.standard`'s counterpart. */
        val standard: KeyValueStore by lazy {
            if (!AppEnvironment.isInstalled && JvmTestHost.root != null) {
                InMemoryKeyValueStore()
            } else {
                SharedPreferencesStore(AppEnvironment.appContext, "turnip.defaults")
            }
        }
    }
}

class SharedPreferencesStore(context: Context, name: String) : KeyValueStore {
    private val prefs: SharedPreferences = context.getSharedPreferences(name, Context.MODE_PRIVATE)

    override fun contains(key: String) = prefs.contains(key)

    override fun getString(key: String): String? = prefs.all[key] as? String

    override fun getBoolean(key: String): Boolean? = prefs.all[key] as? Boolean

    override fun getInt(key: String): Int? = (prefs.all[key] as? Number)?.toInt()

    override fun getLong(key: String): Long? = (prefs.all[key] as? Number)?.toLong()

    override fun getDouble(key: String): Double? =
        (prefs.all[key] as? String)?.toDoubleOrNull() ?: (prefs.all[key] as? Number)?.toDouble()

    override fun putString(key: String, value: String?) = prefs.edit {
        if (value == null) remove(key) else putString(key, value)
    }

    override fun putBoolean(key: String, value: Boolean) = prefs.edit { putBoolean(key, value) }

    override fun putInt(key: String, value: Int) = prefs.edit { putInt(key, value) }

    override fun putLong(key: String, value: Long) = prefs.edit { putLong(key, value) }

    // SharedPreferences has no double; the decimal string round-trips exactly.
    override fun putDouble(key: String, value: Double) = prefs.edit { putString(key, value.toString()) }

    override fun remove(key: String) = prefs.edit { remove(key) }

    override fun keys(): Set<String> = prefs.all.keys.toSet()
}

class InMemoryKeyValueStore : KeyValueStore {
    private val values = ConcurrentHashMap<String, Any>()

    override fun contains(key: String) = values.containsKey(key)

    override fun getString(key: String) = values[key] as? String

    override fun getBoolean(key: String) = values[key] as? Boolean

    override fun getInt(key: String) = (values[key] as? Number)?.toInt()

    override fun getLong(key: String) = (values[key] as? Number)?.toLong()

    override fun getDouble(key: String) = (values[key] as? Number)?.toDouble()

    override fun putString(key: String, value: String?) {
        if (value == null) values.remove(key) else values[key] = value
    }

    override fun putBoolean(key: String, value: Boolean) {
        values[key] = value
    }

    override fun putInt(key: String, value: Int) {
        values[key] = value
    }

    override fun putLong(key: String, value: Long) {
        values[key] = value
    }

    override fun putDouble(key: String, value: Double) {
        values[key] = value
    }

    override fun remove(key: String) {
        values.remove(key)
    }

    override fun keys(): Set<String> = values.keys.toSet()
}

/**
 * Where the iOS app's `FileManager` directories live on Android. Application Support is kept out of backups
 * as the iOS stores mark theirs (`isExcludedFromBackup`), so it is `noBackupFilesDir`; Caches is `cacheDir`;
 * the temporary directory is a folder under it, swept on launch as iOS's tmp is. Tests point [root] at a
 * folder of their own with [useRootForTests].
 */
/**
 * The JVM unit tests' stand-in for the iOS test host. XCTest runs inside the app, so a test that reaches a `.shared`
 * store gets the app's sandboxed directories and `UserDefaults`; the JVM tests have no app, so Gradle hands the test
 * JVM a sandbox directory (`turnip.jvmTestRoot`, see `app/build.gradle.kts`) and, while no Android context is
 * installed, [AppDirectories] lives there and [KeyValueStore.standard] is in memory. Unset in the app.
 */
internal object JvmTestHost {
    val root: File? by lazy { System.getProperty("turnip.jvmTestRoot")?.let(::File) }
}

object AppDirectories {
    @Volatile
    private var testRoot: File? = null

    fun useRootForTests(root: File?) {
        testRoot = root
    }

    /** A test's own root, else the JVM test host's sandbox when no Android context is installed. */
    private val root: File?
        get() = testRoot ?: if (AppEnvironment.isInstalled) null else JvmTestHost.root

    val applicationSupport: File
        get() = (root?.resolve("ApplicationSupport") ?: AppEnvironment.appContext.noBackupFilesDir)
            .also { it.mkdirs() }

    val caches: File
        get() = (root?.resolve("Caches") ?: AppEnvironment.appContext.cacheDir).also { it.mkdirs() }

    val temporary: File
        get() = (root?.resolve("tmp") ?: AppEnvironment.appContext.cacheDir.resolve("tmp")).also { it.mkdirs() }

    val documents: File
        get() = (root?.resolve("Documents") ?: AppEnvironment.appContext.filesDir).also { it.mkdirs() }
}

/** The JSON settings the app's `Codable` stores use: unknown keys ignored, nil optionals left out. */
val TurnipJson: Json = Json {
    ignoreUnknownKeys = true
    explicitNulls = false
    encodeDefaults = true
    coerceInputValues = true
}

/** `uuidString`: upper-case, as Foundation writes it (wire formats and stored keys match iOS). */
val UUID.uuidString: String get() = toString().uppercase()

fun ByteArray.sha256(): ByteArray = MessageDigest.getInstance("SHA-256").digest(this)

fun ByteArray.hexString(): String = joinToString("") { "%02x".format(it) }

fun String.sha256Hex(): String = toByteArray(Charsets.UTF_8).sha256().hexString()
