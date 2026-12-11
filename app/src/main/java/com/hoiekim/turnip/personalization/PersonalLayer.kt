package com.hoiekim.turnip.personalization

import android.content.Context
import android.os.PowerManager
import androidx.compose.runtime.snapshots.Snapshot
import com.hoiekim.turnip.contribution.*
import com.hoiekim.turnip.foundation.AppEnvironment
import com.hoiekim.turnip.foundation.TurnipLog
import com.hoiekim.turnip.foundation.uuidString
import com.hoiekim.turnip.livepose.*
import com.hoiekim.turnip.modelupdates.*
import com.hoiekim.turnip.profile.*
import com.hoiekim.turnip.settings.*
import com.hoiekim.turnip.trickdetection.*
import com.hoiekim.turnip.trickmodel.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.consumeAsFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID
import kotlin.coroutines.ContinuationInterceptor
import kotlin.coroutines.CoroutineContext
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** What the rebuild needs of the trick model: its version, and a run over a stored pose. */
interface PoseEmbedder {
    val version: String
    val hasEmbeddings: Boolean

    /** Throws when the model can't run over [pose]. */
    fun windowEmbeddings(pose: ContributionPose): WindowEmbeddings?
}

/**
 * [TrickModel] as the rebuild reads it. iOS makes `TrickModel` itself conform to `PoseEmbedder`; Kotlin can't add a
 * supertype from outside its class, so the model is wrapped instead.
 */
fun TrickModel.asPoseEmbedder(): PoseEmbedder = TrickModelPoseEmbedder(this)

/** A run of this model over a stored pose, as the rebuild makes it. */
fun TrickModel.windowEmbeddings(pose: ContributionPose): WindowEmbeddings? =
    run(TrickModelInput(pose))?.let { windowEmbeddings(it, null) }

private class TrickModelPoseEmbedder(private val model: TrickModel) : PoseEmbedder {
    override val version: String get() = model.version
    override val hasEmbeddings: Boolean get() = model.hasEmbeddings

    override fun windowEmbeddings(pose: ContributionPose): WindowEmbeddings? = model.windowEmbeddings(pose)
}

/** How the layer asks for the rebuild to run, and calls it off. */
class PersonalRebuildScheduler(
    val schedule: () -> Unit,
    val cancel: () -> Unit,
)

/**
 * The device's personal layer over the central model (`docs/PERSONALIZATION_DESIGN.md`): it keeps each saved clip's
 * embedding and each stored pose's band segments under the active model, and offers name ranking and the keep layer,
 * each while it beats the central model on the user's own clips. In every other case, with the toggle off, too few
 * clips, a rebuild in progress or a model without embeddings, [ranking] and [keepLayer] are `null` and the app behaves
 * as `MODEL_CONTRACT.md` §3.3 says.
 *
 * Main-thread state, as the iOS class is `@MainActor`, because the naming screens read [ranking] as they draw: call
 * it on the main thread, and its suspending functions move there themselves. The work behind it, the fits, the gates,
 * the cache's file and the rebuild's model runs, stays off the main thread. Nothing here leaves the device or is
 * logged beyond counts.
 *
 * [namingSettles] is how long the library stays quiet before a name given on the Profile, which has no save of its
 * own, reaches the prototypes. [vocabularyChanges] rebuilds them when names regroup without the library changing: a
 * newer vocabulary, or the user marking two tricks as one or separating them (`docs/PROFILE_DESIGN.md` §4.5). Like a
 * Combine `$property`, it delivers the current vocabulary first.
 */
