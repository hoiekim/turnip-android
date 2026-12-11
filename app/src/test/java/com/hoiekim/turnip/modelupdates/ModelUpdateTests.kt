package com.hoiekim.turnip.modelupdates

import com.hoiekim.turnip.foundation.HttpResponse
import com.hoiekim.turnip.foundation.hexString
import com.hoiekim.turnip.foundation.sha256
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.net.URI
import java.nio.file.Files
import java.util.UUID

/**
 * Mock for [ModelUpdateClient]: feeds the service a canned manifest and canned bytes without touching the network —
 * unit tests must never depend on a farm deployment being reachable.
 *
 * The iOS mock is an actor; here its state sits behind a [Mutex], and the test reaches it through suspending
 * accessors and setters.
 */
class MockModelUpdateClient : ModelUpdateClient {
    private val lock = Mutex()

    /** The manifest's JSON as the farm serves it; `null` answers as the farm does before its first promotion. */
    private var manifest: ByteArray? = null
    private var manifestError: Exception? = null
    private var downloadBytes: ByteArray? = null
    private var downloadError: Exception? = null

    private val fetched = mutableListOf<URI>()
    private val downloads = mutableListOf<URI>()

    /**
     * One-shot gate for [downloadModel]: when armed via [armDownloadSuspension], the next download call records its
     * request and then parks on a deferred instead of completing, until the test calls [releaseDownloadSuspension].
     * This holds the service's in-flight window open so a test can make a second check provably overlap the first —
     * structural overlap, not scheduling luck. The test learns that the download has parked from [downloadParked],
     * however long the check takes to get there. See `overlappingChecksAreSuppressed`.
     */
    private var suspendNextDownload = false
    private var suspendedDownload: CompletableDeferred<Unit>? = null

    /**
     * The answer [downloadParked] gives: `true` once the gated download has parked, `false` once [checkReturned]
     * reported the check over first, unsettled until one of them happens. The first one settles it.
     */
    private val parkSignal = CompletableDeferred<Boolean>()

    suspend fun fetchedEndpoints(): List<URI> = lock.withLock { fetched.toList() }

    suspend fun downloadRequests(): List<URI> = lock.withLock { downloads.toList() }

    override suspend fun fetchManifest(endpoint: URI): ByteArray? = lock.withLock {
        fetched.add(endpoint)
        manifestError?.let { throw it }
        manifest
    }

    override suspend fun downloadModel(url: URI): File {
        val gate = lock.withLock {
            downloads.add(url)
            if (suspendNextDownload) {
                suspendNextDownload = false
                CompletableDeferred<Unit>().also { suspendedDownload = it }
            } else {
                null
            }
        }
        if (gate != null) {
            // Settled after the store, so a release that follows the signal finds it.
            parkSignal.complete(true)
            gate.await()
        }
        val (error, bytes) = lock.withLock { downloadError to downloadBytes }
        if (error != null) throw error
        val file = Files.createTempFile("MockModelUpdateClient-", ".download").toFile()
        file.writeBytes(bytes ?: throw AssertionError("mock download bytes not configured"))
        return file
    }

    // MARK: - Mock configuration

    suspend fun setManifest(manifest: ByteArray) = lock.withLock {
        this.manifest = manifest
        this.manifestError = null
    }

    suspend fun setManifestError(error: Exception) = lock.withLock {
        this.manifestError = error
    }

    suspend fun setDownloadBytes(bytes: ByteArray) = lock.withLock {
        this.downloadBytes = bytes
        this.downloadError = null
    }

    /**
     * Arms the one-shot download gate: the next [downloadModel] call parks instead of completing. Call before starting
     * the first check.
     */
    suspend fun armDownloadSuspension() = lock.withLock {
        suspendNextDownload = true
    }

    /**
     * Resumes the parked [downloadModel] call, if any, letting the first check finish. Call after the overlapping work
     * has been issued.
     */
    suspend fun releaseDownloadSuspension() = lock.withLock {
        suspendedDownload?.complete(Unit)
        suspendedDownload = null
    }

    /**
     * Waits, with no time limit, for the gated download to park, and returns `true`: from then on its check stays in
     * flight until [releaseDownloadSuspension]. Returns `false` if [checkReturned] came first, so a check that never
     * reaches its download fails the test instead of hanging it. Returns at once if either has already happened.
     */
    suspend fun downloadParked(): Boolean = parkSignal.await()

    /**
     * Reports that the gated check has returned, which ends a [downloadParked] wait its download never parked for. Has
     * no effect once the download has parked.
     */
    fun checkReturned() {
        parkSignal.complete(false)
    }
}

