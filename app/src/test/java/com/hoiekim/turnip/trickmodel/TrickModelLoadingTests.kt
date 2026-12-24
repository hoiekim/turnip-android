package com.hoiekim.turnip.trickmodel

import com.hoiekim.turnip.contribution.*
import com.hoiekim.turnip.foundation.*
import com.hoiekim.turnip.modelupdates.*
import com.hoiekim.turnip.personalization.*
import com.hoiekim.turnip.pose.*
import com.hoiekim.turnip.processing.*
import com.hoiekim.turnip.settings.*
import com.hoiekim.turnip.trickdetection.*
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.zip.CRC32
import kotlin.math.abs

/**
 * The trick model end to end, against the baseline turnip-ml exports: the smoke model in the test resources, and its
 * outputs over two smoke samples as numpy computes them in training (`app/src/test/make_trick_model_reference.py` says
 * how both were made). On Android the model runs on [MLProgram], so these run on the JVM.
 *
 * The proposal tests go through the processing pipeline, the pose types and the personal keep layer.
 */
class TrickModelLoadingTests {
    @Serializable
    private data class Reference(
        val classes: List<String>,
        @SerialName("window_frames") val windowFrames: Int,
        @SerialName("window_stride") val windowStride: Int,
        val pose: List<List<Float>>,
        @SerialName("window_probs") val windowProbs: List<List<Float>>,
        @SerialName("window_embeddings") val windowEmbeddings: List<List<Float>>,
        val segments: List<ReferenceSegment>,
    )

    @Serializable
    private data class ReferenceSegment(
        @SerialName("start_frame") val startFrame: Int,
        @SerialName("end_frame") val endFrame: Int,
        val name: String,
    )

    private class RefusedArchive(val label: String, val archive: ByteArray, val failure: StoredZipArchive.Failure)

    private lateinit var scratch: File
    private lateinit var appRoot: File

    @Before
    fun setUp() {
        scratch = Files.createTempDirectory("TrickModelLoadingTests-").toFile()
        // The model unpacks into the app's temporary directory, as it does into the iOS tmp.
        appRoot = Files.createTempDirectory("TrickModelLoadingTests-app-").toFile()
        AppDirectories.useRootForTests(appRoot)
    }

    @After
    fun tearDown() {
        AppDirectories.useRootForTests(null)
        scratch.deleteRecursively()
        appRoot.deleteRecursively()
    }

    private fun fixture(name: String): File {
        val url = javaClass.classLoader?.getResource(name) ?: error("missing fixture $name")
        return File(url.toURI())
    }

    private fun reference(): Reference =
        Json { ignoreUnknownKeys = true }.decodeFromString(fixture("TrickModelReference.json").readText())

    private suspend fun smokeModel(): TrickModel =
        TrickModel.load(fixture("TrickDetectorSmoke.mlpackage.zip"), "trick-v0.0-smoke")

    /** The reference pose as canonical slots: a row with the gap indicator set is a gap. */
    private fun slots(reference: Reference): List<List<Float>?> =
        reference.pose.map { if (it[51] == 1f) null else it.subList(0, 51) }

    private val renderedPixelSize = CGSize(1920.0, 1080.0)

    // MARK: - Unpacking

    @Test
    fun theExportsZipUnpacksIntoTheMLPackage() {
        StoredZipArchive.extract(fixture("TrickDetectorSmoke.mlpackage.zip").readBytes(), scratch)
        val pkg = File(scratch, "TrickDetector.mlpackage")
        val files = listOf(
            "Manifest.json", "Data/com.apple.CoreML/model.mlmodel", "Data/com.apple.CoreML/weights/weight.bin",
        )
        for (path in files) {
            assertTrue(path, File(pkg, path).exists())
        }
    }

