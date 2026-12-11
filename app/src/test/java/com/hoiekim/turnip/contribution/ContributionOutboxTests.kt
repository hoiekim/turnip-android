package com.hoiekim.turnip.contribution

import com.hoiekim.turnip.foundation.AppDirectories
import com.hoiekim.turnip.foundation.HttpResponse
import com.hoiekim.turnip.foundation.HttpTransport
import com.hoiekim.turnip.foundation.InMemoryKeyValueStore
import com.hoiekim.turnip.foundation.TimeInterval
import com.hoiekim.turnip.foundation.uuidString
import com.hoiekim.turnip.profile.LibraryClip
import com.hoiekim.turnip.settings.TurnipSettingsStore
import com.hoiekim.turnip.trickdetection.TrickWindow
import com.hoiekim.turnip.trickmodel.ModelProposal
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExecutorCoroutineDispatcher
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.URI
import java.nio.file.Files
import java.time.Instant
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/** Records each retry wait, then holds it until something cuts it short. */
private class RetryWaits {
    private val lock = ReentrantLock()
    private val recorded = mutableListOf<TimeInterval>()

    val delays: List<TimeInterval>
        get() = lock.withLock { recorded.toList() }

    fun record(delay: TimeInterval) {
        lock.withLock { recorded += delay }
    }

    suspend fun hold(delay: TimeInterval) {
        record(delay)
        delay(60_000)
    }
}

private class Latch {
    private val value = AtomicBoolean(false)

    val isSet: Boolean
        get() = value.get()

    fun set() = value.set(true)
}

/** Main-thread state, as iOS's `@MainActor` tests: each test runs on a main dispatcher of its own thread. */
class ContributionOutboxTests {
    private val videoID = "ab".repeat(32)
    private val otherVideoID = "cd".repeat(32)
    private val clipID = UUID.fromString("8F0E2C4A-1B2D-4E5F-9A0B-1C2D3E4F5A6B")
    private val otherClipID = UUID.fromString("1A0E2C4A-1B2D-4E5F-9A0B-1C2D3E4F5A6B")
    private val cork = listOf(ClipName("cork", LabelOrigin.typed))
    private val distantPast = Instant.parse("0001-01-01T00:00:00Z")

    private lateinit var directory: File
    private lateinit var mainThread: ExecutorCoroutineDispatcher
    private val outboxes = mutableListOf<ContributionOutbox>()
    private val waits = RetryWaits()

    @Before
    fun setUp() {
        directory = File(Files.createTempDirectory("turnip-outbox-test-").toFile(), "outbox")
        mainThread = Executors.newSingleThreadScheduledExecutor().asCoroutineDispatcher()
        Dispatchers.setMain(mainThread)
    }

    @After
    fun tearDown() {
        runBlocking(Dispatchers.Main) {
            withTimeout(10_000) {
                for (outbox in outboxes) outbox.cancelAll()
            }
            outboxes.forEach { it.close() }
        }
        outboxes.clear()
        Dispatchers.resetMain()
        mainThread.close()
        directory.parentFile.deleteRecursively()
    }

    private fun test(body: suspend CoroutineScope.() -> Unit) = runBlocking(Dispatchers.Main) { body() }

    // Fixtures

    private fun account(
        client: FarmClient,
        signedInAs: String? = "user-1",
        consentedAs: String? = "user-1",
    ): FarmAccount {
        val credentials = FarmCredentials(MemorySecrets())
        if (consentedAs != null) {
            credentials.signedIn(sessionToken = "tok", userID = consentedAs)
            credentials.agreeAndRecordOnFarm()
            credentials.signedOut()
        }
        if (signedInAs != null) credentials.signedIn(sessionToken = "tok", userID = signedInAs)
        return FarmAccount(client = client, credentials = credentials)
    }

    private fun settings(contributes: Boolean = true): TurnipSettingsStore {
        val store = TurnipSettingsStore(defaults = InMemoryKeyValueStore())
        store.contributesClips = contributes
        return store
    }

    private fun outbox(
        account: FarmAccount,
        settings: TurnipSettingsStore? = null,
        savedClip: ((UUID) -> LibraryClip?)? = null,
        now: () -> Instant = { Instant.now() },
        sleep: (suspend (TimeInterval) -> Unit)? = null,
    ): ContributionOutbox {
        val waits = waits
        val outbox = ContributionOutbox(
            account = account,
            settings = settings ?: settings(),
            store = ContributionOutboxStore(directory),
            savedClip = savedClip ?: { saved(it, names = cork) },
            vocabulary = { TrickVocabulary.seed },
            now = now,
            sleep = sleep ?: { waits.hold(it) },
        )
        outboxes += outbox
        return outbox
    }

    private fun saved(id: UUID, names: List<ClipName>, isMe: Boolean = true): LibraryClip = LibraryClip(
        id = id,
        sourceAssetID = "asset",
        startTime = 1.0,
        endTime = 2.0,
        exportAssetID = "export",
        names = names,
        isMe = isMe,
        isAutoDetected = true,
        recordedAt = distantPast,
        savedAt = distantPast,
    )

    private fun clip(id: UUID = clipID): ClipContribution = ClipContribution(
        clipID = id,
        window = TrickWindow(startTime = 1.0, endTime = 2.0),
        autoDetected = true,
        names = cork,
    )

    private fun source(videoID: String = this.videoID, clips: List<ClipContribution> = listOf(clip())) =
        SourceContribution(
            videoID = videoID,
            pose = ContributionPose(sampleRate = 10f, slots = List(30) { List(51) { 0.5f } }),
            clips = clips,
        )

    private fun registered(videoID: String = this.videoID): ScriptedFarm.Reply = ScriptedFarm.Reply(
        status = 200,
        body = """{"source_id":"$videoID","r2_key":"poses/x.tkp1.gz","upload_url":"https://r2.test/put",""" +
            """"upload_expires_at":"2026-10-06T08:00:00Z","blob_present":true}""",
    )

    private val clipsTaken = ScriptedFarm.Reply(status = 200, body = """{"clips":[]}""")
    private val consentTaken = ScriptedFarm.Reply(status = 204, body = "")