/**
 * The manifest turnip-farm's `GET /api/models/current` serves, written out literally in the shape of
 * `MODEL_CONTRACT.md` §1 and the farm's `handleGetModelsCurrent`, keys in its order.
 */
object FarmManifestFixture {
    /** The SHA-256 the manifest carries for [artifact]. */
    fun sha256Hex(artifact: ByteArray): String = artifact.sha256().hexString()

    /**
     * @param byteSize the `byte_size` served; `null` serves `null`, and the default serves the artifact's true length.
     * @param jsonbAsStrings serves the four JSONB fields as JSON strings, as the farm's `JSON.stringify(x)::jsonb`
     *   insert may store them.
     */
    fun json(
        version: String,
        artifact: ByteArray,
        byteSize: Int? = artifact.size,
        minClientVersion: String? = null,
        jsonbAsStrings: Boolean = false,
    ): ByteArray {
        val size = byteSize?.toString() ?: "null"
        val minimum = minClientVersion?.let { "\"$it\"" } ?: "null"
        val inputDesc = listOf(
            """{"format": "TKP1", "format_version": 1, "sample_rate_hz": 10.0, "keypoint_count": 17,""",
            """ "features": ["x", "y", "confidence", "gap_indicator"], "input_name": "pose",""",
            """ "shape": ["T", 52], "min_frames": 16, "max_frames": 144000}""",
        ).joinToString("\n")
        val outputDesc = listOf(
            """{"coordinates": "source-frame", "kind": "window_classifier", "output_name": "window_probs",""",
            """ "shape": ["N", 4], "window_frames": 16, "window_stride": 8,""",
            """ "classes": ["background", "cork", "cork+gainer", "gainer"],""",
            """ "background_class": "background", "combo_separator": "+",""",
            """ "embedding": {"output_name": "window_embeddings", "shape": ["N", 68],""",
            """               "window_frames": 16, "window_stride": 8}}""",
        ).joinToString("\n")
        val valMetrics = """{"val_accuracy": 0.91, "n_val_windows": 5120}"""
        val nameMetrics = listOf(
            """{"cork": {"precision": 0.88, "recall": 0.79, "holdout_count": 24, "train_count": 310},""",
            """ "gainer": {"precision": null, "recall": null, "holdout_count": 2, "train_count": 41}}""",
        ).joinToString("\n")
        // The objects hold no backslashes, so quoting them escapes only their quotes.
        val jsonb = { obj: String ->
            if (!jsonbAsStrings) {
                obj
            } else {
                val compact = obj.split("\n").filter { it.isNotEmpty() }.joinToString(" ")
                "\"" + compact.replace("\"", "\\\"") + "\""
            }
        }
        return listOf(
            "{",
            """  "version": "$version",""",
            """  "model_type": "trick-detection",""",
            """  "taxonomy_version": 7,""",
            """  "r2_key": "models/$version.mlpackage.zip",""",
            """  "url": "${url(version)}",""",
            """  "sha256": "${sha256Hex(artifact)}",""",
            """  "byte_size": $size,""",
            """  "min_client_version": $minimum,""",
            """  "input_desc": ${jsonb(inputDesc)},""",
            """  "output_desc": ${jsonb(outputDesc)},""",
            """  "holdout_report_r2_key": "reports/$version-holdout.json",""",
            """  "training_run_id": "nightly-2026-10-07",""",
            """  "val_metrics": ${jsonb(valMetrics)},""",
            """  "name_metrics": ${jsonb(nameMetrics)},""",
            """  "vocabulary": [""",
            """    {"canonical": "cork", "aliases": ["cork", "cork 720", "corkscrew"]},""",
            """    {"canonical": "gainer", "aliases": ["gainer", "moon kick"]}""",
            """  ],""",
            """  "promoted_at": "2026-10-07T07:12:00.000Z"""",
            "}",
        ).joinToString("\n").toByteArray()
    }

    /** The presigned URL [json] serves for [version]. */
    fun url(version: String): URI =
        URI("https://r2.example.com/models/$version.mlpackage.zip?X-Amz-Expires=900&X-Amz-Signature=ab12")
}

class ModelUpdateTests {
    // MARK: - Helpers

    private val artifact = "fake-model-bytes".toByteArray()

    private val stores = mutableListOf<ModelUpdateStore>()

    @After
    fun tearDown() {
        stores.forEach { it.baseURL.deleteRecursively() }
    }

    private fun makeStore(): ModelUpdateStore {
        val dir = File(System.getProperty("java.io.tmpdir"), "ModelUpdateTests-${UUID.randomUUID()}")
        return ModelUpdateStore(dir).also { stores.add(it) }
    }

