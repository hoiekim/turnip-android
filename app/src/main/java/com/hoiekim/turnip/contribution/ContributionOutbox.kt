package com.hoiekim.turnip.contribution

import android.net.ConnectivityManager
import android.net.Network
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.snapshots.Snapshot
import com.hoiekim.turnip.foundation.AppDirectories
import com.hoiekim.turnip.foundation.AppEnvironment
import com.hoiekim.turnip.foundation.TimeInterval
import com.hoiekim.turnip.foundation.TurnipJson
import com.hoiekim.turnip.foundation.TurnipLog
import com.hoiekim.turnip.foundation.uuidString
import com.hoiekim.turnip.profile.ClipLibrary
import com.hoiekim.turnip.profile.LibraryClip
import com.hoiekim.turnip.settings.TurnipSettingsStore
import com.hoiekim.turnip.trickdetection.TrickWindow
import com.hoiekim.turnip.trickmodel.ModelProposal
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encodeToString
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.float
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.time.Instant
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.intrinsics.COROUTINE_SUSPENDED
import kotlin.coroutines.intrinsics.intercepted
import kotlin.coroutines.intrinsics.suspendCoroutineUninterceptedOrReturn
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.time.Duration.Companion.nanoseconds

/** One save's contribution, waiting until the farm holds it or refuses it. */
@Serializable
data class OutboxJob(
    @Serializable(with = UUIDSerializer::class) val id: UUID,
    @Serializable(with = InstantSerializer::class) val enqueuedAt: Instant,
    val source: SourceContribution,
)

/**
 * The outbox on disk: one JSON file per job in app support storage's `ContributionOutbox/`, written atomically, so a
 * job outlives the app being killed mid-upload. Left out of device backups (app support storage is
 * `noBackupFilesDir`): a job is pose data with no use elsewhere, since the source keys it needs never leave this
 * phone.
 *
 * An actor on iOS: its operations run one at a time, in the order they were asked for, on a serial view of the IO
 * dispatcher, so one finishes, and its caller is resumed, before the next starts; and none is cut short by its
 * caller's cancellation, as an actor's synchronous methods aren't.
 */
class ContributionOutboxStore(private val directory: File?) {
    private val serial = Dispatchers.IO.limitedParallelism(1)

    /** Every job on disk. A file this build can't read is removed, so it can't sit in the queue forever unsent. */
    suspend fun load(): List<OutboxJob> = locked {
        val files = directory?.listFiles() ?: return@locked emptyList()
        files.filter { it.extension == "json" }.mapNotNull { read(it) }
    }

    /** A failed write is logged and leaves the job in memory for this run. */
    suspend fun write(job: OutboxJob) = locked {
        val directory = directory ?: return@locked
        try {
            directory.mkdirs()
            file(job.id, directory).writeBytesAtomically(json.encodeToString(job).encodeToByteArray())
        } catch (e: Exception) {
            logger.error("Couldn't keep a job: ${e.message}")
        }
    }

    suspend fun remove(id: UUID) = locked {
        val directory = directory ?: return@locked
        file(id, directory).delete()
    }

    suspend fun removeAll() = locked {
        directory?.deleteRecursively()
    }

    private fun read(file: File): OutboxJob? = try {
        json.decodeFromString(OutboxJob.serializer(), file.readText())
    } catch (e: Exception) {
        logger.error("Dropped an unreadable job: ${e.message}")
        file.delete()
        null
    }

    private fun file(id: UUID, directory: File): File = File(directory, "${id.uuidString}.json")

    /**
     * An actor call: [body] runs on the store's serial dispatcher, immune to the caller's cancellation, and the caller
     * always suspends and comes back through its own dispatcher, behind whatever was queued there first. `withContext`
     * returns without suspending when the body wins the race to finish, which lets the caller run ahead of work it
     * queued itself (the observers' first reactions, say), where an actor hop never does.
     */
    private suspend fun <T> locked(body: () -> T): T = suspendCoroutineUninterceptedOrReturn { continuation ->
        val caller = continuation.intercepted()
        serial.asExecutor().execute { caller.resumeWith(runCatching(body)) }
        COROUTINE_SUSPENDED
    }