    private fun readBack(ids: List<UUID> = listOf(clipID), names: String = "cork"): ScriptedFarm.Reply {
        val clips = ids.map { id ->
            """{"id":"${id.uuidString.lowercase()}","start_frame":10,"end_frame":20,""" +
                """"labels":[{"name":"$names","origin":"typed"}]}"""
        }
        return ScriptedFarm.Reply(
            status = 200,
            body = """{"source":{"id":"x","frame_count":30,"sha256":"d"},"clips":[${clips.joinToString(",")}]}""",
        )
    }

    private fun delivered(videoID: String = this.videoID, ids: List<UUID> = listOf(clipID)): List<ScriptedFarm.Reply> =
        listOf(registered(videoID), clipsTaken, readBack(ids))

    private fun refusal(status: Int, code: String, headers: Map<String, String> = emptyMap()): ScriptedFarm.Reply =
        ScriptedFarm.Reply(status = status, body = """{"error":{"code":"$code","message":"m"}}""", headers = headers)

    /**
     * Answers nothing until cancelled, and says when a request has reached it, so a test can stop an upload that is
     * really under way rather than one that hasn't started.
     */
    private fun stalledClient(reached: Latch): FarmClient = FarmClient(
        baseURL = URI("https://farm.test"),
        transport = HttpTransport { _ ->
            reached.set()
            delay(60_000)
            throw SocketTimeoutException("The request timed out.")
        },
    )

    private fun filesOnDisk(): List<String> = directory.list()?.toList() ?: emptyList()

    /** Well under [RetryWaits]' hold, so an outbox left retrying fails here instead of finishing late or hanging. */
    private suspend fun settled(outbox: ContributionOutbox) {
        eventually("the outbox goes idle") { outbox.drain == null }
    }

    private fun labelsJSON(name: String, origin: String): JsonArray = JsonArray(
        listOf(
            buildJsonObject {
                put("name", name)
                put("origin", origin)
            },
        ),
    )

    // Sending

    @Test
    fun aQueuedJobGoesOutAndLeavesTheQueue() = test {
        val farm = ScriptedFarm(delivered())
        val outbox = outbox(account(farm.client))

        outbox.enqueue(source())
        settled(outbox)

        assertEquals(listOf("POST /api/sources", "POST /api/clips", "GET /api/sources/$videoID"), farm.calls)
        assertTrue(outbox.jobs.isEmpty())
        assertEquals(emptyList<String>(), filesOnDisk())
    }

    /**
     * The Confirm path: agreeing covers this save and every later one, so the same account's next save needs no
     * sheet. The farm records the agreement, with the disclosure's version and the age confirmation, before anything
     * is uploaded.
     */
    @Test
    fun confirmRecordsTheAgreementOnTheFarmBeforeSending() = test {
        val farm = ScriptedFarm(listOf(consentTaken) + delivered())
        val account = account(farm.client, consentedAs = null)
        val outbox = outbox(account)
        assertFalse(account.credentials.hasConsented)

        outbox.confirm(source())
        settled(outbox)

        assertTrue(account.credentials.hasConsented)
        assertTrue(account.credentials.farmHasRecordedConsent)
        assertEquals(
            listOf("POST /api/consent", "POST /api/sources", "POST /api/clips", "GET /api/sources/$videoID"),
            farm.calls,
        )
        val request = unwrap(farm.requests.firstOrNull())
        val body = request.jsonBody()
        assertEquals(ContributionDisclosure.version, body["disclosure_version"]?.jsonPrimitive?.int)
        assertEquals(true, body["age_confirmed"]?.jsonPrimitive?.boolean)
        assertEquals("Bearer tok", request.header("Authorization"))
        assertTrue(outbox.jobs.isEmpty())
    }

    /**
     * The Confirm of the save that offers contributing, with Contribute named clips still off: agreeing turns it on,
     * and this save's clips go out with the agreement.
     */
    @Test
    fun confirmTurnsTheSwitchOn() = test {
        val farm = ScriptedFarm(listOf(consentTaken) + delivered())
        val settings = settings(contributes = false)
        val outbox = outbox(account(farm.client, consentedAs = null), settings = settings)
        outbox.cancelAll()

        outbox.confirm(source())
        settled(outbox)

        assertTrue(settings.contributesClips)
        assertEquals(
            listOf("POST /api/consent", "POST /api/sources", "POST /api/clips", "GET /api/sources/$videoID"),
            farm.calls,
        )
        assertTrue(outbox.jobs.isEmpty())
    }

    /** The farm records the agreement once; later jobs go straight to their sources. */
    @Test
    fun theFarmRecordsTheAgreementOnce() = test {
        val farm = ScriptedFarm(listOf(consentTaken) + delivered() + delivered(otherVideoID))
        val account = account(farm.client, consentedAs = null)
        account.credentials.recordConsent()
        val outbox = outbox(account)

        outbox.enqueue(source())
        outbox.enqueue(source(otherVideoID))
        settled(outbox)

        assertEquals(1, farm.calls.count { it == "POST /api/consent" })
        assertEquals(7, farm.calls.size)
        assertTrue(outbox.jobs.isEmpty())
    }

    /** The agreement didn't reach the farm, so nothing else is sent: the job waits for a retry. */
    @Test
    fun nothingIsUploadedUntilTheFarmHasTheAgreement() = test {
        val farm = ScriptedFarm(listOf(refusal(500, "INTERNAL")))
        val account = account(farm.client, consentedAs = null)
        account.credentials.recordConsent()
        val outbox = outbox(account)

        outbox.enqueue(source())
        eventually("the consent call fails") { farm.calls.isNotEmpty() && waits.delays.size == 1 }

        assertEquals(listOf("POST /api/consent"), farm.calls)
        assertFalse(account.credentials.farmHasRecordedConsent)
        assertEquals(1, outbox.jobs.size)
    }