    private fun makeService(
        client: MockModelUpdateClient,
        store: ModelUpdateStore,
        baseURL: URI? = URI("https://farm.example.com"),
        clientVersion: String? = "1.1",
    ): ModelUpdateService<MockModelUpdateClient> =
        ModelUpdateService(baseURL = baseURL, client = client, store = store, clientVersion = clientVersion)

    private fun manifest(version: String, artifact: ByteArray? = null): ModelUpdateManifest =
        ModelUpdateManifest(FarmManifestFixture.json(version = version, artifact = artifact ?: this.artifact))

    /** The store's directory, by file name. */
    private fun files(store: ModelUpdateStore): Set<String> = store.baseURL.list()?.toSet() ?: emptySet()

    /** Runs one check against a manifest for [version] serving [artifact]. */
    private suspend fun check(
        version: String,
        store: ModelUpdateStore,
        client: MockModelUpdateClient = MockModelUpdateClient(),
    ): ModelUpdateError? {
        client.setManifest(FarmManifestFixture.json(version = version, artifact = artifact))
        client.setDownloadBytes(artifact)
        val service = makeService(client, store)
        service.checkForUpdates()
        return service.lastError
    }

    private inline fun <reified E : Throwable> assertThrows(message: String, body: () -> Unit): E {
        try {
            body()
        } catch (e: Throwable) {
            if (e is E) return e
            throw AssertionError("$message: expected ${E::class.simpleName}, got $e", e)
        }
        throw AssertionError("$message: expected ${E::class.simpleName}, nothing thrown")
    }

    // MARK: - Manifest

    /**
     * The manifest decodes from the farm's exact JSON, and keeps that JSON whole for whatever reads its other fields
     * later.
     */
    @Test
    fun manifestDecodesTheFarmsManifest() {
        val json = FarmManifestFixture.json(version = "trick-v1.3", artifact = artifact, minClientVersion = "0.2.0")
        val manifest = ModelUpdateManifest(json)
        assertEquals(ModelVersion("trick-v1.3"), manifest.version)
        assertEquals(FarmManifestFixture.url(version = "trick-v1.3"), manifest.url)
        assertEquals(FarmManifestFixture.sha256Hex(artifact), manifest.sha256)
        assertEquals(artifact.size, manifest.byteSize)
        assertEquals("0.2.0", manifest.minClientVersion)
        assertArrayEquals(json, manifest.json)
    }

    /** `byte_size` and `min_client_version` are nullable farm columns. */
    @Test
    fun manifestDecodesNullByteSizeAndMinimum() {
        val manifest = ModelUpdateManifest(
            FarmManifestFixture.json(version = "trick-v1.3", artifact = artifact, byteSize = null),
        )
        assertNull(manifest.byteSize)
        assertNull(manifest.minClientVersion)
    }

    /**
     * The farm's JSONB fields may arrive as JSON strings rather than objects; the manifest doesn't depend on them, so
     * it decodes either way.
     */
    @Test
    fun manifestDecodesWhenTheJSONBFieldsAreStrings() {
        val json = FarmManifestFixture.json(version = "trick-v1.3", artifact = artifact, jsonbAsStrings = true)
        val obj = Json.parseToJsonElement(json.decodeToString()).jsonObject
        val outputDesc = obj["output_desc"]
        assertTrue(
            "test setup: output_desc served as a string",
            outputDesc is JsonPrimitive && outputDesc.isString,
        )
        assertEquals(ModelVersion("trick-v1.3"), ModelUpdateManifest(json).version)
    }

    /**
     * The pre-contract shape (`downloadURL`, `fileName`) and a manifest without its `url` are invalid, not network
     * failures.
     */
    @Test
    fun manifestWithoutTheFieldsTheUpdateNeedsIsInvalid() {
        val preContract = listOf(
            """{"version": "2026.09.10-1", "downloadURL": "https://models.example.com/m.zip",""",
            """ "sha256": "abc123", "fileName": "m.zip"}""",
        ).joinToString("\n").toByteArray()
        val noURL = """{"version": "trick-v1.3", "sha256": "abc123", "byte_size": 4}""".toByteArray()
        for (json in listOf(preContract, noURL, "not json".toByteArray())) {
            val error = assertThrows<ModelUpdateError>(json.decodeToString()) { ModelUpdateManifest(json) }
            assertEquals("expected invalidManifest, got $error", ModelUpdateError.InvalidManifest, error)
        }
    }

