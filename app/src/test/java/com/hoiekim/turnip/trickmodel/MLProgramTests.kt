package com.hoiekim.turnip.trickmodel

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files
import kotlin.math.abs
import kotlin.math.max

/**
 * The ML Program interpreter that stands in for Core ML on Android, which has no iOS counterpart to port tests from:
 * its fp16 rounding, what it reads from the smoke model, how closely it tracks training's outputs, and that anything
 * outside what it was built for fails loudly instead of computing something else.
 */
class MLProgramTests {
    @Serializable
    private data class Reference(
        val pose: List<List<Float>>,
        @SerialName("window_probs") val windowProbs: List<List<Float>>,
        @SerialName("window_embeddings") val windowEmbeddings: List<List<Float>>,
    )

    private lateinit var scratch: File

    @Before
    fun setUp() {
        scratch = Files.createTempDirectory("MLProgramTests-").toFile()
    }

    @After
    fun tearDown() {
        scratch.deleteRecursively()
    }

    private fun fixture(name: String): File =
        File((javaClass.classLoader?.getResource(name) ?: error("missing fixture $name")).toURI())

    /** The smoke model's package, unpacked into the scratch directory. */
    private fun smokePackage(): File {
        StoredZipArchive.extract(fixture("TrickDetectorSmoke.mlpackage.zip").readBytes(), scratch)
        return File(scratch, "TrickDetector.mlpackage")
    }

    private fun pose(rows: Int): MLTensor = MLTensor.float32(listOf(rows, 52), FloatArray(rows * 52))

    private inline fun assertFails(expected: TrickModelError, body: () -> Unit) {
        try {
            body()
            fail("expected $expected")
        } catch (e: TrickModelError) {
            assertEquals(expected, e)
        }
    }

    // MARK: - fp16

    /** Rounding to fp16 is to nearest, ties to even, with fp16's subnormals and overflow to infinity. */
    @Test
    fun fp16RoundsToNearestTiesToEven() {
        val ulp = Math.scalb(1f, -10)
        assertEquals(1f, Float16.round(1f), 0f)
        assertEquals(1f, Float16.round(1f + ulp / 2), 0f)
        assertEquals(1f + 2 * ulp, Float16.round(1f + 1.5f * ulp), 0f)
        assertEquals(1f + ulp, Float16.round(1f + 0.75f * ulp), 0f)
        assertEquals(-0.333251953125f, Float16.round(-1f / 3f), 0f)
        assertEquals(65504f, Float16.round(65504f), 0f)
        assertEquals(Float.POSITIVE_INFINITY, Float16.round(70000f), 0f)
        assertEquals(Math.scalb(1f, -24), Float16.round(Math.scalb(1f, -24)), 0f)
        assertEquals(0f, Float16.round(Math.scalb(1f, -25)), 0f)
        assertTrue(Float16.round(Float.NaN).isNaN())
    }

    // MARK: - The smoke model

    /** The interface and metadata the export writes, as Core ML's model description would give them. */
    @Test
    fun theSmokeModelDescribesItself() {
        val program = MLProgram.load(smokePackage())
        val description = program.modelDescription
        assertEquals(setOf(TrickModel.inputName), description.inputDescriptionsByName.keys)
        assertEquals(52L, description.inputDescriptionsByName.getValue(TrickModel.inputName).shape.last())
        assertEquals(
            setOf(TrickModel.probabilitiesOutputName, TrickModel.embeddingsOutputName),
            description.outputDescriptionsByName.keys,
        )
        val metadata = description.creatorDefinedMetadata
        assertEquals("8", metadata["turnip.window_frames"])
        assertEquals("4", metadata["turnip.window_stride"])
        assertTrue(metadata["turnip.classes"].orEmpty().contains("corkscrew"))
    }

    /**
     * Run over the reference pose, the interpreter's fp16 rounding keeps it close to training's float32 numbers:
     * probabilities within fp16's reach, and embeddings well inside the 0.15 the iOS tests allow Core ML.
     */
    @Test
    fun theInterpreterTracksTrainingsOutputs() {
        val reference = Json { ignoreUnknownKeys = true }
            .decodeFromString<Reference>(fixture("TrickModelReference.json").readText())
        val program = MLProgram.load(smokePackage())
        val rows = reference.pose.size
        val input = MLTensor.float32(listOf(rows, 52), reference.pose.flatten().toFloatArray())

        val outputs = program.prediction(mapOf(TrickModel.inputName to input))

        fun maxError(name: String, expected: List<List<Float>>): Float {
            val tensor = outputs.getValue(name)
            assertEquals(listOf(expected.size, expected.first().size), tensor.shape)
            val values = tensor.floatValues()
            return expected.flatten().withIndex().fold(0f) { worst, (i, wanted) -> max(worst, abs(values[i] - wanted)) }
        }
        val probabilities = maxError(TrickModel.probabilitiesOutputName, reference.windowProbs)
        val embeddings = maxError(TrickModel.embeddingsOutputName, reference.windowEmbeddings)
        assertTrue("probabilities off by $probabilities", probabilities < 2e-3f)
        assertTrue("embeddings off by $embeddings", embeddings < 0.075f)
    }

    // MARK: - Refusals

    /** An op the interpreter doesn't implement fails the load as a model it can't describe, not at prediction. */
    @Test
    fun anUnknownOpIsRefusedAtLoad() {
        val pkg = smokePackage()
        val spec = File(pkg, "Data/com.apple.CoreML/model.mlmodel")
        val original = spec.readBytes().toString(Charsets.ISO_8859_1)
        assertTrue("test setup: the model has a softmax", original.contains("softmax"))
        // Same length, so every length prefix around it still holds.
        spec.writeBytes(original.replace("softmax", "softmix").toByteArray(Charsets.ISO_8859_1))

        assertFails(TrickModelError.DescriptorMissing) { MLProgram.load(pkg) }
    }

    /** A package without its manifest or weights is not a model. */
    @Test
    fun aPackageMissingItsPartsIsRefused() {
        val pkg = smokePackage()
        File(pkg, "Data/com.apple.CoreML/weights/weight.bin").delete()
        assertFails(TrickModelError.DescriptorMissing) { MLProgram.load(pkg) }
        File(pkg, "Manifest.json").delete()
        assertFails(TrickModelError.DescriptorMissing) { MLProgram.load(pkg) }
    }

    /** An input outside the model's declared shape is refused, as Core ML refuses it, rather than run. */
    @Test
    fun anInputOutsideTheDeclaredShapeIsRefused() {
        val program = MLProgram.load(smokePackage())
        assertFails(TrickModelError.UnexpectedOutput) { program.prediction(mapOf(TrickModel.inputName to pose(7))) }
        assertFails(TrickModelError.UnexpectedOutput) {
            program.prediction(mapOf(TrickModel.inputName to MLTensor.float32(listOf(16, 51), FloatArray(16 * 51))))
        }
        assertFails(TrickModelError.UnexpectedOutput) { program.prediction(emptyMap()) }
        val smallest = program.prediction(mapOf(TrickModel.inputName to pose(8)))
        assertEquals(listOf(1, 3), smallest.getValue(TrickModel.probabilitiesOutputName).shape)
    }
}