    companion object {
        private val logger = TurnipLog("ContributionOutbox")

        /**
         * The pose is the model's raw output, unclamped: JSON has no NaN or infinity, so [PoseValueSerializer] spells
         * them "nan", "inf" and "-inf", and one such value doesn't cost the whole job.
         */
        private val json = TurnipJson

        val defaultDirectory: File?
            get() = File(AppDirectories.applicationSupport, "ContributionOutbox")
    }
}

/**
 * Sends what a save contributes without holding the app up (`docs/CONTRIBUTION_DESIGN.md` §5.3): a job goes on disk
 * first, then runs through [ContributionUploader] off the main thread's way, oldest first, one at a time. Nothing
 * waits on it and nothing reports back to a screen.
 *
 * A job that fails for a reason that can pass stays queued and is tried again after a growing wait, or at once when
 * the app returns to the foreground, the network comes back or the user signs in. Every upload step is an upsert, so
 * starting a job over is always safe. A job the farm refuses for good is dropped: its clips stay saved, and only the
 * log records it.
 *
 * Nothing is sent while Contribute named clips is off, no one is signed in, or the signed-in account hasn't agreed to
 * the disclosure. Turning the switch off cancels everything queued; signing out only pauses it.
 *
 * Main-thread state, as on iOS (`@MainActor`): its coroutines run on [scope], on the main dispatcher. iOS holds a
 * background task for each attempt so an upload started just before the app leaves the foreground gets out; an
 * Android process keeps running in the background until the system reclaims it, so there is nothing to hold, and an
 * attempt cut short that way is retried at the next [resume].
 */