    /**
     * `min_client_version` against the app's `versionName` (iOS's `CFBundleShortVersionString`), compared as dotted
     * numbers; anything that isn't one can't be shown to be compatible, so it doesn't admit the app.
     */
    @Test
    fun minClientVersionAdmitsOnlyAppsAtLeastIt() {
        val admitted: List<Pair<String?, String?>> = listOf(
            null to "1.1", null to null, "0.2.0" to "1.1", "1.1" to "1.1", "1.1.0" to "1.1", "1.1" to "1.1.0",
            "1.9" to "1.10",
        )
        val refused: List<Pair<String?, String?>> = listOf(
            "1.1.1" to "1.1", "2.4.0" to "1.1", "1.10" to "1.9", "v1" to "1.1", "1..1" to "1.1", "+1" to "2",
            "1.1" to null, "1.1" to "", "1.1" to "1.1 beta",
        )
        for ((pairs, admits) in listOf(admitted to true, refused to false)) {
            for ((minimum, client) in pairs) {
                val json = FarmManifestFixture.json(
                    version = "trick-v1.3", artifact = artifact, minClientVersion = minimum,
                )
                assertEquals(
                    "minimum ${minimum ?: "null"}, app ${client ?: "nil"}",
                    admits,
                    ModelUpdateManifest(json).admits(clientVersion = client),
                )
            }
        }
    }

    /**
     * The version names the store's files: farm versions pass; anything that could leave the directory, hide the file
     * or pass as a lookalike doesn't.
     */
    @Test
    fun onlyFileSafeVersionsAreValid() {
        for (valid in listOf("trick-v1.3", "trick-v1.3-rb1", "trick-v0.0-smoke", "2026.09.10-1")) {
            try {
                ModelUpdateStore.validate(ModelVersion(valid))
            } catch (e: Exception) {
                throw AssertionError("$valid: unexpected $e", e)
            }
        }
        for (invalid in listOf("", ".", "..", ".hidden", "../evil", "models/trick-v1.3", "trick v1.3", "мodel")) {
            assertThrows<Exception>(invalid) { ModelUpdateStore.validate(ModelVersion(invalid)) }
        }
    }

    // MARK: - Service

    /**
     * The whole path for a manifest exactly as the farm serves it: the model downloads from its presigned `url`, is
     * checked against its `byte_size` and `sha256`, and waits as the pending model under files named for its version,
     * its manifest kept beside it. Nothing is named after `r2_key`.
     */
    @Test
    fun aFarmManifestStagesItsModelEndToEnd() = runTest {
        val store = makeStore()
        val client = MockModelUpdateClient()
        val json = FarmManifestFixture.json(version = "trick-v1.3", artifact = artifact, minClientVersion = "0.2.0")
        client.setManifest(json)
        client.setDownloadBytes(artifact)

        val service = makeService(client, store)
        service.checkForUpdates()

        assertNull(service.lastError)
        assertEquals(listOf(URI("https://farm.example.com/api/models/current")), client.fetchedEndpoints())
        assertEquals(listOf(FarmManifestFixture.url(version = "trick-v1.3")), client.downloadRequests())

        val pending = store.pendingModel()
        assertNotNull(pending)
        assertEquals(ModelVersion("trick-v1.3"), pending!!.version)
        assertArrayEquals(artifact, pending.artifactURL.readBytes())
        assertArrayEquals(json, pending.manifestURL.readBytes())
        assertNull("nothing is active until the loader has loaded it", store.activeModel())
        assertEquals(
            setOf("staged-models.json", "trick-v1.3.mlpackage.zip", "trick-v1.3.manifest.json"),
            files(store),
        )
    }

    /** The farm's JSONB fields served as strings still stage the model. */
    @Test
    fun aManifestWithJSONBFieldsAsStringsStillStages() = runTest {
        val store = makeStore()
        val client = MockModelUpdateClient()
        client.setManifest(FarmManifestFixture.json(version = "trick-v1.3", artifact = artifact, jsonbAsStrings = true))
        client.setDownloadBytes(artifact)
        makeService(client, store).checkForUpdates()
        assertEquals(ModelVersion("trick-v1.3"), store.pendingModel()?.version)
    }

