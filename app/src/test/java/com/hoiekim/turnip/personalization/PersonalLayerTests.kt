package com.hoiekim.turnip.personalization

import com.hoiekim.turnip.cliplist.*
import com.hoiekim.turnip.contribution.*
import com.hoiekim.turnip.foundation.AppDirectories
import com.hoiekim.turnip.foundation.InMemoryKeyValueStore
import com.hoiekim.turnip.foundation.TurnipJson
import com.hoiekim.turnip.foundation.uuidString
import com.hoiekim.turnip.livepose.*
import com.hoiekim.turnip.processing.*
import com.hoiekim.turnip.profile.*
import com.hoiekim.turnip.settings.*
import com.hoiekim.turnip.trickdetection.*
import com.hoiekim.turnip.trickmodel.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExecutorCoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestResult
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import kotlinx.serialization.Serializable
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.net.URI
import java.nio.file.Files
import java.time.Instant
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * Stands in for the trick model: every pose comes out as one row along the axis it gives it, and it remembers which
 * poses it ran over. [heldRun] is the run, counting from 1, that waits inside the model until [releaseHeldRun]; [run],
 * when given, is what every pose comes out as.
 */
private class FakeModel(
    override val version: String = "v1",
    override val hasEmbeddings: Boolean = true,
    private val failing: Set<Float> = emptySet(),
    private val heldRun: Int? = null,
    run: WindowEmbeddings? = null,
) : PoseEmbedder {
    private val lock = Any()
    private val ranPoses = mutableListOf<ContributionPose>()
    private val fixedRun = run
    private val release = Semaphore(0)

    val runCount: Int get() = synchronized(lock) { ranPoses.size }

    fun releaseHeldRun() {
        release.release()
    }

    override fun windowEmbeddings(pose: ContributionPose): WindowEmbeddings? {
        val run = synchronized(lock) {
            ranPoses.add(pose)
            ranPoses.size
        }
        // Bounded, so a test that fails before it releases the run still ends.
        if (run == heldRun) release.tryAcquire(30, TimeUnit.SECONDS)
        val first = pose.slots.firstOrNull()?.firstOrNull() ?: 0f
        if (first in failing) throw TrickModelError.UnexpectedOutput
        fixedRun?.let { return it }
        return WindowEmbeddings(
            personID = null,
            modelVersion = version,
            descriptor = TrickModelDescriptor(
                classes = listOf("background", "cork"),
                windowFrames = 10,
                windowStride = 5,
            ),
            rows = listOf(PersonalFixture.axis(0), PersonalFixture.axis(0), PersonalFixture.axis(0)),
            probabilities = listOf(listOf(0f, 1f), listOf(0f, 1f), listOf(0f, 1f)),
        )
    }
}

/** An XCTUnwrap: fails the test on `null`. */
private fun <T : Any> unwrap(value: T?, message: String? = null): T {
    assertNotNull(message, value)
    return value!!
}

