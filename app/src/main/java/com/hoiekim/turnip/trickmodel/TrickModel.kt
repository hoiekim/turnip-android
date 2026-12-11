package com.hoiekim.turnip.trickmodel

import com.hoiekim.turnip.foundation.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import java.io.File
import java.util.UUID

sealed class TrickModelError(message: String) : Exception(message) {
    /** The artifact unpacked, but held no `TrickDetector.mlpackage`. */
    data object PackageMissing : TrickModelError("packageMissing")

    /**
     * The model doesn't describe its classes and window grid, or lacks the input or output the contract names. On
     * Android also: the package holds an op or a parameter [MLProgram] doesn't run, the counterpart of a Core ML
     * compile failure.
     */
    data object DescriptorMissing : TrickModelError("descriptorMissing")

    /** The model's output doesn't have the shape the input and the descriptor call for, or the run went wrong. */
    data object UnexpectedOutput : TrickModelError("unexpectedOutput")
}

/** What one run of the model over one person's pose returns. */
data class TrickModelOutput(
    /** `window_probs` decoded into segments (`MODEL_CONTRACT.md` §3.2.1), before the client's postprocessing. */
    val segments: List<TrickSegment>,
    /** `window_embeddings`, one row per window on the descriptor's grid (§3.2.2); `null` for a model without them. */
    val embeddings: List<List<Float>>?,
    /** `window_probs` as the model returned it, one softmax row per window. */
    val windowProbabilities: List<List<Float>>,
)

/**
 * The trick-detection model (`MODEL_CONTRACT.md` §3), loaded from the artifact an OTA update staged: a classifier over
 * windows of the canonical 10 Hz pose. It runs on [MLProgram], the app's interpreter for the Core ML package the farm
 * serves both apps.
 *
 * The classes and window grid come from the model's own metadata, which the export writes, so the model describes
 * itself and the loader needs nothing from the manifest but its version.
 *
 * A loaded [MLProgram] is immutable and its runs share no state, so one model serves every analysis of the session
 * from any thread without the lock the iOS app takes around `MLModel`.
 */
class TrickModel(model: MLProgram, version: String) {
    /** The model's release, the manifest's `version`: what a clip it proposed records as its proposing model. */
    val version: String
    val descriptor: TrickModelDescriptor
    val hasEmbeddings: Boolean
    private val model: MLProgram

    init {
        val description = model.modelDescription
        val metadata = description.creatorDefinedMetadata
        val classes = metadata["turnip.classes"]?.let {
            try {
                Json.decodeFromString(ListSerializer(String.serializer()), it)
            } catch (_: Exception) {
                null
            }
        }
        val windowFrames = metadata["turnip.window_frames"]?.toIntOrNull()
        val windowStride = metadata["turnip.window_stride"]?.toIntOrNull()
        if (classes == null || windowFrames == null || windowStride == null ||
            windowFrames < 2 || windowStride < 1 || classes.toSet().size != classes.size ||
            inputName !in description.inputDescriptionsByName ||
            probabilitiesOutputName !in description.outputDescriptionsByName
        ) {
            throw TrickModelError.DescriptorMissing
        }
        val descriptor = TrickModelDescriptor(classes = classes, windowFrames = windowFrames, windowStride = windowStride)
        if (descriptor.backgroundClass !in classes) throw TrickModelError.DescriptorMissing
        this.model = model
        this.version = version
        this.descriptor = descriptor
        hasEmbeddings = embeddingsOutputName in description.outputDescriptionsByName
    }

    /**
     * Runs the model once over [input]. `null` when the input is shorter than one window: there is nothing to classify,
     * and the model refuses a sequence that short.
     */
    fun run(input: TrickModelInput): TrickModelOutput? {
        val windows = descriptor.windowCount(input.frameCount)
        if (windows <= 0) return null
        val pose = MLTensor.float32(listOf(input.frameCount, TrickModelInput.channels), input.floats.copyOf())
        val output = model.prediction(mapOf(inputName to pose))

        val probabilities = output[probabilitiesOutputName] ?: throw TrickModelError.UnexpectedOutput
        val rows = rows(probabilities, windows, descriptor.classes.size)
        var embeddings: List<List<Float>>? = null
        if (hasEmbeddings) {
            val values = output[embeddingsOutputName] ?: throw TrickModelError.UnexpectedOutput
            embeddings = rows(values, windows, null)
        }
        return TrickModelOutput(
            segments = descriptor.segments(rows), embeddings = embeddings, windowProbabilities = rows,
        )
    }

    companion object {
        const val packageName = "TrickDetector.mlpackage"
        const val inputName = "pose"
        const val probabilitiesOutputName = "window_probs"
        const val embeddingsOutputName = "window_embeddings"

        /**
         * Unpacks the staged artifact into a scratch folder and loads the package it holds. The pipeline ships the
         * package rather than a compiled model (`MODEL_CONTRACT.md` §2); where iOS compiles it with Core ML, Android
         * reads it with [MLProgram], which takes everything it needs into memory, so the scratch folder goes as soon
         * as the model has loaded.
         */
        suspend fun load(artifact: File, version: String): TrickModel = withContext(Dispatchers.IO) {
            val scratch = File(AppDirectories.temporary, "TrickModel-${UUID.randomUUID().uuidString}")
            try {
                StoredZipArchive.extract(artifact.readBytes(), scratch)
                val pkg = File(scratch, packageName)
                if (!pkg.exists()) throw TrickModelError.PackageMissing
                TrickModel(MLProgram.load(pkg), version)
            } finally {
                scratch.deleteRecursively()
            }
        }

        /** A two-dimensional output as rows, checked against the row count and, when given, the width it should have. */
        private fun rows(array: MLTensor, count: Int, width: Int?): List<List<Float>> {
            val shape = array.shape
            if (shape.size != 2 || shape[0] != count || (width != null && width != shape[1])) {
                throw TrickModelError.UnexpectedOutput
            }
            val values = array.floatValues()
            val columns = shape[1]
            return List(shape[0]) { row -> values.asList().subList(row * columns, (row + 1) * columns).toList() }
        }
    }
}