    /**
     * The farm needs a newer agreement: the one here is withdrawn, so the next save shows the sheet, and the job waits
     * rather than being dropped.
     */
    @Test
    fun consentRequiredAsksAgainAndKeepsTheJob() = test {
        val farm = ScriptedFarm(listOf(refusal(403, "CONSENT_REQUIRED")))
        val account = account(farm.client)
        val outbox = outbox(account)

        outbox.enqueue(source())
        settled(outbox)

        assertEquals(listOf("POST /api/sources"), farm.calls)
        assertFalse(account.credentials.hasConsented)
        assertFalse(account.credentials.farmHasRecordedConsent)
        assertEquals(1, outbox.jobs.size)
    }

    /** Contribution is off in this country: the switch goes off, which empties the queue. */
    @Test
    fun regionUnavailableTurnsContributingOff() = test {
        val farm = ScriptedFarm(listOf(refusal(403, "REGION_UNAVAILABLE")))
        val settings = settings()
        val account = account(farm.client, consentedAs = null)
        account.credentials.recordConsent()
        val outbox = outbox(account, settings = settings)

        outbox.enqueue(source())
        eventually("the switch goes off and the queue empties") {
            !settings.contributesClips && outbox.jobs.isEmpty() && outbox.drain == null && filesOnDisk().isEmpty()
        }

        assertEquals(listOf("POST /api/consent"), farm.calls)
    }

    /** Killed mid-upload: the next launch's outbox finds the job on disk and finishes it. */
    @Test
    fun aJobOutlivesTheAppAndGoesOutOnTheNextLaunch() = test {
        val farm = ScriptedFarm(emptyList())
        val first = outbox(account(farm.client, signedInAs = null))
        first.enqueue(source())
        settled(first)
        assertEquals("signed out, nothing goes", emptyList<String>(), farm.calls)
        assertEquals(1, filesOnDisk().size)

        farm.script(delivered())
        val second = outbox(account(farm.client))
        second.resume()
        settled(second)

        assertEquals(3, farm.calls.size)
        assertEquals(emptyList<String>(), filesOnDisk())
    }

    @Test
    fun jobsGoOldestFirst() = test {
        val farm = ScriptedFarm(emptyList())
        val early = referenceDate(1_000.0)
        val store = ContributionOutboxStore(directory)
        val later = early.plusSeconds(60)
        store.write(OutboxJob(id = UUID.randomUUID(), enqueuedAt = later, source = source(otherVideoID)))
        store.write(OutboxJob(id = UUID.randomUUID(), enqueuedAt = early, source = source()))
        farm.script(delivered() + delivered(otherVideoID))

        val outbox = outbox(account(farm.client), now = { early })
        outbox.resume()
        settled(outbox)

        assertEquals(
            listOf("GET /api/sources/$videoID", "GET /api/sources/$otherVideoID"),
            farm.calls.filter { it.startsWith("GET") },
        )
    }

    // Retrying

    /**
     * An interrupted upload stays queued, and sending again doesn't wait out the backoff once something says it may
     * work: `resume()` is what foreground and network-back both call.
     */
    @Test
    fun anInterruptedUploadResumesWithoutWaitingOutTheBackoff() = test {
        val farm = ScriptedFarm(emptyList())
        val outbox = outbox(account(farm.client))

        outbox.enqueue(source())
        eventually("the first wait") { waits.delays == listOf(30.0) }
        assertEquals(1, outbox.jobs.size)
        assertEquals(1, filesOnDisk().size)

        farm.script(delivered())
        outbox.resume()
        settled(outbox)

        assertTrue(outbox.jobs.isEmpty())
        assertEquals(emptyList<String>(), filesOnDisk())
    }

    /** Only a connection coming back is news; a path update while already online isn't a reason to retry. */
    @Test
    fun theNetworkComingBackResumesWithoutWaitingOutTheBackoff() = test {
        val farm = ScriptedFarm(emptyList())
        val outbox = outbox(account(farm.client))
        outbox.enqueue(source())
        eventually("the first wait") { waits.delays == listOf(30.0) }
        val calls = farm.calls.size

        outbox.networkChanged(isOnline = true)
        delay(50)
        assertEquals("still online, so nothing changed", calls, farm.calls.size)

        farm.script(delivered())
        outbox.networkChanged(isOnline = false)
        outbox.networkChanged(isOnline = true)
        settled(outbox)

        assertTrue(outbox.jobs.isEmpty())
    }

    @Test
    fun repeatedFailuresWaitLongerEachTime() = test {
        val farm = ScriptedFarm(emptyList())
        val waits = RetryWaits()
        val delivered = delivered()
        val outbox = outbox(account(farm.client), sleep = { delay ->
            waits.record(delay)
            if (waits.delays.size == 3) farm.script(delivered)
        })

        outbox.enqueue(source())
        settled(outbox)

        assertEquals(listOf(30.0, 60.0, 120.0), waits.delays)
        assertTrue(outbox.jobs.isEmpty())
    }

    @Test
    fun backoffDoublesToAnHour() {
        assertEquals(
            listOf(30.0, 60.0, 120.0, 240.0, 480.0, 960.0, 1920.0, 3600.0, 3600.0),
            (1..9).map { ContributionOutbox.backoff(it) },
        )
    }

    /** `Retry-After` is the farm's to set: neither the backoff nor a foreground retries sooner. */
    @Test
    fun aFarmThatAsksForTimeGetsIt() = test {
        val farm = ScriptedFarm(listOf(refusal(429, "RATE_LIMITED", headers = mapOf("Retry-After" to "120"))))
        val outbox = outbox(account(farm.client))

        outbox.enqueue(source())
        eventually("the farm's wait") { waits.delays == listOf(120.0) }
        val calls = farm.calls.size
        outbox.resume()
        delay(50)

        assertEquals(calls, farm.calls.size)
    }

    /** The farm answered 200 but kept other names: not delivered, so it stays queued. */
    @Test
    fun aReadBackWithoutTheNamesSentKeepsTheJob() = test {
        val farm = ScriptedFarm(listOf(registered(), clipsTaken, readBack(names = "gainer")))
        val outbox = outbox(account(farm.client))

        outbox.enqueue(source())
        eventually("a retry wait") { waits.delays == listOf(30.0) }

        assertEquals(1, outbox.jobs.size)
    }