/**
 * Main-thread tests, as the iOS class is `@MainActor`: the main dispatcher is one thread of the test's own, and each
 * test runs on it in real time, since the layer's work runs on the real background dispatchers and the waits below
 * poll as the iOS ones do.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class PersonalLayerTests {
    private lateinit var main: ExecutorCoroutineDispatcher
    private lateinit var directory: File
    private lateinit var defaults: InMemoryKeyValueStore
    private lateinit var library: ClipLibrary
    private lateinit var settings: TurnipSettingsStore
    private val layers = mutableListOf<PersonalLayer>()

    private val cacheURL: File get() = directory.resolve("cache/personal-cache.json")
    private val cacheStore: PersonalCacheStore get() = PersonalCacheStore(cacheURL)
    private val libraryURL: File get() = directory.resolve("library.json")

    @Before
    fun setUp() {
        main = Executors.newSingleThreadExecutor { Thread(it, "PersonalLayerTests.main") }.asCoroutineDispatcher()
        Dispatchers.setMain(main)
        directory = Files.createTempDirectory("turnip-personal-test-${UUID.randomUUID().uuidString}").toFile()
        defaults = InMemoryKeyValueStore()
        runBlocking(main) {
            settings = TurnipSettingsStore(defaults)
            library = ClipLibrary(fileURL = libraryURL, vocabulary = { PersonalFixture.vocabulary }, announce = {})
        }
    }

    @After
    fun tearDown() {
        runBlocking(main) {
            for (layer in layers) {
                layer.settle()
                layer.closeAndJoin()
            }
        }
        layers.clear()
        Dispatchers.resetMain()
        main.close()
        AppDirectories.useRootForTests(null)
        directory.deleteRecursively()
    }

    /** A test body on the main thread. */
    private fun onMain(body: suspend CoroutineScope.() -> Unit): TestResult = runTest {
        withContext(Dispatchers.Main, body)
    }

    /** Waits while [condition] holds, `attempts` times 5 ms at most, as the iOS tests' `for … where` loops do. */
    private suspend fun waitWhile(attempts: Int = 200, condition: () -> Boolean) {
        repeat(attempts) {
            if (!condition()) return
            delay(5)
        }
    }

    /** [activeVersion] is what the store reports after that many loads; left out, it is the model's own. */
    private fun makeLayer(
        model: PoseEmbedder? = FakeModel(),
        activeVersion: ((loads: Int) -> String?)? = null,
        isTooHot: () -> Boolean = { false },
        namingSettles: Duration = 600.seconds,
        vocabulary: () -> TrickVocabulary = { PersonalFixture.vocabulary },
        vocabularyChanges: Flow<TrickVocabulary>? = null,
    ): PersonalLayer {
        val counts = Counts()
        this.counts = counts
        val layer = PersonalLayer(
            library = library,
            settings = settings,
            vocabulary = vocabulary,
            vocabularyChanges = vocabularyChanges,
            cacheStore = cacheStore,
            activeVersion = { if (activeVersion != null) activeVersion(counts.loadCount) else model?.version },
            loadModel = {
                counts.addLoad()
                model
            },
            scheduler = PersonalRebuildScheduler(
                schedule = { counts.addScheduled() },
                cancel = { counts.addCancelled() },
            ),
            isTooHot = isTooHot,
            namingSettles = namingSettles,
        )
        layers.add(layer)
        return layer
    }

    private class Counts {
        private val lock = Any()
        private var scheduled = 0
        private var cancelled = 0
        private var loads = 0
        val scheduledCount: Int get() = synchronized(lock) { scheduled }
        val cancelledCount: Int get() = synchronized(lock) { cancelled }
        val loadCount: Int get() = synchronized(lock) { loads }

        fun addScheduled() = synchronized(lock) { scheduled += 1 }

        fun addCancelled() = synchronized(lock) { cancelled += 1 }

        fun addLoad() = synchronized(lock) { loads += 1 }
    }

    private var counts = Counts()

    private fun embedding(
        version: String = "v1",
        axis: Int = 0,
        central: List<String> = emptyList(),
    ): ClipEmbedding =
        ClipEmbedding(modelVersion = version, vector = PersonalFixture.axis(axis), centralNames = central)

    /** A save of one clip on its own video, so nothing about it is in tier 1 for the others. */
    private fun save(
        name: String,
        embedding: ClipEmbedding?,
        poseID: String? = null,
        id: UUID = UUID.randomUUID(),
        layer: PersonalLayer?,
    ) {
        val saved = LibrarySave(
            sourceAssetID = UUID.randomUUID().uuidString,
            sourceDuration = 10.0,
            clips = listOf(
                LibrarySave.Clip(
                    id = id,
                    window = TrickWindow(startTime = 0.0, endTime = 1.5),
                    exportAssetID = "export",
                    names = listOf(ClipName(name = name, origin = LabelOrigin.typed)),
                    isMe = true,
                    isAutoDetected = true,
                    proposal = null,
                    poseID = poseID,
                    embedding = embedding,
                ),
            ),
        )
        library.record(saved, sourceRecordedAt = Instant.now())
        layer?.record(saved)
    }

    private fun saveFlashKicks(count: Int, layer: PersonalLayer) {
        repeat(count) {
            save(name = "flash kick", embedding = embedding(central = listOf("cork")), layer = layer)
        }
    }

    private fun storedPose(value: Float): String = unwrap(
        library.poseStore.store(ContributionPose(sampleRate = 10f, slots = listOf(List(51) { value }, null))),
    )

    // Falling back to the central model

    @Test
    fun testWithoutAModelThereIsNoRanking() = onMain {
        val layer = makeLayer(model = null)
        layer.start()
        saveFlashKicks(12, layer)
        layer.refresh().join()
        assertNull(layer.ranking)
    }

    /**
     * Only the load can show a model has no embeddings, so its rebuild runs nothing and ends, and the layer stops
     * asking for one.
     */
    @Test
    fun testAModelWithoutEmbeddingsHasNoRanking() = onMain {
        for (index in 0 until 12) {
            save(name = "flash kick", embedding = null, poseID = storedPose((index + 1).toFloat() / 20), layer = null)
        }
        val model = FakeModel(hasEmbeddings = false)
        val layer = makeLayer(model = model)

        val finished = layer.rebuild()
        layer.settle()

        assertTrue(finished)
        assertEquals(0, model.runCount)
        assertNull(layer.ranking)
        assertEquals(true, cacheStore.load()?.isRebuilt)
        val scheduledBefore = counts.scheduledCount
        layer.start()
        layer.settle()
        assertEquals(scheduledBefore, counts.scheduledCount)
    }

    /** The launch's one load belongs to the first analysis, so a model staged moments after launch still reaches it. */
    @Test
    fun testComingForwardNeverLoadsTheModel() = onMain {
        val first = makeLayer()
        first.start()
        saveFlashKicks(10, first)
        first.refresh().join()
        first.settle()
        assertNotNull(first.ranking)
        assertEquals(0, counts.loadCount)

        save(name = "flash kick", embedding = null, poseID = storedPose(0.2f), layer = null)
        val evicted = makeLayer(model = FakeModel(version = "v2"))
        evicted.start()
        evicted.settle()
        assertEquals("even when the cache has to start again", 0, counts.loadCount)
    }

    @Test
    fun testTheToggleBackOnNeverLoadsTheModel() = onMain {
        save(name = "flash kick", embedding = null, poseID = storedPose(0.2f), layer = null)
        val layer = makeLayer()
        settings.learnsFromClips = false
        waitWhile { counts.cancelledCount == 0 }
        settings.learnsFromClips = true
        waitWhile { counts.scheduledCount == 0 }
        layer.settle()
        assertTrue(counts.scheduledCount > 0)
        assertEquals(0, counts.loadCount)
    }

    @Test
    fun testARebuildWithNothingToDoNeverLoadsTheModel() = onMain {
        val layer = makeLayer()
        val finished = layer.rebuild()
        assertTrue(finished)
        assertEquals(0, counts.loadCount)
    }

    @Test
    fun testTooFewClipsHaveNoRanking() = onMain {
        val layer = makeLayer()
        layer.start()
        saveFlashKicks(9, layer)
        layer.refresh().join()
        assertNull(layer.ranking)
    }

    @Test
    fun testAGateThatFailsLeavesNoRanking() = onMain {
        val layer = makeLayer()
        layer.start()
        repeat(12) {
            save(name = "cork", embedding = embedding(central = listOf("cork")), layer = layer)
        }
        layer.refresh().join()
        assertNull(layer.ranking)
    }

    // After each save

    @Test
    fun testRankingTurnsOnOnceTheSavesBeatTheCentralModel() = onMain {
        val layer = makeLayer()
        layer.start()
        saveFlashKicks(10, layer)
        layer.refresh().join()

        val ranking = unwrap(layer.ranking)
        assertEquals("v1", ranking.modelVersion)
        assertEquals(listOf("flash kick"), ranking.prototypes.map { it.name })
    }

    @Test
    fun testANewClipGetsTheNearestNameAfterTheVideosOwn() = onMain {
        val layer = makeLayer()
        layer.start()
        saveFlashKicks(10, layer)
        layer.refresh().join()

        val suggestions = layer.suggestions(embedding(), proposal = null, used = listOf("hook"), given = emptyList())
        assertEquals(PersonalSuggestions(used = listOf("hook"), nearest = listOf("flash kick")), suggestions)
    }

    /** Withheld on a blind clip, down to tier 1's order (`MODEL_CONTRACT.md` §3.3 step 5). */
    @Test
    fun testABlindClipGetsNoRanking() = onMain {
        val layer = makeLayer()
        layer.start()
        saveFlashKicks(10, layer)
        layer.refresh().join()
        val blind = ModelProposal(
            modelVersion = "v1",
            suggestedNames = emptyList(),
            belowBarNames = listOf("gainer"),
            suggestionsWithheld = true,
        )

        val suggestions = layer.suggestions(
            embedding(),
            proposal = blind,
            used = listOf("hook", "flash kick"),
            given = emptyList(),
        )

        assertEquals(PersonalSuggestions(used = listOf("hook", "flash kick")), suggestions)
    }

    /** Tier 3 rides on the proposal, not the ranking: it shows with no embedding and no ranking. */
    @Test
    fun testABelowBarNameShowsWithoutAnEmbedding() = onMain {
        val layer = makeLayer()
        layer.start()
        saveFlashKicks(10, layer)
        layer.refresh().join()
        val proposal = ModelProposal(
            modelVersion = "v1",
            suggestedNames = emptyList(),
            belowBarNames = listOf("gainer"),
            suggestionsWithheld = false,
        )

        val suggestions = layer.suggestions(null, proposal = proposal, used = listOf("hook"), given = emptyList())

        assertEquals(PersonalSuggestions(used = listOf("hook"), belowBar = listOf("gainer")), suggestions)
    }

    @Test
    fun testAModelProposedClipThatIsntBlindGetsRanking() = onMain {
        val layer = makeLayer()
        layer.start()
        saveFlashKicks(10, layer)
        layer.refresh().join()
        val proposal = ModelProposal(modelVersion = "v1", suggestedNames = emptyList(), suggestionsWithheld = false)

        val suggestions = layer.suggestions(embedding(), proposal = proposal, used = emptyList(), given = emptyList())

        assertEquals(listOf("flash kick"), suggestions.nearest)
    }

    /** Tier 3 shows alongside the ranking, after tier 2. */
    @Test
    fun testABelowBarNameShowsAlongsideRanking() = onMain {
        val layer = makeLayer()
        layer.start()
        saveFlashKicks(10, layer)
        layer.refresh().join()
        val proposal = ModelProposal(
            modelVersion = "v1",
            suggestedNames = emptyList(),
            belowBarNames = listOf("gainer"),
            suggestionsWithheld = false,
        )

        val suggestions = layer.suggestions(
            embedding(),
            proposal = proposal,
            used = listOf("hook"),
            given = emptyList(),
        )

        assertEquals(listOf("flash kick"), suggestions.nearest)
        assertEquals(listOf("gainer"), suggestions.belowBar)
    }

    @Test
    fun testAClipWithoutAnEmbeddingGetsNoRanking() = onMain {
        val layer = makeLayer()
        layer.start()
        saveFlashKicks(10, layer)
        layer.refresh().join()
        assertEquals(
            PersonalSuggestions(used = listOf("hook")),
            layer.suggestions(null, proposal = null, used = listOf("hook"), given = emptyList()),
        )
    }

    /** Two versions' embeddings live in different spaces. */
    @Test
    fun testAnEmbeddingFromAnotherVersionGetsNoRanking() = onMain {
        val layer = makeLayer()
        layer.start()
        saveFlashKicks(10, layer)
        layer.refresh().join()
        assertEquals(
            PersonalSuggestions(used = emptyList()),
            layer.suggestions(embedding("v2"), proposal = null, used = emptyList(), given = emptyList()),
        )
    }

    @Test
    fun testASavedClipReadsItsEmbeddingFromTheCache() = onMain {
        val layer = makeLayer()
        layer.start()
        saveFlashKicks(11, layer)
        layer.refresh().join()
        val clip = unwrap(library.clips.firstOrNull())

        assertEquals(emptyList<String>(), layer.suggestions(clip, used = emptyList()).nearest)
        library.removeName(clip.names[0], clip.id)
        layer.refresh().join()
        val renamed = unwrap(library.clip(clip.id))
        assertEquals(listOf("flash kick"), layer.suggestions(renamed, used = emptyList()).nearest)
    }

    @Test
    fun testASavedBlindClipGetsNoRanking() = onMain {
        val layer = makeLayer()
        layer.start()
        saveFlashKicks(10, layer)
        layer.refresh().join()
        val clip = unwrap(library.clips.firstOrNull()).copy(
            names = emptyList(),
            proposal = ModelProposal(
                modelVersion = "v1",
                suggestedNames = emptyList(),
                belowBarNames = listOf("gainer"),
                suggestionsWithheld = true,
            ),
        )
        assertEquals(PersonalSuggestions(used = listOf("hook")), layer.suggestions(clip, used = listOf("hook")))
    }

    /**
     * Two tricks marked as one regroup the prototypes with no change to the library (`docs/PROFILE_DESIGN.md` §4.5),
     * and separating them splits them again.
     */
    @Test
    fun testAVocabularyChangeRegroupsThePrototypes() = onMain {
        var current = PersonalFixture.vocabulary
        val changes = MutableStateFlow(current)
        val layer = makeLayer(vocabulary = { current }, vocabularyChanges = changes)
        layer.start()
        saveFlashKicks(10, layer)
        for (clip in library.clips.take(4)) {
            library.addName("twist", LabelOrigin.typed, clip.id)
        }
        layer.refresh().join()
        assertEquals(setOf("flash kick", "twist"), prototypeKeys(layer))

        current = PersonalFixture.vocabulary.merging(listOf(TrickSynonym(name = "twist", sameAs = "flash kick")))
        changes.value = current
        waitWhile { layer.ranking?.prototypes?.size != 1 }
        assertEquals(setOf("flash kick"), prototypeKeys(layer))

        current = PersonalFixture.vocabulary
        changes.value = current
        waitWhile { layer.ranking?.prototypes?.size != 2 }
        assertEquals(setOf("flash kick", "twist"), prototypeKeys(layer))
    }

    private fun prototypeKeys(layer: PersonalLayer): Set<String> =
        layer.ranking?.prototypes?.map { it.key }?.toSet() ?: emptySet()

    /** Names change after a save, and nothing but the library knows. */
    @Test
    fun testANameGivenOnTheProfileReachesThePrototypes() = onMain {
        val layer = makeLayer(namingSettles = 1.milliseconds)
        layer.start()
        saveFlashKicks(10, layer)
        layer.refresh().join()
        for (clip in library.clips.take(4)) {
            library.addName("twist", LabelOrigin.typed, clip.id)
        }
        waitWhile { layer.ranking?.prototypes?.size != 2 }
        assertEquals(setOf("flash kick", "twist"), prototypeKeys(layer))
    }

    /** An embedding made under one version is no use to a layer built on another. */
    @Test
    fun testASavesEmbeddingFromAnotherVersionIsNotKept() = onMain {
        val layer = makeLayer()
        layer.start()
        repeat(12) {
            save(name = "flash kick", embedding = embedding("v0"), layer = layer)
        }
        layer.refresh().join()
        assertNull(layer.ranking)
    }

    @Test
    fun testAClipGoneFromTheLibraryLeavesTheCache() = onMain {
        val layer = makeLayer()
        layer.start()
        saveFlashKicks(3, layer)
        layer.refresh().join()
        library.delete(unwrap(library.clips.firstOrNull()?.id))
        layer.refresh().join()
        layer.settle()
        assertEquals(2, cacheStore.load()?.clips?.size)
    }

    // What it stores

    @Test
    fun testTheCacheIsReadBackByTheNextLaunch() = onMain {
        val first = makeLayer()
        first.start()
        saveFlashKicks(10, first)
        first.refresh().join()
        first.settle()

        val second = makeLayer()
        second.start()
        second.refresh().join()

        assertNotNull(second.ranking)
    }

    /** A save writes nothing of the embedding into the library, which is in device backups. */
    @Test
    fun testEmbeddingsStayOutOfTheLibraryFile() = onMain {
        val layer = makeLayer()
        layer.start()
        saveFlashKicks(3, layer)
        layer.settle()
        val file = libraryURL.readText()
        assertFalse(file.contains("vector"))
        assertFalse(file.contains("embedding"))
    }

    // On a model update

    @Test
    fun testAnotherVersionDropsTheOldCacheAndTurnsTheLayerOffUntilItRebuilds() = onMain {
        val poseID = storedPose(0.2f)
        val first = makeLayer()
        first.start()
        repeat(10) {
            save(name = "flash kick", embedding = embedding(central = listOf("cork")), poseID = poseID, layer = first)
        }
        first.refresh().join()
        first.settle()
        assertNotNull(first.ranking)

        val updated = makeLayer(model = FakeModel(version = "v2"))
        updated.start()
        updated.settle()

        assertNull(updated.ranking)
        assertEquals("v2", cacheStore.load()?.modelVersion)
        assertEquals(emptyMap<String, ClipEmbedding>(), cacheStore.load()?.clips)
        assertTrue(counts.scheduledCount > 0)
    }

    @Test
    fun testTheRebuildRunsTheNewModelOverEachStoredPoseOnce() = onMain {
        val poseIDs = (0 until 10).map { storedPose((it + 1).toFloat() / 20) }
        for (poseID in poseIDs) {
            save(name = "flash kick", embedding = null, poseID = poseID, layer = null)
        }
        val model = FakeModel()
        val layer = makeLayer(model = model)

        val finished = layer.rebuild()

        assertTrue(finished)
        assertEquals(10, model.runCount)
        assertNotNull("the rebuild ends by turning the layer back on through the gate", layer.ranking)
        assertTrue("and leaves no second run queued", counts.cancelledCount > 0)
    }

    /**
     * The rebuild's load tries a staged model first, and the store makes it active, so the run that began on the old
     * version carries on under the new one.
     */
    @Test
    fun testTheRebuildFollowsTheModelItsLoadActivates() = onMain {
        for (index in 0 until 10) {
            save(name = "flash kick", embedding = null, poseID = storedPose((index + 1).toFloat() / 20), layer = null)
        }
        val staged = FakeModel(version = "v2")
        val layer = makeLayer(model = staged, activeVersion = { loads -> if (loads == 0) "v1" else "v2" })

        val finished = layer.rebuild()
        layer.settle()

        assertTrue(finished)
        assertEquals(10, staged.runCount)
        assertEquals("v2", cacheStore.load()?.modelVersion)
        assertEquals(true, cacheStore.load()?.isRebuilt)
        assertNotNull(layer.ranking)
    }

    /** Two clips of a person share a pose, which runs once. */
    @Test
    fun testClipsThatShareAPoseRunItOnce() = onMain {
        val poseID = storedPose(0.2f)
        save(name = "flash kick", embedding = null, poseID = poseID, layer = null)
        save(name = "flash kick", embedding = null, poseID = poseID, layer = null)
        val model = FakeModel()

        makeLayer(model = model).rebuild()

        assertEquals(1, model.runCount)
    }

    @Test
    fun testTheRebuildIsNeverStartedWithoutAModel() = onMain {
        save(name = "flash kick", embedding = null, poseID = storedPose(0.2f), layer = null)
        val layer = makeLayer(model = null)
        layer.start()
        layer.settle()
        assertEquals(0, counts.scheduledCount)
    }

    @Test
    fun testAnInterruptedRebuildPicksUpWhereItStopped() = onMain {
        for (index in 0 until 4) {
            save(name = "flash kick", embedding = null, poseID = storedPose((index + 1).toFloat() / 10), layer = null)
        }
        val model = FakeModel()
        val layer = makeLayer(model = model)
        val stopsAfterTwo = StopAfter(2)

        val first = layer.rebuild { stopsAfterTwo.shouldStop() }
        assertFalse(first)
        assertEquals(2, model.runCount)
        assertNull("off until it has been through every pose", layer.ranking)
        assertTrue("it asks to run again", counts.scheduledCount > 0)
        layer.settle()

        val relaunched = makeLayer(model = model)
        val second = relaunched.rebuild()

        assertTrue(second)
        assertEquals(4, model.runCount)
    }

    private class StopAfter(count: Int) {
        private val lock = Any()
        private var remaining = count

        fun shouldStop(): Boolean = synchronized(lock) {
            val stops = remaining <= 0
            remaining -= 1
            stops
        }
    }

    @Test
    fun testTheRebuildWaitsOutAHotDevice() = onMain {
        save(name = "flash kick", embedding = null, poseID = storedPose(0.2f), layer = null)
        val model = FakeModel()
        val layer = makeLayer(model = model, isTooHot = { true })

        val finished = layer.rebuild()

        assertFalse(finished)
        assertEquals(0, model.runCount)
        assertTrue(counts.scheduledCount > 0)
    }

    @Test
    fun testThermalStatesSeriousAndAboveAreTooHot() {
        assertEquals(LivePoseThermalPolicy.Response.normal, LivePoseThermalPolicy.response(ThermalState.fair))
        assertNotEquals(LivePoseThermalPolicy.Response.normal, LivePoseThermalPolicy.response(ThermalState.serious))
        assertNotEquals(LivePoseThermalPolicy.Response.normal, LivePoseThermalPolicy.response(ThermalState.critical))
    }

    /** One unreadable pose can't hold the layer off for good. */
    @Test
    fun testAPoseThatCantBeReadOrRunIsPassedOver() = onMain {
        val unreadable = storedPose(0.1f)
        library.poseStore.remove(unreadable)
        save(name = "flash kick", embedding = null, poseID = unreadable, layer = null)
        save(name = "flash kick", embedding = null, poseID = storedPose(0.3f), layer = null)
        for (index in 0 until 10) {
            save(name = "flash kick", embedding = null, poseID = storedPose((index + 7).toFloat() / 20), layer = null)
        }
        val model = FakeModel(failing = setOf(0.3f))
        val layer = makeLayer(model = model)

        val finished = layer.rebuild()

        assertTrue(finished)
        assertNotNull(layer.ranking)
        layer.settle()
        assertEquals(10, cacheStore.load()?.clips?.size)
    }

    /** A clip saved before pose was kept has nothing to rebuild from, so it is simply absent. */
    @Test
    fun testAClipWithNoPoseIsLeftOutOfTheRebuild() = onMain {
        save(name = "flash kick", embedding = null, poseID = null, layer = null)
        save(name = "flash kick", embedding = null, poseID = storedPose(0.2f), layer = null)
        val layer = makeLayer()
        layer.rebuild()
        layer.settle()
        assertEquals(1, cacheStore.load()?.clips?.size)
    }

    /** The system evicted the cache: the library still holds what it takes to make it again. */
    @Test
    fun testAnEvictedCacheIsRebuiltFromTheLibrary() = onMain {
        val poseID = storedPose(0.2f)
        val first = makeLayer()
        first.start()
        repeat(10) {
            save(name = "flash kick", embedding = embedding(central = listOf("cork")), poseID = poseID, layer = first)
        }
        first.refresh().join()
        first.settle()
        cacheStore.delete()

        val relaunched = makeLayer()
        relaunched.start()
        relaunched.settle()

        assertNull(relaunched.ranking)
        assertTrue(counts.scheduledCount > 0)
    }

    @Test
    fun testALibraryWithNoPoseHasNothingToRebuild() = onMain {
        val layer = makeLayer()
        layer.start()
        layer.settle()
        assertEquals(0, counts.scheduledCount)
        assertEquals(true, cacheStore.load()?.isRebuilt)
    }

    // The toggle

    @Test
    fun testTurningTheToggleOffDeletesTheCacheAndTheRanking() = onMain {
        val layer = makeLayer()
        layer.start()
        saveFlashKicks(10, layer)
        layer.refresh().join()
        layer.settle()
        assertNotNull(layer.ranking)

        settings.learnsFromClips = false
        waitWhile { layer.ranking != null }
        layer.settle()

        assertNull(layer.ranking)
        assertNull(cacheStore.load())
        assertFalse(cacheURL.exists())
        assertTrue(counts.cancelledCount > 0)
    }

    /** Off and straight back on can't bring back what off deleted. */
    @Test
    fun testTurningTheToggleOffAndStraightBackOnLeavesTheCacheDeleted() = onMain {
        val layer = makeLayer()
        layer.start()
        saveFlashKicks(10, layer)
        layer.refresh().join()
        layer.settle()

        settings.learnsFromClips = false
        settings.learnsFromClips = true
        waitWhile { cacheStore.load()?.clips?.isEmpty() != true }
        layer.settle()

        assertEquals(emptyMap<String, ClipEmbedding>(), cacheStore.load()?.clips)
        assertNull(layer.ranking)
    }

    @Test
    fun testWithTheToggleOffASaveKeepsNothing() = onMain {
        settings.learnsFromClips = false
        val layer = makeLayer()
        layer.start()
        saveFlashKicks(12, layer)
        layer.refresh().join()
        layer.settle()
        assertNull(layer.ranking)
        assertNull(cacheStore.load())
    }

    @Test
    fun testTurningTheToggleBackOnRebuildsFromTheLibrary() = onMain {
        val layer = makeLayer()
        layer.start()
        save(name = "flash kick", embedding = embedding(), poseID = storedPose(0.2f), layer = layer)
        layer.settle()
        settings.learnsFromClips = false
        waitWhile { counts.cancelledCount == 0 }
        val scheduledBefore = counts.scheduledCount

        settings.learnsFromClips = true
        waitWhile { counts.scheduledCount == scheduledBefore }

        assertTrue(counts.scheduledCount > scheduledBefore)
    }

    @Test
    fun testTheRebuildStopsWhenTheToggleGoesOff() = onMain {
        for (index in 0 until 3) {
            save(name = "flash kick", embedding = null, poseID = storedPose((index + 1).toFloat() / 10), layer = null)
        }
        val layer = makeLayer()
        settings.learnsFromClips = false
        repeat(20) { yield() }
        val finished = layer.rebuild()
        layer.settle()
        assertTrue("nothing to do while it's off", finished)
        assertNull(cacheStore.load())
    }

    /**
     * Off and back on mid-run starts the cache over, so the pose done before the flip runs again, and the rebuild
     * doesn't call itself finished with it missing.
     */
    @Test
    fun testTheToggleOffAndBackOnDuringARebuildRunsEveryPoseAgain() = onMain {
        for (index in 0 until 3) {
            save(name = "flash kick", embedding = null, poseID = storedPose((index + 1).toFloat() / 10), layer = null)
        }
        val model = FakeModel(heldRun = 2)
        val layer = makeLayer(model = model)
        val rebuild = async { layer.rebuild() }
        waitWhile(400) { model.runCount < 2 }
        assertEquals(2, model.runCount)

        settings.learnsFromClips = false
        waitWhile(400) { counts.cancelledCount == 0 }
        val scheduledBefore = counts.scheduledCount
        settings.learnsFromClips = true
        waitWhile(400) { counts.scheduledCount == scheduledBefore }
        assertTrue(counts.scheduledCount > scheduledBefore)
        model.releaseHeldRun()

        val finished = rebuild.await()
        layer.settle()

        assertTrue(finished)
        val cache = unwrap(cacheStore.load())
        assertTrue(cache.isRebuilt)
        assertEquals(3, cache.rebuiltPoseIDs.size)
        assertEquals(3, cache.clips.size)
        assertEquals(4, model.runCount)
    }

    // The keep layer

    /**
     * A run of [count] band segments, every other one kept: the kept ones score 0.45 along axis 0 and the trashed
     * ones 0.6 along axis 1, a user the central model misjudges both ways.
     */
    private fun pickyRun(count: Int, version: String = "v1"): WindowEmbeddings = KeepFixture.run(
        scores = (0 until count).map { if (it % 2 == 0) 0.45f else 0.6f },
        axes = (0 until count).map { if (it % 2 == 0) 0 else 1 },
        version = version,
    )

    /**
     * A save of `pickyRun(count)`'s source on [poseID]: a clip over each kept segment, and the rest trashed on Name
     * Clips.
     */
    private fun savePickySession(
        count: Int,
        poseID: String,
        version: String = "v1",
        layer: PersonalLayer?,
    ): LibrarySave {
        val source = UUID.randomUUID().uuidString
        val segments = 0 until count
        val saved = LibrarySave(
            sourceAssetID = source,
            sourceDuration = 100.0,
            clips = segments.filter { it % 2 == 0 }.map { index ->
                LibrarySave.Clip(
                    id = UUID.randomUUID(),
                    window = TrickWindow(startTime = (2 * index).toDouble(), endTime = (2 * index + 1).toDouble()),
                    exportAssetID = "export",
                    names = emptyList(),
                    isMe = true,
                    isAutoDetected = true,
                    proposal = null,
                    poseID = poseID,
                )
            },
            dismissedWindows = segments.filter { it % 2 != 0 }.map { index ->
                DismissedWindow(
                    sourceAssetID = source,
                    poseID = poseID,
                    startFrame = 20 * index,
                    endFrame = 20 * index + 10,
                )
            },
            runs = mapOf(poseID to pickyRun(count, version = version)),
        )
        library.record(saved, sourceRecordedAt = Instant.now())
        layer?.record(saved)
        return saved
    }

    /**
     * The layer turns on once the user's own outcomes beat the central model, and then keeps what they keep and hides
     * what they trash inside the band, without ever loading the model.
     */
    @Test
    fun testTheKeepLayerTurnsOnOnceTheUsersOutcomesBeatTheCentralModel() = onMain {
        val layer = makeLayer()
        layer.start()
        savePickySession(24, poseID = "pose-a", layer = layer)
        layer.refresh().join()

        val keepLayer = unwrap(layer.keepLayer)
        assertEquals("v1", keepLayer.modelVersion)
        assertEquals(true, keepLayer.keeps(0.45f, PersonalFixture.axis(0)))
        assertEquals(false, keepLayer.keeps(0.6f, PersonalFixture.axis(1)))
        assertEquals(0, counts.loadCount)
    }

    @Test
    fun testTooFewLabeledBandSegmentsLeaveTheKeepLayerOff() = onMain {
        val layer = makeLayer()
        layer.start()
        savePickySession(18, poseID = "pose-a", layer = layer)
        layer.refresh().join()
        assertNull(layer.keepLayer)
    }

    @Test
    fun testWithoutAModelThereIsNoKeepLayer() = onMain {
        val layer = makeLayer(model = null)
        layer.start()
        savePickySession(24, poseID = "pose-a", layer = layer)
        layer.refresh().join()
        assertNull(layer.keepLayer)
    }

    @Test
    fun testBandSegmentsFromAnotherVersionAreNotKept() = onMain {
        val layer = makeLayer()
        layer.start()
        savePickySession(24, poseID = "pose-a", version = "v0", layer = layer)
        layer.settle()
        assertEquals(emptyMap<String, List<BandSegment>>(), cacheStore.load()?.bandSegments)
        assertNull(layer.keepLayer)
    }

    /** A save's band segments join the cache under their pose, and leave it with the pose. */
    @Test
    fun testAPosesBandSegmentsLeaveTheCacheWithThePose() = onMain {
        val layer = makeLayer()
        layer.start()
        savePickySession(24, poseID = "pose-a", layer = layer)
        layer.settle()
        assertEquals(pickyRun(24).bandSegments, cacheStore.load()?.bandSegments?.get("pose-a"))

        for (clip in library.clips) {
            library.delete(clip.id)
        }
        layer.refresh().join()
        layer.settle()

        assertEquals(emptyMap<String, List<BandSegment>>(), cacheStore.load()?.bandSegments)
        assertEquals(emptyList<DismissedWindow>(), library.dismissedWindows)
        assertNull(layer.keepLayer)
    }

    /**
     * After a model update the rebuild works each stored pose's band segments out again under the new model, and the
     * layer's labels come from the library's clips and trashed proposals.
     */
    @Test
    fun testTheRebuildKeepsEachPosesBandSegments() = onMain {
        val poseID = storedPose(0.2f)
        savePickySession(24, poseID = poseID, layer = null)
        val layer = makeLayer(model = FakeModel(run = pickyRun(24)))

        val finished = layer.rebuild()
        layer.settle()

        assertTrue(finished)
        assertEquals(pickyRun(24).bandSegments, cacheStore.load()?.bandSegments?.get(poseID))
        assertNotNull(layer.keepLayer)
    }

    @Test
    fun testTurningTheToggleOffDeletesTheTrashedProposalsAndTheKeepLayer() = onMain {
        val layer = makeLayer()
        layer.start()
        savePickySession(24, poseID = "pose-a", layer = layer)
        layer.refresh().join()
        assertNotNull(layer.keepLayer)

        settings.learnsFromClips = false
        waitWhile { layer.keepLayer != null }
        layer.settle()

        assertNull(layer.keepLayer)
        assertEquals(emptyList<DismissedWindow>(), library.dismissedWindows)
        val reloaded = ClipLibrary(fileURL = libraryURL, vocabulary = { PersonalFixture.vocabulary }, announce = {})
        assertEquals(emptyList<DismissedWindow>(), reloaded.dismissedWindows)
        assertEquals("the clips themselves stay", 12, reloaded.clips.size)
    }

    /** Analysis asks the layer for its keep layer as it starts, and nothing about that loads the model. */
    @Test
    fun testAnalysisReadsTheKeepLayerWithoutLoadingTheModel() = onMain {
        val layer = makeLayer()
        layer.start()
        savePickySession(24, poseID = "pose-a", layer = layer)
        layer.refresh().join()
        val pipeline = ProcessingPipeline(
            loadTrickModel = { null },
            loadKeepLayer = { withContext(Dispatchers.Main) { layer.keepLayer } },
        )

        val read = pipeline.loadKeepLayer()

        assertEquals(layer.keepLayer, read)
        assertEquals(0, counts.loadCount)
    }

    // The real model

    /**
     * The rebuild reads a stored pose the way analysis read the frames, so a clip comes out with the embedding the
     * save gave it.
     */
    @Test
    fun testRebuiltEmbeddingsMatchTheOnesAnalysisGave() = onMain {
        // The model unpacks its package under the app's temporary directory.
        AppDirectories.useRootForTests(directory.resolve("app"))
        val resources = unwrap(PersonalLayerTests::class.java.classLoader)
        val artifact = File(unwrap(resources.getResource("TrickDetectorSmoke.mlpackage.zip")).toURI())
        val model = TrickModel.load(artifact, version = "trick-v0.0-smoke")
        val reference = unwrap(resources.getResource("TrickModelReference.json")).readText()
        val samples = TurnipJson.decodeFromString(ReferencePose.serializer(), reference)
        val slots = samples.pose.map { if (it[51] == 1f) null else it.subList(0, 51) }
        val pose = ContributionPose(sampleRate = 10f, slots = slots)
        val window = TrickWindow(startTime = 1.0, endTime = 3.0)

        val direct = unwrap(model.windowEmbeddings(pose)?.clipEmbedding(window))
        val poseID = unwrap(library.poseStore.store(pose))
        val saved = LibrarySave(
            sourceAssetID = "source",
            sourceDuration = 6.4,
            clips = listOf(
                LibrarySave.Clip(
                    id = UUID.randomUUID(),
                    window = window,
                    exportAssetID = "export",
                    names = listOf(PersonalFixture.typed("cork")),
                    isMe = true,
                    isAutoDetected = true,
                    proposal = null,
                    poseID = poseID,
                ),
            ),
        )
        library.record(saved, sourceRecordedAt = null)
        val layer = makeLayer(model = model.asPoseEmbedder())
        layer.rebuild()
        layer.settle()

        val rebuilt = unwrap(cacheStore.load()?.clips?.get(saved.clips[0].id.uuidString))
        assertEquals("trick-v0.0-smoke", rebuilt.modelVersion)
        assertEquals(direct, rebuilt)
        assertEquals(1f, rebuilt.vector.dot(rebuilt.vector), 1e-4f)
        assertFalse(rebuilt.centralNames.isEmpty())
    }

    @Serializable
    private data class ReferencePose(val pose: List<List<Float>>)
}