    /**
     * The previous model stays until the new one loads (`MODEL_CONTRACT.md` §4): staging leaves the active model and
     * its files alone, and only the loader's report of a successful load retires them.
     */
    @Test
    fun aNewModelKeepsTheActiveOneUntilItLoads() = runTest {
        val store = makeStore()
        val firstError = check("trick-v1.2", store)
        assertNull(firstError)
        store.markLoaded(ModelVersion("trick-v1.2"))
        val previous = store.activeModel()
        assertNotNull(previous)

        val secondError = check("trick-v1.3", store)
        assertNull(secondError)
        assertEquals(previous, store.activeModel())
        assertTrue(previous!!.artifactURL.exists())
        assertEquals(ModelVersion("trick-v1.3"), store.pendingModel()?.version)

        store.markLoaded(ModelVersion("trick-v1.3"))
        assertEquals(ModelVersion("trick-v1.3"), store.activeModel()?.version)
        assertNull(store.pendingModel())
        assertEquals(
            setOf("staged-models.json", "trick-v1.3.mlpackage.zip", "trick-v1.3.manifest.json"),
            files(store),
        )
    }

    /**
     * A model that doesn't load is deleted and the active one kept; the next poll fetches it again, as the contract's
     * failure fallback asks.
     */
    @Test
    fun aModelThatDoesntLoadIsDiscardedAndRetriedOnTheNextPoll() = runTest {
        val store = makeStore()
        check("trick-v1.2", store)
        store.markLoaded(ModelVersion("trick-v1.2"))
        val client = MockModelUpdateClient()
        check("trick-v1.3", store, client)

        store.discard(ModelVersion("trick-v1.3"))
        assertNull(store.pendingModel())
        assertEquals(ModelVersion("trick-v1.2"), store.activeModel()?.version)
        assertEquals(
            setOf("staged-models.json", "trick-v1.2.mlpackage.zip", "trick-v1.2.manifest.json"),
            files(store),
        )

        check("trick-v1.3", store, client)
        assertEquals(2, client.downloadRequests().size)
        assertEquals(ModelVersion("trick-v1.3"), store.pendingModel()?.version)
    }

    /**
     * A version the store already has, active or pending, isn't downloaded again: the check stays a cheap manifest
     * fetch on every launch.
     */
    @Test
    fun aVersionAlreadyStagedIsNotDownloadedAgain() = runTest {
        val store = makeStore()
        val client = MockModelUpdateClient()
        check("trick-v1.3", store, client)
        check("trick-v1.3", store, client)
        assertEquals("pending", 1, client.downloadRequests().size)

        store.markLoaded(ModelVersion("trick-v1.3"))
        check("trick-v1.3", store, client)
        assertEquals("active", 1, client.downloadRequests().size)
    }

    /**
     * Updating means a different version, not a greater one: a rollback's `-rb1` version and a lower-looking one both
     * download.
     */
    @Test
    fun anyDifferentVersionIsAnUpdate() = runTest {
        val store = makeStore()
        val client = MockModelUpdateClient()
        check("trick-v1.3", store, client)
        store.markLoaded(ModelVersion("trick-v1.3"))

        check("trick-v1.3-rb1", store, client)
        assertEquals(ModelVersion("trick-v1.3-rb1"), store.pendingModel()?.version)
        check("trick-v1.2", store, client)
        assertEquals(ModelVersion("trick-v1.2"), store.pendingModel()?.version)
        assertEquals(3, client.downloadRequests().size)
        assertFalse("the replaced pending model", files(store).contains("trick-v1.3-rb1.mlpackage.zip"))
    }

    /**
     * A manifest naming the active model again means a model staged since is no longer current: it is dropped, and
     * nothing downloads.
     */
    @Test
    fun aManifestNamingTheActiveModelDropsThePendingOne() = runTest {
        val store = makeStore()
        val client = MockModelUpdateClient()
        check("trick-v1.2", store, client)
        store.markLoaded(ModelVersion("trick-v1.2"))
        check("trick-v1.3", store, client)

        check("trick-v1.2", store, client)
        assertNull(store.pendingModel())
        assertEquals(ModelVersion("trick-v1.2"), store.activeModel()?.version)
        assertEquals(2, client.downloadRequests().size)
    }

    /**
     * An app older than `min_client_version` skips the model silently: no download, nothing staged, and no failure
     * recorded. A model meant for it downloads.
     */
    @Test
    fun anAppTooOldForTheModelSkipsItSilently() = runTest {
        val store = makeStore()
        val client = MockModelUpdateClient()
        client.setManifest(
            FarmManifestFixture.json(version = "trick-v2.0", artifact = artifact, minClientVersion = "2.4.0"),
        )
        client.setDownloadBytes(artifact)
        val service = makeService(client, store, clientVersion = "1.1")
        service.checkForUpdates()

        assertNull(service.lastError)
        assertTrue(client.downloadRequests().isEmpty())
        assertNull(store.pendingModel())

        client.setManifest(
            FarmManifestFixture.json(version = "trick-v1.3", artifact = artifact, minClientVersion = "1.1"),
        )
        service.checkForUpdates()
        assertEquals(1, client.downloadRequests().size)
        assertEquals(ModelVersion("trick-v1.3"), store.pendingModel()?.version)
    }