    @Test
    fun anArchiveThatCouldEscapeOrHidesItsBytesIsRefused() {
        val cases = listOf(
            RefusedArchive(
                "climbs out", archive(name = "a/../../evil"), StoredZipArchive.Failure.UnsafePath("a/../../evil"),
            ),
            RefusedArchive("absolute", archive(name = "/tmp/evil"), StoredZipArchive.Failure.UnsafePath("/tmp/evil")),
            RefusedArchive("backslash", archive(name = "a\\b"), StoredZipArchive.Failure.UnsafePath("a\\b")),
            RefusedArchive(
                "compressed", archive(name = "a/b", method = 8), StoredZipArchive.Failure.UnsupportedEntry("a/b"),
            ),
            RefusedArchive(
                "encrypted", archive(name = "a/b", flags = 1), StoredZipArchive.Failure.UnsupportedEntry("a/b"),
            ),
            RefusedArchive(
                "bad checksum", archive(name = "a/b", crcOffset = 1),
                StoredZipArchive.Failure.ChecksumMismatch("a/b"),
            ),
            RefusedArchive(
                "truncated", byteArrayOf(0x50, 0x4b, 0x05), StoredZipArchive.Failure.Malformed,
            ),
        )
        for (refused in cases) {
            try {
                StoredZipArchive.extract(refused.archive, scratch)
                fail("${refused.label}: expected ${refused.failure}")
            } catch (e: StoredZipArchive.Failure) {
                assertEquals(refused.label, refused.failure, e)
            }
        }
        assertEquals(emptyList<String>(), scratch.list()!!.toList())
    }

    @Test
    fun aWellFormedArchiveWritesItsFile() {
        StoredZipArchive.extract(archive(name = "a/b/c.txt", contents = "hello".toByteArray()), scratch)
        assertEquals("hello", File(scratch, "a/b/c.txt").readText())
    }

    // MARK: - The model

    /**
     * The model describes itself: classes and window grid from the export's metadata, and the embedding output when it
     * has one.
     */
    @Test
    fun theModelReadsItsDescriptorFromItsMetadata() = runTest {
        val model = smokeModel()
        val reference = reference()
        assertEquals("trick-v0.0-smoke", model.version)
        assertEquals(reference.classes, model.descriptor.classes)
        assertEquals(reference.windowFrames, model.descriptor.windowFrames)
        assertEquals(reference.windowStride, model.descriptor.windowStride)
        assertTrue(model.hasEmbeddings)
    }

    /**
     * On device the model computes what training computed: probabilities within fp16's reach of numpy's, embeddings
     * within what fp16 features divided by a small standard deviation keep, and the same segments. The tolerances are
     * the iOS ones, set for Core ML's fp16 run, which the interpreter's fp16 rounding tracks.
     */
    @Test
    fun theModelReproducesTrainingsOutputs() = runTest {
        val model = smokeModel()
        val reference = reference()
        val input = TrickModelInput(canonicalSlots = slots(reference))
        assertEquals(reference.pose.flatten(), input.values)

        val output = model.run(input)
        assertNotNull(output)
        output!!
        val segments = output.segments.map {
            ReferenceSegment(startFrame = it.startFrame, endFrame = it.endFrame, name = it.trickNames.joinToString("+"))
        }
        assertEquals(reference.segments.map { it.startFrame }, segments.map { it.startFrame })
        assertEquals(reference.segments.map { it.endFrame }, segments.map { it.endFrame })
        assertEquals(reference.segments.map { it.name }, segments.map { it.name })

        val embeddings = output.embeddings
        assertNotNull(embeddings)
        assertEquals(reference.windowEmbeddings.size, embeddings!!.size)
        for ((row, expected) in embeddings.zip(reference.windowEmbeddings)) {
            assertEquals(expected.size, row.size)
            for ((value, wanted) in row.zip(expected)) {
                assertEquals(wanted, value, 0.15f)
            }
        }
        val expectedScores = reference.segments.map { segment ->
            val windows = (segment.startFrame / reference.windowStride)..
                ((segment.endFrame - reference.windowFrames) / reference.windowStride)
            val winner = reference.classes.indexOf(segment.name).coerceAtLeast(0)
            windows.map { reference.windowProbs[it][winner] }.fold(0f) { a, b -> a + b } / windows.count().toFloat()
        }
        assertEquals(expectedScores.size, output.segments.size)
        for ((score, expected) in output.segments.map { it.score }.zip(expectedScores)) {
            assertEquals(expected, score, 2e-3f)
        }
    }