/** The cache's file: derived data, so anything but a good read of the current schema reads as absent. */
class PersonalCacheStoreTests {
    private lateinit var directory: File
    private lateinit var url: File
    private val store: PersonalCacheStore get() = PersonalCacheStore(url)

    @Before
    fun setUp() {
        directory = Files.createTempDirectory("turnip-cache-test-${UUID.randomUUID().uuidString}").toFile()
        url = directory.resolve("cache.json")
    }

    @After
    fun tearDown() {
        directory.deleteRecursively()
        AppDirectories.useRootForTests(null)
    }

    @Test
    fun testACacheRoundTrips() {
        var cache = PersonalCache(modelVersion = "v1")
        val embedding = ClipEmbedding(modelVersion = "v1", vector = listOf(0.6f, 0.8f), centralNames = listOf("cork"))
        cache = cache.copy(clips = cache.clips + ("id" to embedding))
        val segment = BandSegment(startFrame = 20, endFrame = 30, score = 0.55f, vector = listOf(0.6f, 0.8f))
        cache = cache.copy(bandSegments = cache.bandSegments + ("pose" to listOf(segment)))
        cache = cache.copy(rebuiltPoseIDs = setOf("pose"))
        cache = cache.copy(isRebuilt = true)
        store.save(cache)
        assertEquals(cache, store.load())
    }