class ContributionOutbox(
    private val account: FarmAccount,
    private val settings: TurnipSettingsStore,
    private val store: ContributionOutboxStore,
    private val savedClip: (UUID) -> LibraryClip?,
    /** The vocabulary a job's names are checked against when it is sent. */
    private val vocabulary: () -> TrickVocabulary,
    private val now: () -> Instant = { Instant.now() },
    private val sleep: suspend (TimeInterval) -> Unit = { seconds -> delay(sleepNanoseconds(seconds).nanoseconds) },
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
) {
    /** What a failed attempt means for its job. */
    sealed class Disposition {
        /** It can pass. [after] is how long the farm asked to be left alone, when it asked. */
        data class Retry(val after: TimeInterval?) : Disposition()

        /** Another try gets the same answer. */
        data object Drop : Disposition()

        /** The session is gone; the job waits for the next sign-in. */
        data object SignIn : Disposition()

        /**
         * The farm needs the current disclosure agreed to: the agreement here is withdrawn, so the next save shows
         * the sheet again, and the job waits for it.
         */
        data object ConsentRequired : Disposition()

        /** Contribution is off in this country: the switch goes off, which cancels the queue. */
        data object RegionUnavailable : Disposition()
    }

    private sealed class Attempt {
        data object Settled : Attempt()

        data class Retry(val after: TimeInterval?) : Attempt()

        data object Stopped : Attempt()
    }

    /** What [contributeVocabularyNames] sent, and what the farm holds of it (a tuple on iOS). */
    private data class Sent(val source: SourceContribution, val stored: RemoteSource)

    var jobs: List<OutboxJob> by mutableStateOf(emptyList())
        private set
    var drain: Job? = null
        private set

    private val pathMonitor = NetworkPathMonitor()
    private var isOnline = true
    private var hasLoaded = false
    private var retryWait: Job? = null

    /** The current wait is one the farm asked for, so nothing but a stop cuts it short. */
    private var isRateLimited = false
    private var resumesWhenDrained = false
    private val observers = mutableListOf<Job>()
    private var signInObservation: AutoCloseable? = null

    init {
        observe()
    }

    /** What iOS does in `deinit`, and the observers its weak references let go: stops everything this started. */
    fun close() {
        pathMonitor.cancel()
        signInObservation?.close()
        observers.forEach { it.cancel() }
        scope.cancel()
    }

    val waitingClipCount: Int
        get() = jobs.sumOf { it.source.clips.size }

    private val canSend: Boolean
        get() = settings.contributesClips && account.isSignedIn && account.credentials.hasConsented

    // Queueing

    /**
     * The confirmation sheet's Confirm: the agreement every later save rides on, and this save's clips. The farm
     * records the agreement before the first upload ([attempt]). Agreeing turns Contribute named clips on, which it
     * already is unless the sheet came from the save that offers contributing ([ContributionInvitation]).
     */
    suspend fun confirm(source: SourceContribution) {
        if (!settings.contributesClips) settings.contributesClips = true
        account.credentials.recordConsent()
        enqueue(source)
    }

    suspend fun enqueue(source: SourceContribution) {
        val job = OutboxJob(id = UUID.randomUUID(), enqueuedAt = now(), source = source)
        jobs = jobs + job
        store.write(job)
        resume()
    }

    /**
     * Sends whatever is waiting, starting now even if a retry's wait has time left: called whenever sending may have
     * become possible again.
     */
    fun resume() {
        if (!isRateLimited) retryWait?.cancel()
        if (drain != null) {
            resumesWhenDrained = true
            return
        }
        // Dispatched, never immediate, so `drain` is set before the body runs; atomic, so a stop before it starts
        // still runs it to `drained()`, as a cancelled Swift task still runs its body.
        drain = scope.launch(Dispatchers.Main, start = CoroutineStart.ATOMIC) {
            try {
                run()
            } finally {
                drained()
            }
        }
    }

    /**
     * Stops any upload under way, then forgets everything queued. Returns once nothing can be in flight, so a caller
     * can act on what the farm holds.
     */
    suspend fun cancelAll() {
        stop()
        drain?.join()
        jobs = emptyList()
        store.removeAll()
    }

    /**
     * Deletes the farm account, with everything queued cancelled first so no upload can reach a source after its
     * deletion. The agreement goes before the cancel as well as with the account: a resume landing during the cancel
     * must find nothing it may send.
     */
    suspend fun deleteAccount() {
        account.credentials.withdrawConsent()
        cancelAll()
        account.deleteAccount()
    }

    private fun stop() {
        resumesWhenDrained = false
        retryWait?.cancel()
        drain?.cancel()
    }

    // Draining

    private fun drained() {
        drain = null
        if (!resumesWhenDrained) return
        resumesWhenDrained = false
        resume()
    }

    private suspend fun run() {
        loadStoredJobs()
        dropExpiredJobs()
        var failedPasses = 0
        while (canSend && jobs.isNotEmpty() && currentCoroutineContext().isActive) {
            when (val pass = attemptEachJob()) {
                Attempt.Settled -> failedPasses = 0
                Attempt.Stopped -> return
                is Attempt.Retry -> {
                    failedPasses += 1
                    waitToRetry(pass.after ?: backoff(failedPasses), isRateLimit = pass.after != null)
                }
            }
        }
    }

    private suspend fun loadStoredJobs() {
        if (hasLoaded) return
        hasLoaded = true
        val stored = store.load()
        val known = jobs.map { it.id }.toSet()
        jobs = (jobs + stored.filter { !known.contains(it.id) }).sortedBy { it.enqueuedAt }
    }

    private suspend fun dropExpiredJobs() {
        for (job in jobs) {
            if (now().timeIntervalSince(job.enqueuedAt) <= maximumAge) continue
            logger.error("Gave up on a job past its maximum age")
            remove(job)
        }
    }

    /** One try at each job, so a job that keeps failing doesn't hold back those behind it. */
    private suspend fun attemptEachJob(): Attempt {
        var pass: Attempt = Attempt.Settled
        for (job in jobs) {
            if (!canSend || !currentCoroutineContext().isActive) return Attempt.Stopped
            when (val attempt = attempt(job)) {
                Attempt.Settled -> remove(job)
                Attempt.Stopped -> return Attempt.Stopped
                is Attempt.Retry -> if (attempt.after != null) return attempt else pass = Attempt.Retry(null)
            }
        }
        return pass
    }

    private suspend fun attempt(job: OutboxJob): Attempt {
        val source = currentSource(job) ?: return Attempt.Settled
        val client = account.client ?: return Attempt.Stopped
        val session = account.credentials.sessionToken ?: return Attempt.Stopped
        return try {
            if (!account.credentials.farmHasRecordedConsent) {
                client.recordConsent(ContributionDisclosure.version, session)
                account.credentials.farmRecordedConsent()
            }
            val uploader = ContributionUploader(client = client, credentials = account.credentials)
            val sent = contributeVocabularyNames(source, uploader, session) ?: return Attempt.Settled
            if (sent.source.clipsNotHeld(sent.stored).isNotEmpty()) {
                logger.error("The farm's read-back doesn't hold what was sent")
                return Attempt.Retry(null)
            }
            Attempt.Settled
        } catch (e: Exception) {
            // A stop is not a failure to judge: it ends the drain, as the Swift loop's cancellation checks do.
            currentCoroutineContext().ensureActive()
            handle(e, session)
        }
    }

    /** What a failed attempt, made with [session], means for its job and for sending at all. */
    private fun handle(error: Exception, session: String): Attempt = when (val disposition = disposition(error)) {
        is Disposition.Retry -> Attempt.Retry(disposition.after)
        Disposition.Drop -> {
            logger.error("Dropped a job the farm refused: ${error.message}")
            Attempt.Settled
        }
        Disposition.SignIn -> {
            // A sign-in that landed during the attempt has a session this 401 says nothing about.
            if (account.credentials.sessionToken != session) {
                Attempt.Retry(null)
            } else {
                account.sessionEnded()
                Attempt.Stopped
            }
        }
        Disposition.ConsentRequired -> {
            logger.error("The farm needs the current disclosure agreed to")
            account.credentials.withdrawConsent()
            Attempt.Stopped
        }
        Disposition.RegionUnavailable -> {
            logger.error("Contribution is off in this country")
            settings.contributesClips = false
            Attempt.Stopped
        }
    }

    /**
     * Contributes [source] with vocabulary names only (`BACKEND_DESIGN.md` §1.2.25): the names the vocabulary lacks
     * go to the farm first as suggestions, and a clip left with no name stays here. A farm whose vocabulary is older
     * than the app's refuses names with `UNKNOWN_LABEL`, one clip's at a time; those names are suggested and dropped
     * too, and the rest sent again, for as long as each refusal leaves fewer names to send. Returns what was sent and
     * what the farm holds of it; null when no clip had a name to send.
     */
    private suspend fun contributeVocabularyNames(
        source: SourceContribution,
        uploader: ContributionUploader,
        session: String,
    ): Sent? {
        val split = source.splitByVocabulary(vocabulary())
        suggest(split.unknown, uploader.client, session)
        var sending = split.known ?: return null
        while (true) {
            try {
                val stored = uploader.contribute(sending, session)
                return Sent(sending, stored)
            } catch (e: FarmError.UnknownLabel) {
                val remaining = sending.droppingNames(e.names)
                // A refusal that leaves as many names would be refused again: it drops the job.
                if ((remaining?.nameCount ?: 0) >= sending.nameCount) throw FarmError.UnknownLabel(e.names)
                suggest(e.names, uploader.client, session)
                if (remaining == null) {
                    discardEmptySource(sending.videoID, uploader.client, session)
                    return null
                }
                sending = remaining
            }
        }
    }

    /**
     * The farm refused every name left after the source and its pose went up: a source it holds no clip of is
     * deleted, with its key, so a job that contributes no clip leaves no source. A source that holds clips from an
     * earlier save stays.
     */
    private suspend fun discardEmptySource(videoID: String, client: FarmClient, session: String) {
        val key = account.credentials.sourceKey(videoID) ?: return
        try {
            if (client.source(videoID, key, session).clips.isNotEmpty()) return
            client.deleteSource(videoID, key, session)
        } catch (e: FarmError.Rejected) {
            // Already gone, or never registered under this key: only the key is left to remove.
            if (e.code != "NOT_FOUND") throw e
        }
        account.credentials.removeSourceKey(videoID)
    }

    /**
     * Best effort: a suggestion that doesn't reach the farm costs nothing but the suggestion, so it never holds up
     * the contribution.
     */
    private suspend fun suggest(names: List<String>, client: FarmClient, session: String) {
        val batch = LabelCandidates.batch(names)
        if (batch.isEmpty()) return
        try {
            client.suggestLabels(batch, session)
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            logger.error("Couldn't suggest names: ${e.message}")
        }
    }

    /**
     * The job as it stands now: a job can wait for days, and a clip removed from the library meanwhile must not go
     * out, nor one since marked as someone else, nor names the user has since changed. Null when no clip is left.
     */
    private fun currentSource(job: OutboxJob): SourceContribution? {
        val clips = job.source.clips.mapNotNull { clip ->
            val saved = savedClip(clip.clipID)
            if (saved == null || !saved.isMe || saved.names.isEmpty()) null else clip.copy(names = saved.names)
        }
        if (clips.isEmpty()) return null
        return SourceContribution(videoID = job.source.videoID, pose = job.source.pose, clips = clips)
    }

    private suspend fun remove(job: OutboxJob) {
        jobs = jobs.filter { it.id != job.id }
        store.remove(job.id)
    }

    private suspend fun waitToRetry(delay: TimeInterval, isRateLimit: Boolean) {
        if (!currentCoroutineContext().isActive) return
        isRateLimited = isRateLimit
        val sleep = sleep
        // Atomic, so the wait starts even when cut short before it runs, as a Swift task's body always runs.
        val waiting = scope.launch(start = CoroutineStart.ATOMIC) {
            try {
                sleep(delay)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
            }
        }
        retryWait = waiting
        try {
            waiting.join()
        } finally {
            retryWait = null
            isRateLimited = false
        }
    }

    // Triggers

    private fun observe() {
        // As iOS's sinks, which report the stored value at once: a queue left behind with the switch off is cleared,
        // and a signed-in launch starts draining. Each reaction runs a turn later, as a coroutine of its own.
        SnapshotNotifications.ensureStarted()
        observers += observeChanges({ settings.contributesClips }) { isOn -> if (isOn) resume() else cancelAll() }
        signInObservation = account.observeIsSignedIn { isSignedIn ->
            scope.launch(Dispatchers.Main) { if (isSignedIn) resume() else stop() }
        }
        if (!account.isAvailable) return
        pathMonitor.start { isSatisfied -> scope.launch { networkChanged(isOnline = isSatisfied) } }
    }

    /**
     * iOS's `$value.sink { Task { @MainActor in react(value) } }` over snapshot state: [react] runs for the value now,
     * then for each change, each time as a coroutine of its own, dispatched so it runs after the code that changed
     * the value. Snapshot state reports a value only when it changes, where `@Published` reports every assignment,
     * and two changes between apply notifications arrive as one: settings' switch can't flip twice that fast.
     */
    private fun <T> observeChanges(value: () -> T, react: suspend (T) -> Unit): Job {
        val initial = value()
        scope.launch(Dispatchers.Main) { react(initial) }
        return scope.launch {
            var isFirst = true
            snapshotFlow(value).collect { current ->
                val isInitial = isFirst && current == initial
                isFirst = false
                if (!isInitial) scope.launch(Dispatchers.Main) { react(current) }
            }
        }
    }

    fun networkChanged(isOnline: Boolean) {
        val cameBack = isOnline && !this.isOnline
        this.isOnline = isOnline
        if (cameBack) resume()
    }

    companion object {
        val shared: ContributionOutbox by lazy {
            ContributionOutbox(
                account = FarmAccount.shared,
                settings = TurnipSettingsStore.shared,
                store = ContributionOutboxStore(ContributionOutboxStore.defaultDirectory),
                savedClip = { ClipLibrary.shared.clip(it) },
                // The farm's own: a name only the user's synonyms know isn't one the farm accepts.
                vocabulary = { VocabularyStore.shared.farm },
            )
        }

        /**
         * How long a job stays queued before it is given up on, so pose data a farm fault keeps from landing doesn't
         * sit on the device and retry forever.
         */
        const val maximumAge: TimeInterval = 30.0 * 24 * 60 * 60

        /**
         * The farm's codes for what it will never accept as sent (`BACKEND_DESIGN.md` §7.2). Anything else it answers
         * with stays retryable, `INTERNAL` included.
         */
        private val permanentRefusals = setOf("VALIDATION_ERROR", "UNSUPPORTED_FORMAT", "NOT_FOUND")

        private val logger = TurnipLog("ContributionOutbox")

        const val maximumBackoff: TimeInterval = 3600.0

        /** Doubles from 30 seconds to an hour. */
        fun backoff(passes: Int): TimeInterval = min(30 * 2.0.pow(max(passes, 1) - 1), maximumBackoff)

        /**
         * Converts a wait in seconds to sleep nanoseconds without overflowing on negative, non-finite, or
         * out-of-range values.
         */
        fun sleepNanoseconds(seconds: TimeInterval): Long {
            if (seconds.isNaN() || seconds <= 0) return 0
            val clamped = min(seconds, maximumBackoff)
            return (clamped * 1_000_000_000).toLong()
        }

        fun disposition(error: Throwable): Disposition = when (error) {
            is FarmError.Unauthenticated -> Disposition.SignIn
            is FarmError.ConsentRequired -> Disposition.ConsentRequired
            is FarmError.RegionUnavailable -> Disposition.RegionUnavailable
            is FarmError.SourceAlreadyClaimed,
            is FarmError.AccountBlocked,
            is FarmError.UnknownLabel,
            -> Disposition.Drop
            is FarmError.RateLimited -> Disposition.Retry(error.retryAfter)
            is FarmError.Rejected -> if (error.code in permanentRefusals) Disposition.Drop else Disposition.Retry(null)
            else -> if (error is PoseEncodingError) Disposition.Drop else Disposition.Retry(null)
        }
    }
}