    @Test
    fun aSequenceShorterThanAWindowHasNothingToClassify() = runTest {
        val model = smokeModel()
        val short = TrickModelInput(canonicalSlots = List(model.descriptor.windowFrames - 1) { null })
        assertNull(model.run(short))
    }

    // MARK: - Loader

    private fun store(data: ByteArray?, version: String = "trick-v0.0-smoke"): ModelUpdateStore {
        val store = ModelUpdateStore(File(scratch, "ModelUpdates"))
        if (data != null) stage(data, version, store)
        return store
    }

    private fun stage(data: ByteArray, version: String, store: ModelUpdateStore) {
        val manifest = ModelUpdateManifest(FarmManifestFixture.json(version = version, artifact = data))
        store.stage(data, manifest)
    }

    /** The staged artifact loads once, and becomes the store's active model; every later call gets that same model. */
    @Test
    fun theLoaderLoadsTheStagedModelOnce() = runTest {
        val artifact = fixture("TrickDetectorSmoke.mlpackage.zip").readBytes()
        val store = store(artifact)
        val loader = TrickModelLoader(store)
        val first = loader.model()
        val second = loader.model()
        assertEquals("trick-v0.0-smoke", first?.version)
        assertSame(first, second)
        assertEquals(ModelVersion("trick-v0.0-smoke"), store.activeModel()?.version)
        assertNull(store.pendingModel())
    }

    /**
     * Nothing staged, or a staged artifact that doesn't load, leaves analysis to the heuristic, and the artifact that
     * didn't load is deleted.
     */
    @Test
    fun theLoaderHasNoModelWhenNothingLoads() = runTest {
        val nothing = TrickModelLoader(store(null)).model()
        assertNull(nothing)
        val brokenStore = store("not a zip".toByteArray())
        val broken = TrickModelLoader(brokenStore).model()
        assertNull(broken)
        assertNull(brokenStore.pendingModel())
        assertNull(brokenStore.activeModel())
        val noStore = TrickModelLoader(null).model()
        assertNull(noStore)
    }

    /** A newer model that loads takes over from the active one, which the store then lets go. */
    @Test
    fun aStagedModelThatLoadsReplacesTheActiveOne() = runTest {
        val artifact = fixture("TrickDetectorSmoke.mlpackage.zip").readBytes()
        val store = store(artifact, version = "trick-v0.0-smoke")
        TrickModelLoader(store).model()
        val previous = store.activeModel()
        assertNotNull(previous)
        stage(artifact, "trick-v0.1-smoke", store)

        val model = TrickModelLoader(store).model()
        assertEquals("trick-v0.1-smoke", model?.version)
        assertEquals(ModelVersion("trick-v0.1-smoke"), store.activeModel()?.version)
        assertNull(store.pendingModel())
        assertFalse(previous!!.artifactURL.exists())
    }

    /**
     * A newer model that doesn't load is deleted, and the active model, kept for this, loads instead
     * (`MODEL_CONTRACT.md` §4).
     */
    @Test
    fun aStagedModelThatDoesntLoadFallsBackToTheActiveOne() = runTest {
        val artifact = fixture("TrickDetectorSmoke.mlpackage.zip").readBytes()
        val store = store(artifact, version = "trick-v0.0-smoke")
        TrickModelLoader(store).model()
        stage("not a zip".toByteArray(), "trick-v0.1-broken", store)
        val broken = store.pendingModel()
        assertNotNull(broken)

        val model = TrickModelLoader(store).model()
        assertEquals("trick-v0.0-smoke", model?.version)
        assertEquals(ModelVersion("trick-v0.0-smoke"), store.activeModel()?.version)
        assertNull(store.pendingModel())
        assertFalse(broken!!.artifactURL.exists())
    }