    @Test
    fun testNoFileReadsAsAbsent() {
        assertNull(store.load())
    }

    @Test
    fun testAnUnreadableFileReadsAsAbsent() {
        store.save(PersonalCache(modelVersion = "v1"))
        url.writeText("not json")
        assertNull(store.load())
    }

    /**
     * A cache written before it held band segments reads as absent, so the rebuild works them out for every stored
     * pose.
     */
    @Test
    fun testACacheFromBeforeBandSegmentsReadsAsAbsent() {
        store.save(PersonalCache(modelVersion = "v1").copy(schemaVersion = 1))
        assertNull(store.load())
    }

    @Test
    fun testAnotherSchemaReadsAsAbsent() {
        store.save(PersonalCache(modelVersion = "v1").copy(schemaVersion = PersonalCache.currentSchemaVersion + 1))
        assertNull(store.load())
    }

    @Test
    fun testDeletingRemovesTheFile() {
        store.save(PersonalCache(modelVersion = "v1"))
        store.delete()
        assertFalse(url.exists())
    }

    /** It lives in the app's caches, which the system may evict and backups leave out. */
    @Test
    fun testTheCacheLivesInCaches() {
        AppDirectories.useRootForTests(directory.resolve("app"))
        val url = unwrap(PersonalCacheStore.defaultFileURL)
        assertTrue(url.path, url.path.startsWith(AppDirectories.caches.path + File.separator))
    }
}