    /** Bytes of the wrong length fail on `byte_size` and stage nothing. */
    @Test
    fun byteSizeMismatchStagesNothing() = runTest {
        val store = makeStore()
        val client = MockModelUpdateClient()
        client.setManifest(
            FarmManifestFixture.json(version = "trick-v1.3", artifact = artifact, byteSize = artifact.size + 1),
        )
        client.setDownloadBytes(artifact)
        val service = makeService(client, store)
        service.checkForUpdates()

        assertNull(store.pendingModel())
        assertTrue(files(store).isEmpty())
        val lastError = service.lastError
        assertEquals("expected sizeMismatch, got $lastError", ModelUpdateError.SizeMismatch, lastError)
    }

    /** With no `byte_size`, the checksum alone vouches for the bytes. */
    @Test
    fun aNullByteSizeChecksOnlyTheChecksum() = runTest {
        val store = makeStore()
        val client = MockModelUpdateClient()
        client.setManifest(FarmManifestFixture.json(version = "trick-v1.3", artifact = artifact, byteSize = null))
        client.setDownloadBytes(artifact)
        makeService(client, store).checkForUpdates()
        assertEquals(ModelVersion("trick-v1.3"), store.pendingModel()?.version)
    }

    /**
     * Corrupt bytes must fail the checksum and stage nothing — the guard the whole "never break the app" contract rests
     * on, so the bytes are the right length and deliberately don't match the manifest hash.
     */
    @Test
    fun checkForUpdatesRejectsChecksumMismatch() = runTest {
        val store = makeStore()
        val client = MockModelUpdateClient()
        client.setManifest(FarmManifestFixture.json(version = "trick-v1.3", artifact = "real-bytes".toByteArray()))
        client.setDownloadBytes("fake-bytes".toByteArray())

        val service = makeService(client, store)
        service.checkForUpdates() // must not throw

        assertNull(store.pendingModel())
        assertNull(store.activeModel())
        val lastError = service.lastError
        assertEquals("expected checksumMismatch, got $lastError", ModelUpdateError.ChecksumMismatch, lastError)
    }

    /**
     * Any client failure surfaces as a swallowed error, never a throw — and a failed update must not disturb the models
     * already staged.
     */
    @Test
    fun checkForUpdatesFailsSilently() = runTest {
        val store = makeStore()
        check("trick-v1.2", store)
        store.markLoaded(ModelVersion("trick-v1.2"))
        val client = MockModelUpdateClient()
        client.setManifest(FarmManifestFixture.json(version = "trick-v1.3", artifact = artifact))
        client.setManifestError(ModelUpdateError.Network(underlying = "offline"))
        val service = makeService(client, store)
        service.checkForUpdates() // must not throw

        val active = store.activeModel()
        assertNotNull(active)
        assertEquals(ModelVersion("trick-v1.2"), active!!.version)
        assertArrayEquals(artifact, active.artifactURL.readBytes())
        assertNull(store.pendingModel())
        assertNotNull(service.lastError)
    }

    /** A manifest that doesn't decode is invalid, and nothing downloads. */
    @Test
    fun anUndecodableManifestIsInvalidBeforeDownload() = runTest {
        val store = makeStore()
        val client = MockModelUpdateClient()
        client.setManifest("""{"version": "2026.09.10-1", "downloadURL": "https://x.example/m"}""".toByteArray())
        client.setDownloadBytes(artifact)
        val service = makeService(client, store)
        service.checkForUpdates()

        assertTrue(client.downloadRequests().isEmpty())
        val lastError = service.lastError
        assertEquals("expected invalidManifest, got $lastError", ModelUpdateError.InvalidManifest, lastError)
    }

    /** A version that can't name a file in the store is refused before any bytes move, and nothing is written. */
    @Test
    fun anUnsafeVersionIsRejectedBeforeDownload() = runTest {
        for (version in listOf("../evil", "models/trick-v1.3", "мodel")) {
            val store = makeStore()
            val client = MockModelUpdateClient()
            val error = check(version, store, client)
            assertEquals("expected invalidManifest for $version, got $error", ModelUpdateError.InvalidManifest, error)
            assertTrue(version, client.downloadRequests().isEmpty())
            assertFalse(version, store.baseURL.exists())
        }
    }