    @Test
    fun aJobThatKeepsFailingDoesNotHoldUpTheNext() = test {
        val farm = ScriptedFarm(listOf(refusal(500, "INTERNAL")) + delivered(otherVideoID))
        val store = ContributionOutboxStore(directory)
        val first = OutboxJob(id = UUID.randomUUID(), enqueuedAt = Instant.now().minusSeconds(60), source = source())
        store.write(first)
        store.write(OutboxJob(id = UUID.randomUUID(), enqueuedAt = Instant.now(), source = source(otherVideoID)))

        val outbox = outbox(account(farm.client))
        outbox.resume()
        eventually("a retry wait") { waits.delays == listOf(30.0) }

        assertEquals(listOf(first.id), outbox.jobs.map { it.id })
    }

    @Test
    fun aJobPastItsMaximumAgeIsGivenUpOn() = test {
        val farm = ScriptedFarm(emptyList())
        val start = referenceDate(1_000.0)
        val store = ContributionOutboxStore(directory)
        store.write(OutboxJob(id = UUID.randomUUID(), enqueuedAt = start, source = source()))

        val expired = start.plusSeconds(ContributionOutbox.maximumAge.toLong() + 1)
        val outbox = outbox(account(farm.client), now = { expired })
        outbox.resume()
        settled(outbox)

        assertEquals(emptyList<String>(), farm.calls)
        assertEquals(emptyList<String>(), filesOnDisk())
    }

    // What a failure means

    private fun disposition(status: Int, code: String): ContributionOutbox.Disposition {
        val body = """{"error":{"code":"$code","message":"m"}}""".encodeToByteArray()
        return ContributionOutbox.disposition(FarmClient.error(HttpResponse(statusCode = status), body))
    }

    /**
     * From the farm's own envelopes, so `INTERNAL`, which arrives as a `Rejected` like the refusals do, stays
     * retryable.
     */
    @Test
    fun onlyWhatTheFarmWillNeverAcceptIsDropped() {
        val drop = ContributionOutbox.Disposition.Drop
        val retry = ContributionOutbox.Disposition.Retry(after = null)
        assertEquals(drop, disposition(422, "VALIDATION_ERROR"))
        assertEquals(drop, disposition(422, "UNSUPPORTED_FORMAT"))
        assertEquals(drop, disposition(404, "NOT_FOUND"))
        assertEquals(drop, disposition(409, "SOURCE_ALREADY_CLAIMED"))
        assertEquals(drop, disposition(403, "ACCOUNT_BLOCKED"))
        assertEquals(drop, disposition(422, "UNKNOWN_LABEL"))
        assertEquals(drop, ContributionOutbox.disposition(PoseEncodingError()))

        assertEquals(retry, disposition(500, "INTERNAL"))
        assertEquals(retry, disposition(422, "BLOB_MISSING"))
        assertEquals(retry, disposition(422, "BLOB_DIGEST_MISMATCH"))
        assertEquals(retry, disposition(503, "APPLE_UNAVAILABLE"))
        assertEquals(retry, disposition(503, "GOOGLE_UNAVAILABLE"))
        assertEquals(retry, ContributionOutbox.disposition(FarmError.Http(status = 403)))
        val offline = IOException("The Internet connection appears to be offline.")
        assertEquals(retry, ContributionOutbox.disposition(offline))
        assertEquals(retry, ContributionOutbox.disposition(CancellationException()))

        assertEquals(ContributionOutbox.Disposition.SignIn, disposition(401, "UNAUTHENTICATED"))
        assertEquals(ContributionOutbox.Disposition.ConsentRequired, disposition(403, "CONSENT_REQUIRED"))
        assertEquals(ContributionOutbox.Disposition.RegionUnavailable, disposition(403, "REGION_UNAVAILABLE"))
    }

    @Test
    fun aRefusedJobIsDroppedAndTheNextStillGoes() = test {
        val farm = ScriptedFarm(listOf(refusal(422, "VALIDATION_ERROR")) + delivered(otherVideoID))
        val store = ContributionOutboxStore(directory)
        store.write(OutboxJob(id = UUID.randomUUID(), enqueuedAt = Instant.now().minusSeconds(60), source = source()))
        store.write(OutboxJob(id = UUID.randomUUID(), enqueuedAt = Instant.now(), source = source(otherVideoID)))

        val outbox = outbox(account(farm.client))
        outbox.resume()
        settled(outbox)

        assertEquals(4, farm.calls.size)
        assertTrue(outbox.jobs.isEmpty())
        assertEquals(emptyList<String>(), filesOnDisk())
        assertEquals(emptyList<TimeInterval>(), waits.delays)
    }

    // Sessions and consent

    /** A `401` signs the app out and leaves the job for the next sign-in, which sends it. */
    @Test
    fun anExpiredSessionWaitsForTheNextSignIn() = test {
        val farm = ScriptedFarm(listOf(refusal(401, "UNAUTHENTICATED")))
        val account = account(farm.client)
        val outbox = outbox(account)

        outbox.enqueue(source())
        settled(outbox)

        assertFalse(account.isSignedIn)
        assertEquals(1, outbox.jobs.size)
        assertEquals(1, filesOnDisk().size)
        assertEquals("nothing to retry until someone signs in", emptyList<TimeInterval>(), waits.delays)

        farm.script(delivered())
        account.signedIn(sessionToken = "fresh", userID = "user-1")
        eventually("the job leaves the queue") { outbox.jobs.isEmpty() }

        assertEquals("Bearer fresh", farm.requests.lastOrNull()?.header("Authorization"))
    }

    /** A `401` for a session already replaced says nothing about the one now held, so the job tries again under it. */
    @Test
    fun aLate401DoesNotEndANewerSession() = test {
        val farm = ScriptedFarm(listOf(refusal(401, "UNAUTHENTICATED")))
        val credentials = FarmCredentials(MemorySecrets())
        credentials.signedIn(sessionToken = "old", userID = "user-1")
        credentials.agreeAndRecordOnFarm()
        val client = FarmClient(
            baseURL = URI("https://farm.test"),
            transport = HttpTransport { request ->
                credentials.signedIn(sessionToken = "new", userID = "user-1")
                farm.client.transport.send(request)
            },
        )
        val account = FarmAccount(client = client, credentials = credentials)
        val outbox = outbox(account)

        outbox.enqueue(source())
        eventually("a retry wait") { waits.delays == listOf(30.0) }
        assertTrue(account.isSignedIn)
        assertEquals("new", credentials.sessionToken)

        outbox.resume()
        eventually("a try under the new session") { farm.requests.size == 2 }
        assertEquals("Bearer new", farm.requests.lastOrNull()?.header("Authorization"))
    }