/** What Name Clips hands the layer: each clip's embedding from its own person's run, at save and while it is named. */
@OptIn(ExperimentalCoroutinesApi::class)
class NameClipsPersonalizationTests {
    private lateinit var main: ExecutorCoroutineDispatcher

    private val descriptor = TrickModelDescriptor(
        classes = listOf("background", "cork"),
        windowFrames = 10,
        windowStride = 5,
    )

    @Before
    fun setUp() {
        main = Executors.newSingleThreadExecutor { Thread(it, "NameClipsPersonalizationTests.main") }
            .asCoroutineDispatcher()
        Dispatchers.setMain(main)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
        main.close()
    }

    /** A test body on the main thread. */
    private fun onMain(body: suspend CoroutineScope.() -> Unit): TestResult = runTest {
        withContext(Dispatchers.Main, body)
    }

    private fun windows(personID: Int?, axis: Int): WindowEmbeddings = WindowEmbeddings(
        personID = personID,
        modelVersion = "v1",
        descriptor = descriptor,
        rows = (0 until 40).map { PersonalFixture.axis(axis) },
        probabilities = (0 until 40).map { listOf(0f, 1f) },
    )

    private fun item(
        start: Double,
        end: Double? = null,
        personID: Int? = null,
        proposal: ModelProposal? = null,
    ): ClipListItem = ClipListItem(
        window = TrickWindow(startTime = start, endTime = end ?: (start + 2)),
        cropRect = NormalizedRect(minX = 0f, maxX = 1f, minY = 0f, maxY = 1f),
        personID = personID,
        proposal = proposal,
    )