    /**
     * A pending staged model whose manifest does not admit the active pose engine is skipped without being discarded,
     * so switching pose engines preserves it.
     */
    @Test
    fun anIncompatiblePendingModelIsSkippedWithoutBeingDiscarded() = runTest {
        val artifact = fixture("TrickDetectorSmoke.mlpackage.zip").readBytes()
        val store = ModelUpdateStore(File(scratch, "ModelUpdates"))
        val manifest = ModelUpdateManifest(
            """
            {
              "version": "trick-v0.1-movenet",
              "url": "https://example.test/model.zip",
              "sha256": "${FarmManifestFixture.sha256Hex(artifact)}",
              "input_desc": { "pose_engine": ["${MoveNetMultiPoseModel.engineIdentifier}"] }
            }
            """.trimIndent().encodeToByteArray(),
        )
        store.stage(artifact, manifest)
        val pending = store.pendingModel()
        assertNotNull(pending)

        assertNull(TrickModelLoader(store, poseEngine = RTMPoseModel.engineIdentifier).model())
        assertEquals(ModelVersion("trick-v0.1-movenet"), store.pendingModel()?.version)
        assertTrue(pending!!.artifactURL.exists())

        val loaded = TrickModelLoader(store, poseEngine = MoveNetMultiPoseModel.engineIdentifier).model()
        assertEquals("trick-v0.1-movenet", loaded?.version)
        assertEquals(ModelVersion("trick-v0.1-movenet"), store.activeModel()?.version)
        assertNull(store.pendingModel())
    }

    /** An active staged model whose manifest does not admit the active pose engine is skipped rather than loaded. */
    @Test
    fun anIncompatibleActiveModelIsSkipped() = runTest {
        val artifact = fixture("TrickDetectorSmoke.mlpackage.zip").readBytes()
        val store = ModelUpdateStore(File(scratch, "ModelUpdates"))
        val manifest = ModelUpdateManifest(
            """
            {
              "version": "trick-v0.1-movenet",
              "url": "https://example.test/model.zip",
              "sha256": "${FarmManifestFixture.sha256Hex(artifact)}",
              "input_desc": { "pose_engine": ["${MoveNetMultiPoseModel.engineIdentifier}"] }
            }
            """.trimIndent().encodeToByteArray(),
        )
        store.stage(artifact, manifest)
        assertNotNull(TrickModelLoader(store, poseEngine = MoveNetMultiPoseModel.engineIdentifier).model())
        assertEquals(ModelVersion("trick-v0.1-movenet"), store.activeModel()?.version)

        assertNull(TrickModelLoader(store, poseEngine = RTMPoseModel.engineIdentifier).model())
        assertEquals(ModelVersion("trick-v0.1-movenet"), store.activeModel()?.version)
    }

    // MARK: - Proposals

    private fun frames(reference: Reference): List<MultiPoseFrame> = reference.pose.mapIndexed { index, row ->
        val keypoints = PoseKeypoint.names.mapIndexed { joint, name ->
            PoseKeypoint(name = name, y = row[joint * 3 + 1], x = row[joint * 3], confidence = row[joint * 3 + 2])
        }
        val person = DetectedPerson(
            score = 0.9f, box = NormalizedRect(minX = 0f, maxX = 1f, minY = 0f, maxY = 1f), keypoints = keypoints,
        )
        MultiPoseFrame(frameIndex = index, timestamp = index / 10.0, people = listOf(person))
    }

    private fun windows(reference: Reference): List<TrickWindow> = reference.segments.map {
        TrickWindow(startTime = it.startFrame / 10.0, endTime = it.endFrame / 10.0)
    }

    /**
     * With a model, its segments reach the clip list as clips, with their names and how they were proposed, and the
     * run's embeddings travel with the detection.
     */
    @Test
    fun theModelsProposalsBecomeTheClips() = runTest {
        val model = smokeModel()
        val reference = reference()
        val pipeline = ProcessingPipeline(proposalRules = TrickProposalRules(blindSampleRate = 0.0))

        val detection = pipeline.detect(
            frames(reference), PersonMode.one, renderedPixelSize, 6.4,
            TrickProposer(model = model, keepLayer = null),
        )

        assertEquals(windows(reference), detection.clips.map { it.window })
        assertEquals(
            reference.segments.map {
                ModelProposal(
                    modelVersion = "trick-v0.0-smoke", suggestedNames = listOf(it.name),
                    suggestionsWithheld = false,
                )
            },
            detection.clips.map { it.proposal },
        )
        assertEquals(1, detection.windowEmbeddings.size)
        assertNull(detection.windowEmbeddings.firstOrNull()?.personID)
        assertEquals(reference.windowEmbeddings.size, detection.windowEmbeddings.firstOrNull()?.rows?.size)
        assertEquals("trick-v0.0-smoke", detection.windowEmbeddings.firstOrNull()?.modelVersion)
    }