    /** A stopped upload can take a moment to unwind. A resume landing in that moment isn't lost. */
    @Test
    fun aResumeDuringAStopStillSends() = test {
        val farm = ScriptedFarm(emptyList())
        val reached = Latch()
        val released = Latch()
        val credentials = FarmCredentials(MemorySecrets())
        credentials.signedIn(sessionToken = "tok", userID = "user-1")
        credentials.agreeAndRecordOnFarm()
        // Ignores cancellation, as a request already on the wire does (Swift's `Task.yield()` loop).
        val client = FarmClient(
            baseURL = URI("https://farm.test"),
            transport = HttpTransport { request ->
                withContext(NonCancellable) {
                    reached.set()
                    while (!released.isSet) yield()
                    farm.client.transport.send(request)
                }
            },
        )
        val account = FarmAccount(client = client, credentials = credentials)
        val outbox = outbox(account)
        outbox.enqueue(source())
        eventually("an upload under way") { reached.isSet }

        account.sessionEnded()
        delay(20)
        account.signedIn(sessionToken = "tok", userID = "user-1")
        delay(20)
        farm.script(listOf(refusal(500, "INTERNAL")) + delivered())
        released.set()
        eventually("the job leaves the queue") { outbox.jobs.isEmpty() }
        settled(outbox)

        assertEquals("the stopped attempt failed, so a second one delivered it", 4, farm.calls.size)
        assertEquals(emptyList<String>(), filesOnDisk())
    }

    @Test
    fun nothingGoesForAnAccountThatHasNotAgreed() = test {
        val farm = ScriptedFarm(emptyList())
        val account = account(farm.client, signedInAs = "user-2", consentedAs = "user-1")
        val outbox = outbox(account)

        outbox.enqueue(source())
        settled(outbox)

        assertEquals(emptyList<String>(), farm.calls)
        assertEquals(1, outbox.jobs.size)
    }

    @Test
    fun signingOutPausesAnUploadAndKeepsTheJob() = test {
        val reached = Latch()
        val credentials = FarmCredentials(MemorySecrets())
        credentials.signedIn(sessionToken = "tok", userID = "user-1")
        credentials.agreeAndRecordOnFarm()
        val account = FarmAccount(client = stalledClient(reached), credentials = credentials)
        val outbox = outbox(account)
        outbox.enqueue(source())
        eventually("an upload under way") { reached.isSet }

        account.sessionEnded()
        eventually("the upload stops") { outbox.drain == null }

        assertEquals(1, outbox.jobs.size)
        assertEquals(1, filesOnDisk().size)
    }

    // Withdrawing

    /** Off means off: the upload under way stops and nothing queued survives, on disk included. */
    @Test
    fun turningTheSwitchOffCancelsEverything() = test {
        val reached = Latch()
        val credentials = FarmCredentials(MemorySecrets())
        credentials.signedIn(sessionToken = "tok", userID = "user-1")
        credentials.agreeAndRecordOnFarm()
        val settings = settings()
        val account = FarmAccount(client = stalledClient(reached), credentials = credentials)
        val outbox = outbox(account, settings = settings)
        outbox.enqueue(source())
        eventually("an upload under way") { reached.isSet }

        settings.contributesClips = false
        eventually("the queue empties, on disk too") {
            outbox.jobs.isEmpty() && outbox.drain == null && filesOnDisk().isEmpty()
        }
    }

    /**
     * Turning the switch off cancels what's queued, so this reaches the gate itself: a job queued with the switch
     * already off, as a save racing the switch could do.
     */
    @Test
    fun nothingGoesWhileTheSwitchIsOff() = test {
        val farm = ScriptedFarm(emptyList())
        val outbox = outbox(account(farm.client), settings = settings(contributes = false))
        outbox.cancelAll()

        outbox.enqueue(source())
        settled(outbox)

        assertEquals(emptyList<String>(), farm.calls)
    }

    @Test
    fun aQueueFoundWithTheSwitchOffIsCleared() = test {
        val store = ContributionOutboxStore(directory)
        store.write(OutboxJob(id = UUID.randomUUID(), enqueuedAt = Instant.now(), source = source()))
        val farm = ScriptedFarm(emptyList())

        outbox(account(farm.client), settings = settings(contributes = false))

        eventually("the file goes") { filesOnDisk().isEmpty() }
        assertEquals(emptyList<String>(), farm.calls)
    }

    /**
     * Nothing queued may reach the farm once deletion starts, and the next account is asked afresh. The upload under
     * way stops first, so the source it may have registered is then deleted with the rest, by the key it minted.
     */
    @Test
    fun deletingTheAccountStopsTheQueueThenDeletes() = test {
        val farm = ScriptedFarm(
            listOf(ScriptedFarm.Reply(status = 204, body = ""), ScriptedFarm.Reply(status = 204, body = "")),
        )
        val reached = Latch()
        val credentials = FarmCredentials(MemorySecrets())
        credentials.signedIn(sessionToken = "tok", userID = "user-1")
        credentials.agreeAndRecordOnFarm()
        val client = FarmClient(
            baseURL = URI("https://farm.test"),
            transport = HttpTransport { request ->
                if (request.url.path == "/api/sources") {
                    reached.set()
                    delay(60_000)
                }
                farm.client.transport.send(request)
            },
        )
        val account = FarmAccount(client = client, credentials = credentials)
        val outbox = outbox(account)
        outbox.enqueue(source())
        eventually("an upload under way") { reached.isSet }

        outbox.deleteAccount()

        assertEquals(listOf("DELETE /api/sources/$videoID", "DELETE /api/account"), farm.calls)
        assertEquals("contributions=delete", farm.requests.lastOrNull()?.url?.query)
        assertTrue(outbox.jobs.isEmpty())
        assertEquals(emptyList<String>(), filesOnDisk())
        assertFalse(credentials.hasConsented)
        assertFalse(account.isSignedIn)
    }