/**
 * Whether the device has a usable network, as iOS's `NWPathMonitor` reports it: the default network coming and
 * going. Starts only in the app (it needs the application context), never in JVM tests.
 */
private class NetworkPathMonitor {
    private var callback: ConnectivityManager.NetworkCallback? = null
    private var manager: ConnectivityManager? = null

    fun start(update: (Boolean) -> Unit) {
        if (!AppEnvironment.isInstalled || callback != null) return
        val manager = AppEnvironment.appContext.getSystemService(ConnectivityManager::class.java) ?: return
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) = update(true)

            override fun onLost(network: Network) = update(false)
        }
        try {
            manager.registerDefaultNetworkCallback(callback)
        } catch (e: RuntimeException) {
            TurnipLog("ContributionOutbox").error("Couldn't watch the network", e)
            return
        }
        this.manager = manager
        this.callback = callback
    }

    fun cancel() {
        val callback = callback ?: return
        runCatching { manager?.unregisterNetworkCallback(callback) }
        this.callback = null
    }
}

/**
 * Delivers snapshot-state changes to `snapshotFlow` observers outside a composition: Compose sends apply notifications
 * on each frame once a UI is up, but the outbox observes settings and the account before any UI exists (and in JVM
 * tests, where none ever does). Each global write schedules one notification on the app scope, as Compose's own
 * global snapshot manager does.
 */