    /**
     * Following everyone, the model runs over each person's own pose: the athlete's clips are the ones it finds in the
     * athlete's pose alone, every clip belongs to someone kept, and each kept person has their own embeddings.
     */
    @Test
    fun followingEveryoneTheModelRunsOverEachPersonsPose() = runTest {
        val model = smokeModel()
        val reference = reference()
        val bystanderKeypoints = PoseKeypoint.names.mapIndexed { joint, name ->
            PoseKeypoint(name = name, y = 0.3f + joint.toFloat() * 0.03f, x = 0.9f, confidence = 0.9f)
        }
        val bystander = DetectedPerson(
            score = 0.95f, box = NormalizedRect(minX = 0.85f, maxX = 0.95f, minY = 0.3f, maxY = 0.9f),
            keypoints = bystanderKeypoints,
        )
        val frames = frames(reference).map { frame ->
            val athlete = DetectedPerson(
                score = 0.9f, box = NormalizedRect(minX = 0.2f, maxX = 0.7f, minY = 0f, maxY = 1f),
                keypoints = frame.primary.keypoints,
            )
            MultiPoseFrame(
                frameIndex = frame.frameIndex, timestamp = frame.timestamp, people = listOf(athlete, bystander),
            )
        }
        val pipeline = ProcessingPipeline(proposalRules = TrickProposalRules(blindSampleRate = 0.0))

        val detection = pipeline.detect(
            frames, PersonMode.everyone, renderedPixelSize, 6.4, TrickProposer(model = model, keepLayer = null),
        )

        val athlete = detection.people.firstOrNull { track ->
            track.frames.any { frame -> frame.keypoints.any { abs(it.x - 0.9f) > 0.01f } }
        }
        assertNotNull(athlete)
        assertEquals(windows(reference), detection.clips.filter { it.personID == athlete!!.id }.map { it.window })
        val kept = detection.people.map { it.id }.toSet()
        assertTrue(detection.clips.all { clip -> clip.personID?.let { it in kept } == true })
        assertEquals(detection.people.map { it.id }, detection.windowEmbeddings.map { it.personID })
    }

    @Test
    fun blindClipsKeepTheirWindowsWithoutNames() = runTest {
        val model = smokeModel()
        val reference = reference()
        val pipeline = ProcessingPipeline(proposalRules = TrickProposalRules(blindSampleRate = 1.0))

        val detection = pipeline.detect(
            frames(reference), PersonMode.one, renderedPixelSize, null,
            TrickProposer(model = model, keepLayer = null),
        )

        assertEquals(reference.segments.size, detection.clips.size)
        assertTrue(detection.clips.all { it.proposal?.suggestionsWithheld == true })
        assertTrue(detection.clips.all { it.proposal?.prefilledNames == emptyList<ClipName>() })
    }

    /**
     * The reference with every keypoint moved only 18% of the way from where the first frame has it: a pose the smoke
     * model is unsure of, which it reads as a sure corkscrew and a gainer scoring about 0.58, inside the keep layer's
     * band.
     */
    private fun borderlineFrames(reference: Reference): List<MultiPoseFrame> {
        val base = frames(reference)
        val still = base[0].primary.keypoints
        return base.map { frame ->
            val keypoints = frame.primary.keypoints.zip(still).map { (moving, rest) ->
                PoseKeypoint(
                    name = moving.name,
                    y = rest.y + 0.18f * (moving.y - rest.y),
                    x = rest.x + 0.18f * (moving.x - rest.x),
                    confidence = moving.confidence,
                )
            }
            val person = DetectedPerson(
                score = 0.9f, box = NormalizedRect(minX = 0f, maxX = 1f, minY = 0f, maxY = 1f), keypoints = keypoints,
            )
            MultiPoseFrame(frameIndex = frame.frameIndex, timestamp = frame.timestamp, people = listOf(person))
        }
    }