    /**
     * A cancelled request can still be on the wire, and it may be the one registering a source. Deleting before it has
     * finished could miss what it creates, and a foreground landing in that wait must not start the job over.
     */
    @Test
    fun deletionWaitsForAnUploadStillOnTheWire() = test {
        val farm = ScriptedFarm(
            listOf(
                refusal(500, "INTERNAL"),
                ScriptedFarm.Reply(status = 204, body = ""),
                ScriptedFarm.Reply(status = 204, body = ""),
            ),
        )
        val reached = Latch()
        val released = Latch()
        val credentials = FarmCredentials(MemorySecrets())
        credentials.signedIn(sessionToken = "tok", userID = "user-1")
        credentials.agreeAndRecordOnFarm()
        val client = FarmClient(
            baseURL = URI("https://farm.test"),
            transport = HttpTransport { request ->
                if (request.url.path == "/api/sources") {
                    // Ignores cancellation, as a request already on the wire does.
                    withContext(NonCancellable) {
                        reached.set()
                        while (!released.isSet) yield()
                    }
                }
                withContext(NonCancellable) { farm.client.transport.send(request) }
            },
        )
        val outbox = outbox(FarmAccount(client = client, credentials = credentials))
        outbox.enqueue(source())
        eventually("an upload under way") { reached.isSet }

        val deletion = launch { outbox.deleteAccount() }
        delay(50)
        assertEquals("a delete went out with the upload still running", emptyList<String>(), farm.calls)

        outbox.resume()
        released.set()
        deletion.join()

        assertEquals(
            listOf("POST /api/sources", "DELETE /api/sources/$videoID", "DELETE /api/account"),
            farm.calls,
        )
        assertEquals("contributions=delete", farm.requests.lastOrNull()?.url?.query)
    }

    // Clips that changed while waiting

    private fun sentClips(farm: ScriptedFarm, attempt: Int = 0): List<JsonObject> {
        val batches = farm.requests.filter { it.url.path == "/api/clips" }
        val request = unwrap(batches.getOrNull(attempt))
        return unwrap(request.jsonBody()["clips"]).jsonArray.map { it.jsonObject }
    }

    @Test
    fun aClipRemovedWhileWaitingStaysHere() = test {
        val farm = ScriptedFarm(delivered(videoID, listOf(otherClipID)))
        val outbox = outbox(account(farm.client), savedClip = { id ->
            if (id == clipID) null else saved(id, names = cork)
        })

        outbox.enqueue(source(clips = listOf(clip(), clip(otherClipID))))
        settled(outbox)

        assertEquals(
            listOf(otherClipID.uuidString.lowercase()),
            sentClips(farm).map { it["clip_id"]?.jsonPrimitive?.content },
        )
        assertTrue(outbox.jobs.isEmpty())
    }

    /** A clip marked as someone else after it was queued never goes out, though it is still saved. */
    @Test
    fun aClipMarkedAsSomeoneElseWhileWaitingStaysHere() = test {
        val farm = ScriptedFarm(delivered(videoID, listOf(otherClipID)))
        val outbox = outbox(account(farm.client), savedClip = { id -> saved(id, names = cork, isMe = id != clipID) })

        outbox.enqueue(source(clips = listOf(clip(), clip(otherClipID))))
        settled(outbox)

        assertEquals(
            listOf(otherClipID.uuidString.lowercase()),
            sentClips(farm).map { it["clip_id"]?.jsonPrimitive?.content },
        )
        assertTrue(outbox.jobs.isEmpty())
    }

    // Vocabulary names only

    private val suggested = ScriptedFarm.Reply(status = 202, body = "")

    private fun suggestedNames(farm: ScriptedFarm): List<List<String>> =
        farm.requests.filter { it.url.path == "/api/labels/candidates" }.map { request ->
            unwrap(request.jsonBody()["names"]).jsonArray.map { it.jsonPrimitive.content }
        }

    /** A typed name the vocabulary lacks is suggested on its own, and the clip goes with its vocabulary names only. */
    @Test
    fun aNameOutsideTheVocabularyIsSuggestedNotContributed() = test {
        val farm = ScriptedFarm(listOf(suggested) + delivered())
        val names = listOf(ClipName("cork", LabelOrigin.vocabulary), ClipName("Raiz", LabelOrigin.typed))
        val outbox = outbox(account(farm.client), savedClip = { saved(it, names = names) })

        outbox.enqueue(source())
        settled(outbox)

        assertEquals("POST /api/labels/candidates", farm.calls.firstOrNull())
        assertEquals(listOf(listOf("Raiz")), suggestedNames(farm))
        assertEquals(labelsJSON("cork", "vocabulary"), sentClips(farm).first()["labels"])
        assertTrue(outbox.jobs.isEmpty())
    }

    /**
     * A clip whose every name is new isn't contributed at all: only the suggestion goes, and no source is registered
     * or keyed.
     */
    @Test
    fun aClipWithOnlyNewNamesIsNotContributed() = test {
        val farm = ScriptedFarm(listOf(suggested))
        val account = account(farm.client)
        val raiz = listOf(ClipName("raiz", LabelOrigin.typed))
        val outbox = outbox(account, savedClip = { saved(it, names = raiz) })

        outbox.enqueue(source())
        settled(outbox)

        assertEquals(listOf("POST /api/labels/candidates"), farm.calls)
        assertEquals(listOf(listOf("raiz")), suggestedNames(farm))
        assertEquals(null, account.credentials.sourceKey(videoID))
        assertTrue(outbox.jobs.isEmpty())
    }

    /** A suggestion the farm doesn't take never holds up the contribution. */
    @Test
    fun aFailedSuggestionStillContributes() = test {
        val farm = ScriptedFarm(listOf(refusal(500, "INTERNAL")) + delivered())
        val names = listOf(ClipName("cork", LabelOrigin.vocabulary), ClipName("raiz", LabelOrigin.typed))
        val outbox = outbox(account(farm.client), savedClip = { saved(it, names = names) })

        outbox.enqueue(source())
        settled(outbox)

        assertEquals(4, farm.calls.size)
        assertTrue(outbox.jobs.isEmpty())
    }