@OptIn(FlowPreview::class)
class PersonalLayer(
    private val library: ClipLibrary,
    settings: TurnipSettingsStore,
    private val vocabulary: () -> TrickVocabulary,
    vocabularyChanges: Flow<TrickVocabulary>? = null,
    private val cacheStore: PersonalCacheStore,
    private val activeVersion: () -> String?,
    private val loadModel: suspend () -> PoseEmbedder?,
    private val scheduler: PersonalRebuildScheduler,
    private val isTooHot: () -> Boolean = { thermalStateIsTooHot },
    namingSettles: Duration = 1.seconds,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
) {
    /** Name ranking when it is in use, `null` otherwise. */
    @Volatile
    var ranking: PersonalNameRanking? = null
        private set

    /**
     * The keep layer when it is in use, `null` otherwise. Analysis reads it as it starts, from its own thread, and only
     * under the model version it was fit for.
     */
    @Volatile
    var keepLayer: PersonalKeepLayer? = null
        private set

    private val main: CoroutineContext = scope.coroutineContext[ContinuationInterceptor] ?: Dispatchers.Main.immediate
    private var isEnabled: Boolean = settings.learnsFromClips
    private var cache: PersonalCache? = null
    private var refreshTask: Job? = null

    /**
     * The last write or delete of the cache's file: each waits on the one before, so the file ends as the last call
     * left it.
     */
    private var lastFileChange: Job? = null

    init {
        // Each subscription watches from here on, as a Combine `sink` set up in `init` does.
        val toggle = snapshotChanges { settings.learnsFromClips }
        val clips = snapshotChanges { library.clips }
        // Collecting starts here, on this thread, so closing the layer ends each subscription whatever the dispatcher.
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            toggle.drop(1).distinctUntilChanged().collect { isOn ->
                scope.launch { setEnabled(isOn) }
            }
        }
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            clips.drop(1).debounce(namingSettles).collect { refresh() }
        }
        if (vocabularyChanges != null) {
            scope.launch(start = CoroutineStart.UNDISPATCHED) {
                vocabularyChanges.drop(1).distinctUntilChanged().collect { refresh() }
            }
        }
    }

    /** Stops watching the settings, the library and the vocabulary: what releasing the iOS layer does. */
    fun close() {
        scope.cancel()
    }

    /**
     * [close], then waits until every subscription has ended: cancelling only asks, and a subscription still winding
     * down would otherwise reach the main dispatcher after its owner has gone (a test tearing down `Dispatchers.Main`).
     */
    suspend fun closeAndJoin() {
        scope.coroutineContext[Job]?.cancelAndJoin() ?: scope.cancel()
    }

    // Reading

    /**
     * What ranking adds for a clip with [embedding], or the names as they came when it adds nothing. Withheld on a
     * blind clip, where even their order stays plain (`MODEL_CONTRACT.md` §3.3 step 5). Tier 3 rides on the proposal,
     * not the ranking: the model's below-bar names show whether or not the layer is on or has passed its gate —
     * dropped on a blind clip along with tier 2.
     */
    fun suggestions(
        embedding: ClipEmbedding?,
        proposal: ModelProposal?,
        used: List<String>,
        given: List<ClipName>,
    ): PersonalSuggestions {
        val isBlind = proposal?.suggestionsWithheld == true
        val belowBar = if (isBlind) emptyList() else (proposal?.belowBarNames ?: emptyList())
        val ranking = ranking
        if (isBlind || embedding == null || ranking == null || ranking.modelVersion != embedding.modelVersion) {
            return PersonalSuggestions(used = used, belowBar = belowBar)
        }
        return ranking.suggestions(embedding.vector, used, given).copy(belowBar = belowBar)
    }

    /** The same for a saved clip, whose embedding the cache holds. */
    fun suggestions(clip: LibraryClip, used: List<String>): PersonalSuggestions =
        suggestions(cache?.clips?.get(clip.id.uuidString), clip.proposal, used, clip.names)

    // Keeping up

    /**
     * Brings the layer to the active model: picks up the cache built against it, or drops another version's and
     * starts again from the library (`MODEL_CONTRACT.md` §4). Safe to call as often as the app comes forward.
     *
     * Goes by the store's active version and never loads the model. `TrickModelLoader` loads once per launch and keeps
     * what it found, so a load from here, beside the launch's update check, would keep a model staged moments later
     * from every analysis of that launch, and the toggle would decide which central model analysis uses. A version the
     * first analysis activates reaches the layer the next time the app comes forward.
     */
    suspend fun start(): Unit = withContext(main) {
        if (!isEnabled) return@withContext
        val activeVersion = activeVersion
        val active = withContext(Dispatchers.Default) { activeVersion() }
        if (active == null) {
            cache = null
            ranking = null
            keepLayer = null
            return@withContext
        }
        if (cache?.modelVersion == active) {
            refresh()
            return@withContext
        }
        val store = cacheStore
        val pending = lastFileChange
        // Behind any change still queued: read ahead of the toggle's delete, the file it was turned off to remove
        // would come back.
        val stored = withContext(Dispatchers.IO) {
            pending?.join()
            store.load()
        }
        // The toggle can go off, or another start land, while the file was being read.
        if (!isEnabled || cache?.modelVersion == active) return@withContext
        cache = if (stored != null && stored.modelVersion == active) {
            stored
        } else {
            PersonalCache(modelVersion = active, isRebuilt = library.clips.none { it.poseID != null })
        }
        refresh()
    }

    /**
     * A save's embeddings and band segments, from the analysis that just ran (§6.1). Nothing else to do: no model runs
     * over earlier sources.
     */
    fun record(save: LibrarySave) {
        val cache = cache
        if (!isEnabled || cache == null) return
        val clips = cache.clips.toMutableMap()
        for (clip in save.clips) {
            val embedding = clip.embedding ?: continue
            if (embedding.modelVersion != cache.modelVersion) continue
            clips[clip.id.uuidString] = embedding
        }
        val bandSegments = cache.bandSegments.toMutableMap()
        for ((poseID, run) in save.runs) {
            if (run.modelVersion == cache.modelVersion) bandSegments[poseID] = run.bandSegments
        }
        this.cache = cache.copy(clips = clips, bandSegments = bandSegments)
        refresh()
    }

    /**
     * Works prototypes, the keep layer and both gates out again from the library's current names, clips and trashed
     * proposals, off the main thread, and keeps the cache's file in step. Clips and poses gone from the library leave
     * the cache here.
     */
    fun refresh(): Job {
        refreshTask?.cancel()
        val current = cache
        if (!isEnabled || current == null) {
            ranking = null
            keepLayer = null
            return finishedJob()
        }
        val clips = library.clips
        val known = clips.mapTo(HashSet()) { it.id.uuidString }
        val storedPoses = clips.mapNotNullTo(HashSet()) { it.poseID }
        val cache = current.copy(
            clips = current.clips.filterKeys { it in known },
            bandSegments = current.bandSegments.filterKeys { it in storedPoses },
        )
        this.cache = cache
        persist(cache)
        if (!cache.isRebuilt) {
            ranking = null
            keepLayer = null
            scheduler.schedule()
            return finishedJob()
        }
        val vocabulary = vocabulary()
        val dismissed = library.dismissedWindows
        val task = scope.launch {
            val (ranking, keepLayer) = withContext(Dispatchers.Default) {
                ranking(clips, cache, vocabulary) to keepLayer(clips, dismissed, cache)
            }
            if (!isActive) return@launch
            this@PersonalLayer.ranking = ranking
            this@PersonalLayer.keepLayer = keepLayer
        }
        refreshTask = task
        return task
    }

    private suspend fun setEnabled(isOn: Boolean) {
        isEnabled = isOn
        if (isOn) {
            start()
            return
        }
        refreshTask?.cancel()
        ranking = null
        keepLayer = null
        cache = null
        scheduler.cancel()
        changeFile { it.delete() }
        library.removeDismissedWindows()
    }

    private fun persist(cache: PersonalCache) {
        changeFile { it.save(cache) }
    }

    private fun changeFile(change: (PersonalCacheStore) -> Unit) {
        val store = cacheStore
        val previous = lastFileChange
        lastFileChange = AppEnvironment.appScope.launch(Dispatchers.IO) {
            previous?.join()
            change(store)
        }
    }

    /** Waits for what [refresh] and the cache's file have in flight. */
    suspend fun settle() {
        withContext(main) { refreshTask }?.join()
        withContext(main) { lastFileChange }?.join()
    }

    // Rebuilding

    /**
     * The second pass after a model update (§6.2): runs the model over each stored pose not yet done, keeping its
     * clips' embeddings and its band segments, then turns the layer back on through the gates. Picks up where the last
     * run stopped. Returns whether it finished; it stops early when [shouldStop] says so or the device runs hot, and
     * asks to run again.
     *
     * Each pass picks its pose from the cache as it stands, because turning the toggle off and on mid-run starts the
     * cache over and the poses already done have to run again. A model without embeddings, which only its load can
     * show, has nothing to run: the rebuild ends there and the layer stays off, with no clip to rank.
     */
    suspend fun rebuild(shouldStop: () -> Boolean = { false }): Boolean = withContext(main) {
        start()
        if (!isEnabled || cache?.isRebuilt != false) return@withContext true
        val model = loadModel() ?: return@withContext true
        // This load can be the one that activates a staged model, and the layer follows it.
        start()
        val clipsWithPose = if (model.hasEmbeddings) library.clips.filter { it.poseID != null } else emptyList()
        val clipsByPose = clipsWithPose.groupBy { it.poseID ?: "" }
        val sortedPoses = clipsByPose.entries.sortedBy { it.key }
        val poses = library.poseStore
        while (isEnabled) {
            val started = cache ?: break
            if (started.modelVersion != model.version) break
            val (poseID, clips) = sortedPoses.firstOrNull { it.key !in started.rebuiltPoseIDs } ?: break
            if (shouldStop() || isTooHot()) {
                scheduler.schedule()
                return@withContext false
            }
            val windows = clips.map { it.id to TrickWindow(startTime = it.startTime, endTime = it.endTime) }
            val rebuilt = withContext(Dispatchers.Default) { rebuilt(windows, poseID, poses, model) }
            val current = cache
            if (!isEnabled || current == null || current.modelVersion != model.version) return@withContext false
            val updated = current.copy(
                clips = current.clips + rebuilt.embeddings,
                bandSegments = rebuilt.bandSegments?.let { current.bandSegments + (poseID to it) }
                    ?: current.bandSegments,
                rebuiltPoseIDs = current.rebuiltPoseIDs + poseID,
            )
            cache = updated
            persist(updated)
        }
        val current = cache
        if (!isEnabled || current == null || current.modelVersion != model.version) return@withContext false
        val finished = current.copy(isRebuilt = true)
        cache = finished
        scheduler.cancel()
        refresh().join()
        val bandSegments = finished.bandSegments.values.sumOf { it.size }
        logger.notice(
            "Personal rebuild finished: ${clipsByPose.size} poses, ${finished.clips.size} clips, " +
                "$bandSegments band segments",
        )
        true
    }

    /** What one stored pose gave the rebuild: its clips' embeddings, and its band segments when the model ran. */
    private class Rebuilt(
        val embeddings: Map<String, ClipEmbedding>,
        val bandSegments: List<BandSegment>?,
    )

    companion object {
        private val logger = TurnipLog("Personalization")

        val shared: PersonalLayer by lazy {
            PersonalLayer(
                library = ClipLibrary.shared,
                settings = TurnipSettingsStore.shared,
                vocabulary = { VocabularyStore.shared.current },
                vocabularyChanges = snapshotChanges { VocabularyStore.shared.current },
                cacheStore = PersonalCacheStore(PersonalCacheStore.defaultFileURL),
                activeVersion = { ModelUpdateStore.production?.activeModel()?.version?.rawValue },
                loadModel = { TrickModelLoader.shared.model()?.asPoseEmbedder() },
                scheduler = PersonalRebuildTask.scheduler,
            )
        }

        /**
         * Serious or worse, as live pose backs off (`LivePoseThermalPolicy`), from the thermal status Android reports.
         */
        val thermalStateIsTooHot: Boolean
            get() {
                val power = AppEnvironment.appContext.getSystemService(Context.POWER_SERVICE) as? PowerManager
                    ?: return false
                val state = ThermalState.fromThermalStatus(power.currentThermalStatus)
                return LivePoseThermalPolicy.response(state) != LivePoseThermalPolicy.Response.normal
            }

        private fun ranking(
            clips: List<LibraryClip>,
            cache: PersonalCache,
            vocabulary: TrickVocabulary,
        ): PersonalNameRanking? {
            val examples = PersonalExample.examples(clips, cache.clips, vocabulary)
            val outcome = NameRankingGate.outcome(examples) ?: return null
            logger.notice(
                "Name ranking gate: ${outcome.clips} clips, personal ${outcome.personalHits}, " +
                    "central ${outcome.centralHits}",
            )
            if (!outcome.passes) return null
            return PersonalNameRanking(
                modelVersion = cache.modelVersion,
                prototypes = NamePrototypes(examples).all(),
                vocabulary = vocabulary,
            )
        }

        /** The keep layer fit on every labeled band segment, once it has passed its gate (§4.3, §5). */
        private fun keepLayer(
            clips: List<LibraryClip>,
            dismissed: List<DismissedWindow>,
            cache: PersonalCache,
        ): PersonalKeepLayer? {
            val examples = KeepExample.examples(cache.bandSegments, clips, dismissed)
            val width = examples.firstOrNull()?.vector?.size
            val outcome = width?.let { KeepLayerGate.outcome(examples, it) }
            if (width == null || outcome == null) {
                logger.notice("Keep layer gate: ${examples.size} labeled band segments, too few")
                return null
            }
            logger.notice(
                "Keep layer gate: ${outcome.examples} labeled band segments, ${outcome.heldOut} held out, " +
                    if (outcome.passes) "passed" else "failed",
            )
            if (!outcome.passes) return null
            return PersonalKeepLayer(modelVersion = cache.modelVersion, parameters = KeepLayerFit.fit(examples, width))
        }

        /**
         * One stored pose's clips and band segments under [model]. A pose that can't be read or run contributes
         * nothing and isn't tried again, so one bad file can't hold the layer off.
         */
        private fun rebuilt(
            clips: List<Pair<UUID, TrickWindow>>,
            poseID: String,
            poses: SourcePoseStore,
            model: PoseEmbedder,
        ): Rebuilt {
            val pose = poses.pose(poseID) ?: return Rebuilt(emptyMap(), null)
            return try {
                val rows = model.windowEmbeddings(pose) ?: return Rebuilt(emptyMap(), null)
                val embeddings = LinkedHashMap<String, ClipEmbedding>()
                for ((id, window) in clips) {
                    rows.clipEmbedding(window)?.let { embeddings[id.uuidString] = it }
                }
                Rebuilt(embeddings, rows.bandSegments)
            } catch (error: Exception) {
                logger.error("Personal rebuild skipped a pose: $error")
                Rebuilt(emptyMap(), null)
            }
        }

        private fun finishedJob(): Job = Job().apply { complete() }
    }
}