    /** Before the farm's first promotion there is nothing to fetch: no download, and no failure recorded. */
    @Test
    fun noModelPublishedIsNotAFailure() = runTest {
        val store = makeStore()
        val client = MockModelUpdateClient()
        val service = makeService(client, store)
        service.checkForUpdates()

        assertEquals(1, client.fetchedEndpoints().size)
        assertTrue(client.downloadRequests().isEmpty())
        assertNull(service.lastError)
    }

    /**
     * A cancelled check is a deliberate stop, not a failed update: a [CancellationException] thrown mid-check must not
     * be recorded on `lastError` where it would be misreported as an update failure — boxing it into
     * `Network(underlying)` would fail this.
     */
    @Test
    fun checkForUpdatesIgnoresCancellationError() = runTest {
        val store = makeStore()
        val client = MockModelUpdateClient()
        client.setManifest(FarmManifestFixture.json(version = "trick-v1.3", artifact = artifact))
        client.setManifestError(CancellationException())

        val service = makeService(client, store)
        service.checkForUpdates() // must not throw

        assertNull(service.lastError)
    }

    /** No configured endpoint means no network at all — the service is inert until the endpoint is set. */
    @Test
    fun checkForUpdatesIsNoOpWithoutEndpoint() = runTest {
        val store = makeStore()
        val client = MockModelUpdateClient()
        val service = makeService(client, store, baseURL = null)
        service.checkForUpdates()
        assertTrue(client.fetchedEndpoints().isEmpty())
        assertNull(service.lastError)
    }

    /**
     * Two overlapping checks must not both hit the network: the second is suppressed while the first is in flight, so
     * one foreground-bounce costs a single manifest fetch instead of two downloads racing.
     */
    @Test
    fun overlappingChecksAreSuppressed() = runTest {
        val store = makeStore()
        val client = MockModelUpdateClient()
        client.setManifest(FarmManifestFixture.json(version = "trick-v1.3", artifact = artifact))
        client.setDownloadBytes(artifact)
        // Park the first check inside its download instead of racing it: the gate holds the check — and the service's
        // in-flight lock — open until the test resumes it, so the second check below provably overlaps the first.
        // Structural overlap, not scheduling luck.
        client.armDownloadSuspension()
        val service = makeService(client, store)

        val first = launch(Dispatchers.Default) {
            service.checkForUpdates()
            client.checkReturned()
        }
        if (!client.downloadParked()) {
            first.join()
            fail("the first check returned without reaching its download")
        }

        service.checkForUpdates() // must be suppressed, not queued
        client.releaseDownloadSuspension()
        first.join()

        assertEquals(1, client.fetchedEndpoints().size)
    }

    // MARK: - Configuration

    /**
     * Absent, blank, and non-https endpoint values all keep OTA updates disabled. The service-level no-op test covers
     * the `null` path end to end; this pins the parsing rule itself.
     */
    @Test
    fun endpointParseDisablesUpdatesWithoutValidHTTPSEndpoint() {
        assertNull(ModelUpdateConfiguration.parseEndpoint(null))
        assertNull(ModelUpdateConfiguration.parseEndpoint(""))
        assertNull(ModelUpdateConfiguration.parseEndpoint("   \n "))
        assertNull(ModelUpdateConfiguration.parseEndpoint("http://models.example.com"))
        assertNull(ModelUpdateConfiguration.parseEndpoint("not a url"))
        assertEquals(
            URI("https://models.example.com"),
            ModelUpdateConfiguration.parseEndpoint("https://models.example.com"),
        )
        // A leading/trailing-blank https value still counts as configured.
        assertEquals(
            URI("https://models.example.com"),
            ModelUpdateConfiguration.parseEndpoint("  https://models.example.com\n"),
        )
    }

    // MARK: - Store

    /** The store refuses an unsafe version itself, even without the service's check in the loop, and writes nothing. */
    @Test
    fun storeStageRejectsAnUnsafeVersion() {
        val store = makeStore()
        val hostile = ModelUpdateManifest(FarmManifestFixture.json(version = "../evil", artifact = artifact))
        val error = assertThrows<ModelUpdateError>("stage") { store.stage(artifact, hostile) }
        assertEquals("expected invalidManifest, got $error", ModelUpdateError.InvalidManifest, error)
        assertFalse(store.baseURL.exists())
    }