    private fun unknownLabel(names: List<String>, index: Int = 0): ScriptedFarm.Reply {
        val list = names.joinToString(",") { "\"$it\"" }
        return ScriptedFarm.Reply(
            status = 422,
            body = """{"error":{"code":"UNKNOWN_LABEL","message":"m",""" +
                """"details":{"index":$index,"field":"labels","names":[$list]}}}""",
        )
    }

    /**
     * The farm's vocabulary lacks a name the app's has: those names are suggested and dropped, and the rest sent
     * again.
     */
    @Test
    fun unknownLabelDropsThoseNamesAndSendsTheRest() = test {
        val farm = ScriptedFarm(listOf(registered(), unknownLabel(listOf("hook")), suggested) + delivered())
        val names = listOf(ClipName("cork", LabelOrigin.vocabulary), ClipName("hook", LabelOrigin.vocabulary))
        val outbox = outbox(account(farm.client), savedClip = { saved(it, names = names) })

        outbox.enqueue(source())
        settled(outbox)

        assertEquals(
            listOf(
                "POST /api/sources", "POST /api/clips", "POST /api/labels/candidates",
                "POST /api/sources", "POST /api/clips", "GET /api/sources/$videoID",
            ),
            farm.calls,
        )
        assertEquals(listOf(listOf("hook")), suggestedNames(farm))
        assertEquals(labelsJSON("cork", "vocabulary"), sentClips(farm, attempt = 1).first()["labels"])
        assertTrue(outbox.jobs.isEmpty())
    }

    /**
     * The farm names only the first refused clip's names, so each refusal that leaves fewer names to send is followed
     * by another try.
     */
    @Test
    fun eachClipsRefusedNamesAreDroppedInTurn() = test {
        val readBack = ScriptedFarm.Reply(
            status = 200,
            body = """{"source":{"id":"x","frame_count":30,"sha256":"d"},"clips":[""" +
                """{"id":"${clipID.uuidString.lowercase()}","start_frame":10,"end_frame":20,""" +
                """"labels":[{"name":"cork","origin":"vocabulary"}]},""" +
                """{"id":"${otherClipID.uuidString.lowercase()}","start_frame":10,"end_frame":20,""" +
                """"labels":[{"name":"gainer","origin":"vocabulary"}]}]}""",
        )
        val farm = ScriptedFarm(
            listOf(
                registered(), unknownLabel(listOf("hook")), suggested,
                registered(), unknownLabel(listOf("scoot"), index = 1), suggested,
                registered(), clipsTaken, readBack,
            ),
        )
        val first = listOf(ClipName("cork", LabelOrigin.vocabulary), ClipName("hook", LabelOrigin.vocabulary))
        val second = listOf(ClipName("gainer", LabelOrigin.vocabulary), ClipName("scoot", LabelOrigin.vocabulary))
        val outbox = outbox(account(farm.client), savedClip = { id ->
            saved(id, names = if (id == clipID) first else second)
        })

        outbox.enqueue(source(clips = listOf(clip(), clip(otherClipID))))
        settled(outbox)

        assertEquals(listOf(listOf("hook"), listOf("scoot")), suggestedNames(farm))
        assertEquals(
            listOf(labelsJSON("cork", "vocabulary"), labelsJSON("gainer", "vocabulary")),
            sentClips(farm, attempt = 2).map { it["labels"] },
        )
        assertTrue(outbox.jobs.isEmpty())
    }

    /**
     * Every name left is refused after the source and pose went up: the source holds no clip, so it is deleted with
     * its key, and the job leaves nothing behind.
     */
    @Test
    fun aSourceLeftWithNoClipIsDeleted() = test {
        val farm = ScriptedFarm(
            listOf(
                registered(), unknownLabel(listOf("hook")), suggested, readBack(emptyList()),
                ScriptedFarm.Reply(status = 204, body = ""),
            ),
        )
        val account = account(farm.client)
        val hook = listOf(ClipName("hook", LabelOrigin.vocabulary))
        val outbox = outbox(account, savedClip = { saved(it, names = hook) })

        outbox.enqueue(source())
        settled(outbox)

        assertEquals(
            listOf(
                "POST /api/sources", "POST /api/clips", "POST /api/labels/candidates",
                "GET /api/sources/$videoID", "DELETE /api/sources/$videoID",
            ),
            farm.calls,
        )
        assertEquals(null, account.credentials.sourceKey(videoID))
        assertTrue(outbox.jobs.isEmpty())
    }

    /** A source an earlier save contributed clips to stays, with its key, when this job's names are all refused. */
    @Test
    fun aSourceWithEarlierClipsStays() = test {
        val farm = ScriptedFarm(
            listOf(registered(), unknownLabel(listOf("hook")), suggested, readBack(listOf(otherClipID))),
        )
        val account = account(farm.client)
        val hook = listOf(ClipName("hook", LabelOrigin.vocabulary))
        val outbox = outbox(account, savedClip = { saved(it, names = hook) })

        outbox.enqueue(source())
        settled(outbox)

        assertEquals("GET /api/sources/$videoID", farm.calls.lastOrNull())
        assertTrue(account.credentials.sourceKey(videoID) != null)
        assertTrue(outbox.jobs.isEmpty())
    }

    /** A refusal naming nothing that is still being sent would be refused again: the job is dropped. */
    @Test
    fun aRefusalThatDropsNothingDropsTheJob() = test {
        val farm = ScriptedFarm(listOf(registered(), unknownLabel(listOf("raiz"))))
        val outbox = outbox(account(farm.client))

        outbox.enqueue(source())
        settled(outbox)

        assertEquals(listOf("POST /api/sources", "POST /api/clips"), farm.calls)
        assertTrue(outbox.jobs.isEmpty())
    }

