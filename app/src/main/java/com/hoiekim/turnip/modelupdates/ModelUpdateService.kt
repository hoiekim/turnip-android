package com.hoiekim.turnip.modelupdates

import com.hoiekim.turnip.foundation.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import java.net.URI

/**
 * Polls for trick-detection model updates and stages them for the loader. [ModelUpdateLifecycle] runs it on launch and
 * on every foreground transition. Pose detection is not its concern: MoveNet always loads from the app's assets.
 *
 * The flow per check (`MODEL_CONTRACT.md` §4): fetch the manifest from `<baseURL>/api/models/current`; if its
 * `version` differs from both the active and the pending model, and this app is at least its `min_client_version`,
 * download the artifact from its `url`, check its `byte_size` and `sha256`, and stage it as the pending model. Staging
 * never touches the active model: `TrickModelLoader` tries the pending one at its next load, once per launch, and only
 * a successful load retires the active one (see [ModelUpdateStore]).
 *
 * The iOS app makes this an actor for its single-flight guard and `lastError`; here the guard is a [Mutex] taken with
 * `tryLock`, whose try-acquire is atomic, and [lastError] is a volatile field the check writes.
 *
 * The service never throws: every failure is recorded on [lastError] and the staged models are left as they were. A
 * failed update must be silent to the user, never a crash or a half-staged model. Neither cancellation nor a model
 * this app is too old for is a failure: both leave [lastError] `null`.
 *
 * Inert by default: a `null` [baseURL] (no endpoint configured) makes [checkForUpdates] a no-op with zero network
 * traffic, keeping the "nothing leaves the device" promise until an endpoint is set.
 */
class ModelUpdateService<Client : ModelUpdateClient>(
    private val baseURL: URI?,
    private val client: Client,
    private val store: ModelUpdateStore,
    /** The app's `versionName` (iOS's `CFBundleShortVersionString`), held against each manifest's minimum. */
    private val clientVersion: String?,
    /** The active pose engine identifier, held against `input_desc.pose_engine`. */
    private val poseEngine: String = com.hoiekim.turnip.pose.PoseEngineLoader.activeEngineIdentifier,
) {
    /** The failure from the most recent check, or `null` when the last check succeeded or was a no-op. */
    @Volatile
    var lastError: ModelUpdateError? = null
        private set

    /**
     * Held while a check is in flight. Taken with `tryLock`, so the first caller wins and every overlapping caller is
     * suppressed rather than queued.
     */
    private val inFlight = Mutex()

    suspend fun checkForUpdates() {
        // The app fires a check on every foreground, so two in quick succession (app-switcher bounce, notification
        // shade) would each fetch the manifest and download the model bytes. Try-acquire, not queued: the in-flight
        // check already covers what the duplicate wanted.
        if (!inFlight.tryLock()) return
        try {
            lastError = null
            val baseURL = baseURL ?: return
            try {
                val json = client.fetchManifest(baseURL.appendingPathComponent("api/models/current")) ?: return
                val manifest = ModelUpdateManifest(json)
                // The version names the store's files, so a version that can't is refused before any bytes move.
                ModelUpdateStore.validate(manifest.version)
                if (!shouldDownload(manifest)) return

                val downloaded = client.downloadModel(manifest.url)
                // The client hands us a temp file: delete it once the bytes are in memory, on every exit from here,
                // the verification failures included, so a check never leaves a model-sized file behind.
                try {
                    val bytes = downloaded.readBytes()
                    val byteSize = manifest.byteSize
                    if (byteSize != null && bytes.size != byteSize) throw ModelUpdateError.SizeMismatch
                    if (bytes.sha256().hexString() != manifest.sha256.lowercase()) {
                        throw ModelUpdateError.ChecksumMismatch
                    }
                    store.stage(bytes, manifest)
                } finally {
                    downloaded.delete()
                }
            } catch (_: CancellationException) {
                // Cancellation is a deliberate stop, not a failed check: recording it would misreport it as an update
                // failure. The service's never-throws contract is intentional and tested, so it stays silent.
                lastError = null
            } catch (e: ModelUpdateError) {
                lastError = e
            } catch (e: Exception) {
                // Anything untyped (disk reads, store writes, foreign client implementations) is boxed as a
                // description.
                lastError = ModelUpdateError.Network(underlying = e.toString())
            }
        } finally {
            inFlight.unlock()
        }
    }

    /**
     * Whether the manifest names a model this app should download: one it doesn't already have, active or pending,
     * that is meant for this app's version. A check that downloads nothing stays a cheap manifest fetch.
     */
    private fun shouldDownload(manifest: ModelUpdateManifest): Boolean {
        if (manifest.version == store.activeModel()?.version) {
            // The farm is back on the model in use, so a model staged since is no longer current and must not load at
            // the next launch.
            store.pendingModel()?.let { store.discard(it.version) }
            return false
        }
        if (manifest.version == store.pendingModel()?.version) return false
        if (!manifest.admits(clientVersion)) {
            // Contract §5: an app too old for the model skips it silently.
            logger.notice("Skipped trick model ${manifest.version.rawValue}: needs app ${manifest.minClientVersion ?: ""}")
            return false
        }
        if (!manifest.admitsPoseEngine(poseEngine)) {
            logger.notice("Skipped trick model ${manifest.version.rawValue}: incompatible with $poseEngine")
            return false
        }
        return true
    }

    private companion object {
        val logger = TurnipLog("ModelUpdates")
    }
}

/** Foundation's `URL.appendingPathComponent`: [component] after the path, with one slash between them. */
private fun URI.appendingPathComponent(component: String): URI {
    val path = rawPath.orEmpty().let { if (it.endsWith("/")) it else "$it/" } + component
    return URI(
        buildString {
            scheme?.let { append(it).append(':') }
            rawAuthority?.let { append("//").append(it) }
            append(path)
            rawQuery?.let { append('?').append(it) }
            rawFragment?.let { append('#').append(it) }
        },
    )
}