    private val asset: URI = File("/dev/null").toURI()

    private fun model(
        items: List<ClipListItem>,
        embeddings: List<WindowEmbeddings>,
        recordSaved: RecordSavedClips = { emptyList() },
        rankNames: RankClipNames = { _, _, used, _ -> PersonalSuggestions(used = used) },
    ): ClipListViewModel = ClipListViewModel(
        items = items,
        people = emptyList(),
        windowEmbeddings = embeddings,
        asset = asset,
        assetIdentifier = "source",
        duration = 30.0,
        exportClip = { _, _, directory, _ -> directory.resolve("clip.mp4") },
        saveToPhotos = { _, _ -> "asset" },
        recordSaved = recordSaved,
        storePose = { _, _ -> null },
        rankNames = rankNames,
        makeDirectory = {
            val temporary = File(checkNotNull(System.getProperty("java.io.tmpdir")))
            temporary.resolve("turnip-test-${UUID.randomUUID().uuidString}")
        },
        settingsProvider = { TurnipSettings() },
        announce = {},
        announceAfterScreenChange = {},
    )

    @Test
    fun testFollowingOnePersonAClipReadsTheOneRun() = onMain {
        val viewModel = model(listOf(item(1.0)), embeddings = listOf(windows(personID = null, axis = 2)))
        val embedding = viewModel.embedding(viewModel.clipsToName[0])
        assertEquals(PersonalFixture.axis(2), embedding?.vector)
    }