    @Test
    fun aJobWithNoClipLeftGoesWithoutASingleCall() = test {
        val farm = ScriptedFarm(emptyList())
        val outbox = outbox(account(farm.client), savedClip = { null })

        outbox.enqueue(source())
        settled(outbox)

        assertEquals(emptyList<String>(), farm.calls)
        assertTrue(outbox.jobs.isEmpty())
        assertEquals(emptyList<String>(), filesOnDisk())
    }

    @Test
    fun aClipRenamedWhileWaitingGoesWithItsNewNames() = test {
        val renamed = listOf(ClipName("gainer", LabelOrigin.vocabulary))
        val farm = ScriptedFarm(listOf(registered(), clipsTaken, readBack(names = "gainer")))
        val outbox = outbox(account(farm.client), savedClip = { saved(it, names = renamed) })

        outbox.enqueue(source())
        settled(outbox)

        assertEquals(labelsJSON("gainer", "vocabulary"), sentClips(farm).first()["labels"])
        assertTrue(outbox.jobs.isEmpty())
    }

    // Store

    @Test
    fun aJobComesBackFromDiskExactlyAsWritten() = test {
        val proposed = ClipContribution(
            clipID = clipID,
            window = TrickWindow(startTime = 1.25, endTime = 2.5),
            autoDetected = false,
            names = listOf(ClipName("cork", LabelOrigin.model)),
            proposal = ModelProposal(
                modelVersion = "trick-v1",
                suggestedNames = listOf("cork"),
                suggestionsWithheld = false,
            ),
        )
        val slots: List<List<Float>?> = listOf(List(51) { 0.1f }, null, List(51) { -1.2345678f })
        val job = OutboxJob(
            id = UUID.randomUUID(),
            enqueuedAt = referenceDate(12_345.0),
            source = SourceContribution(
                videoID = videoID,
                pose = ContributionPose(sampleRate = 29.97f, slots = slots),
                clips = listOf(proposed),
            ),
        )
        val store = ContributionOutboxStore(directory)

        store.write(job)
        val loaded = store.load()

        assertEquals(listOf(job), loaded)
    }

    /** The pose is written unclamped, so a non-finite value has to survive the file too. */
    @Test
    fun aJobWithANonFiniteKeypointIsStillKept() = test {
        val slot = listOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY) + List(48) { 0.5f }
        val job = OutboxJob(
            id = UUID.randomUUID(),
            enqueuedAt = Instant.now(),
            source = SourceContribution(
                videoID = videoID,
                pose = ContributionPose(sampleRate = 10f, slots = listOf(slot)),
                clips = listOf(clip()),
            ),
        )
        val store = ContributionOutboxStore(directory)

        store.write(job)
        val loaded = store.load()

        val values = unwrap(loaded.firstOrNull()?.source?.pose?.slots?.firstOrNull())
        assertTrue(values[0].isNaN())
        assertEquals(Float.POSITIVE_INFINITY, values[1])
        assertEquals(Float.NEGATIVE_INFINITY, values[2])
    }

    @Test
    fun anUnreadableFileIsRemovedAndTheRestStillLoad() = test {
        val store = ContributionOutboxStore(directory)
        val job = OutboxJob(id = UUID.randomUUID(), enqueuedAt = referenceDate(1.0), source = source())
        store.write(job)
        File(directory, "${UUID.randomUUID().uuidString}.json").writeText("not json")

        val loaded = store.load()

        assertEquals(listOf(job), loaded)
        assertEquals(1, filesOnDisk().size)
    }

    /**
     * iOS marks its directory `isExcludedFromBackup`. Android keeps the outbox under app support storage, which is
     * `noBackupFilesDir` (`AppDirectories`), so the default directory has to be there.
     */
    @Test
    fun theQueueStaysOutOfDeviceBackups() = test {
        val root = File(directory.parentFile, "root")
        AppDirectories.useRootForTests(root)
        try {
            val defaultDirectory = unwrap(ContributionOutboxStore.defaultDirectory)
            assertEquals(AppDirectories.applicationSupport, defaultDirectory.parentFile)
            val store = ContributionOutboxStore(defaultDirectory)
            store.write(OutboxJob(id = UUID.randomUUID(), enqueuedAt = Instant.now(), source = source()))
            assertEquals(1, defaultDirectory.list()?.size)
        } finally {
            AppDirectories.useRootForTests(null)
        }
    }

    @Test
    fun waitingClipsCountAcrossJobs() = test {
        val farm = ScriptedFarm(emptyList())
        val outbox = outbox(account(farm.client, signedInAs = null))

        outbox.enqueue(source(clips = listOf(clip(), clip(otherClipID))))
        outbox.enqueue(source(otherVideoID))

        assertEquals(3, outbox.waitingClipCount)
    }

    @Test
    fun sleepNanosecondsHandlesNonFiniteNegativeAndHugeWaits() {
        assertEquals(0L, ContributionOutbox.sleepNanoseconds(Double.NaN))
        assertEquals(0L, ContributionOutbox.sleepNanoseconds(Double.NEGATIVE_INFINITY))
        assertEquals(0L, ContributionOutbox.sleepNanoseconds(-1.0))
        assertEquals(0L, ContributionOutbox.sleepNanoseconds(0.0))
        assertEquals(500_000_000L, ContributionOutbox.sleepNanoseconds(0.5))
        assertEquals(7_000_000_000L, ContributionOutbox.sleepNanoseconds(7.0))
        assertEquals(3_600_000_000_000L, ContributionOutbox.sleepNanoseconds(3600.0))
        assertEquals(3_600_000_000_000L, ContributionOutbox.sleepNanoseconds(1e30))
        assertEquals(3_600_000_000_000L, ContributionOutbox.sleepNanoseconds(Double.POSITIVE_INFINITY))
    }

    @Test
    fun malformedRetryAfterFallsBackToExponentialBackoff() = test {
        val farm = ScriptedFarm(listOf(refusal(429, "RATE_LIMITED", headers = mapOf("Retry-After" to "-1"))))
        val outbox = outbox(account(farm.client))

        outbox.enqueue(source())
        eventually("the rate-limited attempt backs off") { waits.delays.size == 1 }

        assertEquals(listOf(30.0), waits.delays)
    }
}