internal object SnapshotNotifications {
    private val started = AtomicBoolean(false)
    private val pending = AtomicBoolean(false)

    fun ensureStarted() {
        if (!started.compareAndSet(false, true)) return
        Snapshot.registerGlobalWriteObserver {
            if (pending.compareAndSet(false, true)) {
                AppEnvironment.appScope.launch {
                    pending.set(false)
                    Snapshot.sendApplyNotifications()
                }
            }
        }
    }
}

// The outbox file's encodings. Local to this device, so they needn't match iOS's bytes, only round-trip exactly.

/** A UUID as Foundation writes it, upper-case. */
internal object UUIDSerializer : KSerializer<UUID> {
    override val descriptor: SerialDescriptor = PrimitiveSerialDescriptor("UUID", PrimitiveKind.STRING)

    override fun serialize(encoder: Encoder, value: UUID) = encoder.encodeString(value.uuidString)

    override fun deserialize(decoder: Decoder): UUID = UUID.fromString(decoder.decodeString())
}

/** An instant as ISO-8601, to the nanosecond. */
internal object InstantSerializer : KSerializer<Instant> {
    override val descriptor: SerialDescriptor = PrimitiveSerialDescriptor("Instant", PrimitiveKind.STRING)

    override fun serialize(encoder: Encoder, value: Instant) = encoder.encodeString(value.toString())