    /**
     * A loader that finishes loading a model an update has since replaced changes nothing: the newer model stays
     * pending and the active one stays active, files and all.
     */
    @Test
    fun markingAModelNoLongerPendingChangesNothing() {
        val store = makeStore()
        store.stage(artifact, manifest("trick-v1.2"))
        store.markLoaded(ModelVersion("trick-v1.2"))
        store.stage(artifact, manifest("trick-v1.3"))
        // The loader reads trick-v1.3; an update replaces it with trick-v1.4.
        store.stage(artifact, manifest("trick-v1.4"))

        store.markLoaded(ModelVersion("trick-v1.3"))
        assertEquals(ModelVersion("trick-v1.2"), store.activeModel()?.version)
        assertEquals(ModelVersion("trick-v1.4"), store.pendingModel()?.version)
        store.discard(ModelVersion("trick-v1.3"))
        assertEquals(ModelVersion("trick-v1.4"), store.pendingModel()?.version)
        assertEquals(
            setOf(
                "staged-models.json", "trick-v1.2.mlpackage.zip", "trick-v1.2.manifest.json",
                "trick-v1.4.mlpackage.zip", "trick-v1.4.manifest.json",
            ),
            files(store),
        )
    }

    /** Staging the active model's own version keeps its files and leaves nothing pending. */
    @Test
    fun stagingTheActiveVersionKeepsItsFiles() {
        val store = makeStore()
        store.stage(artifact, manifest("trick-v1.3"))
        store.markLoaded(ModelVersion("trick-v1.3"))
        store.stage(artifact, manifest("trick-v1.3"))

        assertNull(store.pendingModel())
        val active = store.activeModel()
        assertNotNull(active)
        assertArrayEquals(artifact, active!!.artifactURL.readBytes())
    }

    /**
     * An unreadable record must not wedge the store: it reads as nothing staged, and the next stage rewrites it and
     * clears what the directory held, files of another schema included.
     */
    @Test
    fun anUnreadableRecordOrAnotherSchemasFilesHeal() {
        val store = makeStore()
        store.baseURL.mkdirs()
        File(store.baseURL, "staged-models.json").writeText("{not json")
        File(store.baseURL, "active-model.json").writeText("""{"version": "2026.09.10", "fileName": "m.tflite"}""")
        File(store.baseURL, "m.tflite").writeText("old")
        assertNull(store.activeModel())
        assertNull(store.pendingModel())

        store.stage(artifact, manifest("trick-v1.3"))
        assertEquals(ModelVersion("trick-v1.3"), store.pendingModel()?.version)
        assertEquals(
            setOf("staged-models.json", "trick-v1.3.mlpackage.zip", "trick-v1.3.manifest.json"),
            files(store),
        )
    }

    /** A record naming a model whose artifact is gone reads as no model. */
    @Test
    fun aRecordWithoutItsArtifactIsNoModel() {
        val store = makeStore()
        store.stage(artifact, manifest("trick-v1.3"))
        val pending = store.pendingModel()
        assertNotNull(pending)
        assertTrue(pending!!.artifactURL.delete())
        assertNull(store.pendingModel())
    }

    // MARK: - Client

    /**
     * Model bytes are trust material: the client refuses to fetch or download over plain http, before any bytes move.
     */
    @Test
    fun clientRequiresHTTPS() = runTest {
        val client = HttpModelUpdateClient()
        try {
            client.fetchManifest(URI("http://farm.example.com/api/models/current"))
            fail("expected endpointNotHTTPS")
        } catch (_: ModelUpdateError.EndpointNotHTTPS) {
            // expected
        }
        try {
            client.downloadModel(URI("http://r2.example.com/m.zip"))
            fail("expected endpointNotHTTPS")
        } catch (_: ModelUpdateError.EndpointNotHTTPS) {
            // expected
        }
    }

    /**
     * The farm's statuses: a 200's body is the manifest, its `404 NO_MODEL` means nothing is published, and any other
     * status is a failure.
     */
    @Test
    fun clientReadsTheFarmsStatuses() {
        val response = { status: Int -> HttpResponse(statusCode = status) }
        val manifest = FarmManifestFixture.json(version = "trick-v1.3", artifact = artifact)
        assertArrayEquals(manifest, HttpModelUpdateClient.manifestBody(manifest, response(200)))

        val noModel = """{"error":{"code":"NO_MODEL","message":"no model yet","details":{}}}""".toByteArray()
        assertNull(HttpModelUpdateClient.manifestBody(noModel, response(404)))

        val notFound = """{"error":{"code":"NOT_FOUND","message":"not found","details":{}}}""".toByteArray()
        for ((body, status) in listOf(notFound to 404, ByteArray(0) to 500, manifest to 403)) {
            val error = assertThrows<ModelUpdateError>("$status") {
                HttpModelUpdateClient.manifestBody(body, response(status))
            }
            assertTrue("expected network for $status, got $error", error is ModelUpdateError.Network)
        }
    }
}