/**
 * Every value [read] takes, as a Combine `$property` subscription delivers them: the current one first, then one for
 * each write that leaves a different value, in order and none merged into the next. Compose's `snapshotFlow` merges
 * the writes made between two frames, and the toggle turned off and straight back on has to reach the layer as both,
 * since off deletes what the layer keeps. The observers are registered at once, so nothing written after this call
 * is missed, and they are dropped when the collection ends. Read on any thread; writes are seen on the thread that
 * makes them.
 */
private fun <T> snapshotChanges(read: () -> T): Flow<T> {
    // Read without registering the read with whatever snapshot observer the writing thread is under.
    val observe = { Snapshot.withoutReadObservation(read) }
    val channel = Channel<T>(Channel.UNLIMITED)
    val lock = Any()
    var last = observe()
    channel.trySend(last)
    fun check() {
        val value = observe()
        synchronized(lock) {
            if (value != last) {
                last = value
                channel.trySend(value)
            }
        }
    }
    // Every write to snapshot state outside a snapshot, as it happens, and every snapshot applied.
    val writes = Snapshot.registerGlobalWriteObserver { check() }
    val applies = Snapshot.registerApplyObserver { _, _ -> check() }
    channel.invokeOnClose {
        writes.dispose()
        applies.dispose()
    }
    return channel.consumeAsFlow()
}