    override fun deserialize(decoder: Decoder): Instant = Instant.parse(decoder.decodeString())
}

/**
 * A pose value: a JSON number when finite, else "nan", "inf" or "-inf", as the iOS store's
 * `nonConformingFloatEncodingStrategy` spells them.
 */
internal object PoseValueSerializer : KSerializer<Float> {
    override val descriptor: SerialDescriptor = PrimitiveSerialDescriptor("PoseValue", PrimitiveKind.FLOAT)

    override fun serialize(encoder: Encoder, value: Float) = when {
        value.isNaN() -> encoder.encodeString("nan")
        value == Float.POSITIVE_INFINITY -> encoder.encodeString("inf")
        value == Float.NEGATIVE_INFINITY -> encoder.encodeString("-inf")
        else -> encoder.encodeFloat(value)
    }

    override fun deserialize(decoder: Decoder): Float {
        val primitive = (decoder as? JsonDecoder)?.decodeJsonElement()?.jsonPrimitive ?: return decoder.decodeFloat()
        if (!primitive.isString) return primitive.float
        return when (primitive.content) {
            "nan" -> Float.NaN
            "inf" -> Float.POSITIVE_INFINITY
            "-inf" -> Float.NEGATIVE_INFINITY
            else -> throw IllegalArgumentException("Not a pose value: ${primitive.content}")
        }
    }
}