    /**
     * Detection hands the keep layer the model's band, following one person and following everyone: a layer that hides
     * the band drops the borderline gainer the central rule proposes and keeps the sure corkscrew, and a layer fit
     * under another version changes nothing.
     */
    @Test
    fun detectionHandsTheKeepLayerTheBand() = runTest {
        val model = smokeModel()
        val reference = reference()
        val frames = borderlineFrames(reference)
        val input = TrickModelInput.frames(frames.map { it.primary }, duration = 6.4)
        assertNotNull(input)
        val output = model.run(input!!)
        assertNotNull(output)
        val borderline = output!!.segments.firstOrNull { it.trickNames == listOf("gainer") }
        assertNotNull(borderline)
        assertTrue("${borderline!!.score}", borderline.score in TrickProposalRules.personalBand)
        assertTrue(borderline.score >= 0.5f)
        val width = output.embeddings?.firstOrNull()?.size
        assertNotNull(width)
        val hidesTheBand = KeepLayerParameters(scale = 1.0, offset = -10.0, weights = List(width!!) { 0.0 })
        val pipeline = ProcessingPipeline(proposalRules = TrickProposalRules(blindSampleRate = 0.0))

        for (mode in listOf(PersonMode.one, PersonMode.everyone)) {
            fun proposed(layer: PersonalKeepLayer?): List<IntRange?> = pipeline.detect(
                frames, mode, renderedPixelSize, 6.4, TrickProposer(model = model, keepLayer = layer),
            ).clips.map { it.proposedFrames }
            assertEquals("$mode", listOf(36..<48, 48..<56), proposed(null))
            assertEquals(
                "$mode", listOf(36..<48),
                proposed(PersonalKeepLayer(modelVersion = model.version, parameters = hidesTheBand)),
            )
            assertEquals(
                "$mode", listOf(36..<48, 48..<56),
                proposed(PersonalKeepLayer(modelVersion = "trick-v9.9", parameters = hidesTheBand)),
            )
        }
    }

    /** Without a model the heuristic proposes, and its clips carry no model provenance. */
    @Test
    fun withoutAModelTheHeuristicProposes() {
        val reference = reference()
        val detection = ProcessingPipeline().detect(frames(reference), PersonMode.one, renderedPixelSize)
        assertTrue(detection.clips.all { it.proposal == null })
        assertEquals(emptyList<WindowEmbeddings>(), detection.windowEmbeddings)
    }

    /**
     * One stored entry, its local header then its central-directory header, with whatever `method`, `flags` and
     * checksum error a case needs.
     */
    private fun archive(
        name: String,
        contents: ByteArray = "x".toByteArray(),
        method: Int = 0,
        flags: Int = 0,
        crcOffset: Long = 0,
    ): ByteArray {
        val nameBytes = name.toByteArray()
        val crc = (CRC32().apply { update(contents) }.value + crcOffset) and 0xFFFF_FFFFL
        val archive = ByteArrayOutputStream()
        fun u16(value: Int) {
            archive.write(value and 0xff)
            archive.write((value shr 8) and 0xff)
        }
        fun u32(value: Long) {
            for (i in 0 until 4) archive.write(((value shr (8 * i)) and 0xff).toInt())
        }
        fun sizesAndName() {
            u32(crc)
            u32(contents.size.toLong())
            u32(contents.size.toLong())
            u16(nameBytes.size)
            u16(0)
        }
        u32(0x0403_4b50)
        u16(20)
        u16(flags)
        u16(method)
        u32(0)
        sizesAndName()
        archive.write(nameBytes)
        archive.write(contents)

        val directoryOffset = archive.size()
        u32(0x0201_4b50)
        u16(20)
        u16(20)
        u16(flags)
        u16(method)
        u32(0)
        sizesAndName()
        u16(0)
        u16(0)
        u16(0)
        u32(0)
        u32(0)
        archive.write(nameBytes)
        val directorySize = archive.size() - directoryOffset

        u32(0x0605_4b50)
        u16(0)
        u16(0)
        u16(1)
        u16(1)
        u32(directorySize.toLong())
        u32(directoryOffset.toLong())
        u16(0)
        return archive.toByteArray()
    }
}