    @Test
    fun testFollowingEveryoneAClipReadsItsOwnPersonsRun() = onMain {
        val viewModel = model(
            listOf(item(1.0, personID = 3), item(4.0, personID = 0)),
            embeddings = listOf(windows(personID = 0, axis = 1), windows(personID = 3, axis = 5)),
        )
        assertEquals(PersonalFixture.axis(5), viewModel.embedding(viewModel.clipsToName[0])?.vector)
        assertEquals(PersonalFixture.axis(1), viewModel.embedding(viewModel.clipsToName[1])?.vector)
    }

    @Test
    fun testFollowingEveryoneAClipAddedByHandHasNoEmbedding() = onMain {
        val viewModel = model(listOf(item(1.0)), embeddings = listOf(windows(personID = 0, axis = 1)))
        assertNull(viewModel.embedding(viewModel.clipsToName[0]))
    }

    @Test
    fun testTheHeuristicLeavesNoEmbedding() = onMain {
        val viewModel = model(listOf(item(1.0)), embeddings = emptyList())
        assertNull(viewModel.embedding(viewModel.clipsToName[0]))
    }

    /** A trim moves the clip's window, and so which rows it reads. */
    @Test
    fun testAClipsEmbeddingFollowsItsWindowAsItStands() = onMain {
        val rows = (0 until 40).map { PersonalFixture.axis(if (it < 10) 1 else 3) }
        val embeddings = WindowEmbeddings(
            personID = null,
            modelVersion = "v1",
            descriptor = descriptor,
            rows = rows,
            probabilities = rows.map { listOf(0f, 1f) },
        )
        val viewModel = model(listOf(item(0.0, end = 1.0), item(10.0, end = 12.0)), embeddings = listOf(embeddings))
        assertEquals(PersonalFixture.axis(1), viewModel.embedding(viewModel.clipsToName[0])?.vector)
        assertEquals(PersonalFixture.axis(3), viewModel.embedding(viewModel.clipsToName[1])?.vector)
    }