/** [TrickWindow] through a surrogate of its stored properties, so trick detection's type needn't be serializable. */
internal object TrickWindowSerializer : KSerializer<TrickWindow> {
    @Serializable
    private data class Surrogate(val startTime: Double, val endTime: Double)

    override val descriptor: SerialDescriptor = Surrogate.serializer().descriptor

    override fun serialize(encoder: Encoder, value: TrickWindow) =
        encoder.encodeSerializableValue(Surrogate.serializer(), Surrogate(value.startTime, value.endTime))

    override fun deserialize(decoder: Decoder): TrickWindow =
        decoder.decodeSerializableValue(Surrogate.serializer())
            .let { TrickWindow(startTime = it.startTime, endTime = it.endTime) }
}

/** [ModelProposal] through a surrogate with iOS's keys; a proposal stored without `belowBarNames` reads as `[]`. */
internal object ModelProposalSerializer : KSerializer<ModelProposal> {
    @Serializable
    private data class Surrogate(
        val modelVersion: String,
        val suggestedNames: List<String>,
        val belowBarNames: List<String> = emptyList(),
        val suggestionsWithheld: Boolean,
    )

    override val descriptor: SerialDescriptor = Surrogate.serializer().descriptor

    override fun serialize(encoder: Encoder, value: ModelProposal) = encoder.encodeSerializableValue(
        Surrogate.serializer(),
        Surrogate(value.modelVersion, value.suggestedNames, value.belowBarNames, value.suggestionsWithheld),
    )

    override fun deserialize(decoder: Decoder): ModelProposal = decoder.decodeSerializableValue(Surrogate.serializer())
        .let {
            ModelProposal(
                modelVersion = it.modelVersion,
                suggestedNames = it.suggestedNames,
                belowBarNames = it.belowBarNames,
                suggestionsWithheld = it.suggestionsWithheld,
            )
        }
}