    @Test
    fun testASaveCarriesEachClipsEmbedding() = onMain {
        val saves = mutableListOf<LibrarySave>()
        val viewModel = model(
            listOf(item(1.0)),
            embeddings = listOf(windows(personID = null, axis = 2)),
            recordSaved = {
                saves.add(it)
                emptyList()
            },
        )

        viewModel.save()

        assertEquals(PersonalFixture.axis(2), saves.lastOrNull()?.clips?.firstOrNull()?.embedding?.vector)
        assertEquals("v1", saves.lastOrNull()?.clips?.firstOrNull()?.embedding?.modelVersion)
    }

    @Test
    fun testRankingSeesTheClipsEmbeddingProposalAndNames() = onMain {
        val proposal = ModelProposal(modelVersion = "v1", suggestedNames = emptyList(), suggestionsWithheld = true)
        var seenEmbedding: ClipEmbedding? = null
        var seenProposal: ModelProposal? = null
        var seenUsed: List<String> = emptyList()
        var seenGiven: List<ClipName> = emptyList()
        val viewModel = model(
            listOf(item(1.0, proposal = proposal)),
            embeddings = listOf(windows(personID = null, axis = 2)),
            rankNames = { embedding, proposal, used, given ->
                seenEmbedding = embedding
                seenProposal = proposal
                seenUsed = used
                seenGiven = given
                PersonalSuggestions(used = used, nearest = listOf("flash kick"))
            },
        )
        val id = viewModel.clipsToName[0].id
        viewModel.addName("cork", LabelOrigin.typed, id)

        val suggestions = viewModel.suggestions(viewModel.clipsToName[0])

        assertEquals(listOf("flash kick"), suggestions.nearest)
        assertEquals(PersonalFixture.axis(2), seenEmbedding?.vector)
        assertEquals(proposal, seenProposal)
        assertEquals(listOf("cork"), seenUsed)
        assertEquals(listOf("cork"), seenGiven.map { it.name })
    }

    /** The user's recent names ride along after whatever ranking gives. */
    @Test
    fun testTheViewModelAddsTheUsersRecentNames() = onMain {
        val viewModel = ClipListViewModel(
            items = listOf(item(1.0)),
            windowEmbeddings = emptyList(),
            asset = asset,
            assetIdentifier = "source",
            duration = 30.0,
            rankNames = { _, _, used, _ -> PersonalSuggestions(used = used, nearest = listOf("flash kick")) },
            recentNames = { listOf("raiz", "cork") },
        )
        val suggestions = viewModel.suggestions(viewModel.clipsToName[0])
        assertEquals(
            PersonalSuggestions(used = emptyList(), nearest = listOf("flash kick"), recent = listOf("raiz", "cork")),
            suggestions,
        )
    }

    /** A pre-fill is the central model's alone: ranking runs after it, and adds no chip. */
    @Test
    fun testRankingNeverPreFillsAName() = onMain {
        val viewModel = model(
            listOf(item(1.0)),
            embeddings = listOf(windows(personID = null, axis = 2)),
            rankNames = { _, _, used, _ -> PersonalSuggestions(used = used, nearest = listOf("flash kick")) },
        )
        viewModel.suggestions(viewModel.clipsToName[0])
        assertEquals(emptyList<ClipName>(), viewModel.clipsToName[0].names)
    }
}
