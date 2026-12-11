package com.hoiekim.turnip.trickmodel

import com.hoiekim.turnip.foundation.*
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File

/**
 * The trick model's runtime on Android: an interpreter for Core ML ML Programs, enough of one to run what
 * turnip-ml's `Training/export_coreml.py` exports, from the same OTA `TrickDetector.mlpackage` the iOS app compiles
 * with Core ML (`MODEL_CONTRACT.md` §2). Android has no Core ML, and the farm serves one artifact to both apps, so the
 * app reads the package itself:
 *
 * - `Manifest.json` names the root model; its spec, `model.mlmodel`, is protobuf ([MLModelSpec], read with a
 *   protobuf reader of our own), and its large constants sit in `weights/weight.bin` ([MILBlobStorage]).
 * - [modelDescription] is the spec's description: the inputs and outputs by name, and the export's
 *   `metadata.userDefined` (`turnip.classes`, `turnip.window_frames`, `turnip.window_stride`), what `TrickModel` reads
 *   from Core ML's `MLModel.modelDescription` on iOS.
 * - [prediction] runs the program's `main` function op by op ([MLProgramOps]), every op in float32, fp16-typed
 *   results included: the precision Core ML's CPU path evaluates an fp16 program at, which is what the iOS tests run
 *   on. Rounding the fp16 part (everything before standardization) through binary16 at every step instead moves a
 *   borderline window across the 0.5 proposal bar the iOS expectations were measured on
 *   (`TrickModelLoadingTests.detectionHandsTheKeepLayerTheBand`). Weights stored as fp16 keep their stored values.
 *
 * Loading is the counterpart of Core ML's compile: every op is checked and prepared up front, so a package with an op
 * or a parameter this interpreter doesn't run fails to load ([TrickModelError.DescriptorMissing]) and the loader
 * falls back to the active model, as a compile failure does on iOS. A run that goes wrong (an input of the wrong
 * shape, shapes that don't line up) is [TrickModelError.UnexpectedOutput].
 *
 * Immutable once loaded, so one program serves concurrent runs.
 */
class MLProgram private constructor(
    val modelDescription: ModelDescription,
    private val functionInputs: List<FunctionInput>,
    private val constants: Map<String, MLTensor>,
    private val steps: List<Step>,
    private val outputNames: List<String>,
) {
    /** What `MLModelDescription` tells `TrickModel` on iOS. */
    class ModelDescription(
        val inputDescriptionsByName: Map<String, FeatureDescription>,
        val outputDescriptionsByName: Map<String, FeatureDescription>,
        /** The spec's `metadata.userDefined`, Core ML's `creatorDefinedKey` metadata. */
        val creatorDefinedMetadata: Map<String, String>,
    )

    /** One input or output: its name, and its default shape when the spec gives one. */
    class FeatureDescription(val name: String, val shape: List<Long>)

    private class FunctionInput(
        val name: String,
        val type: MLModelSpec.TensorType,
        val sizeRanges: List<MLModelSpec.SizeRange>?,
    )

    internal class Step(val type: String, val output: String, val outputType: MLModelSpec.TensorType, val kernel: Kernel)

    internal fun interface Kernel {
        fun run(values: Map<String, MLTensor>): MLTensor
    }

    /**
     * Runs `main` over [inputs], keyed by input name, and returns the program's outputs by name as float32 tensors.
     * Throws [TrickModelError.UnexpectedOutput] when an input is missing or doesn't fit its declared type, or an op
     * can't run on what it is given.
     */
    fun prediction(inputs: Map<String, MLTensor>): Map<String, MLTensor> {
        val values = HashMap(constants)
        for (input in functionInputs) {
            val given = inputs[input.name] ?: failed("no value for input ${input.name}")
            if (given.dataType != MLTensor.DataType.float32 || input.type.dataType != MLModelSpec.FLOAT32) {
                failed("input ${input.name} is ${given.dataType}")
            }
            checkShape(given.dims, input.type, "input ${input.name}")
            input.sizeRanges?.let { ranges ->
                if (ranges.size != given.rank) failed("input ${input.name} has rank ${given.rank}")
                ranges.zip(given.dims.toList()).forEach { (range, dim) ->
                    if (dim < range.lowerBound || (range.upperBound >= 0 && dim > range.upperBound)) {
                        failed("input ${input.name} dimension $dim outside ${range.lowerBound}...${range.upperBound}")
                    }
                }
            }
            values[input.name] = given
        }
        for (step in steps) {
            val result = try {
                step.kernel.run(values)
            } catch (e: TrickModelError) {
                throw e
            } catch (e: RuntimeException) {
                failed("${step.type} ${step.output}: $e")
            }
            values[step.output] = conform(result, step.outputType, "${step.type} ${step.output}")
        }
        return outputNames.associateWith { name ->
            val value = values[name] ?: failed("no value for output $name")
            if (!value.isFloat) failed("output $name is ${value.dataType}")
            value.with(value.dims, MLTensor.DataType.float32)
        }
    }

    companion object {
        private val logger = TurnipLog("TrickModel")
        private const val MODEL_PATH_PREFIX = "@model_path/"

        /**
         * Reads the package at [packageDirectory] (`TrickDetector.mlpackage`): the root model `Manifest.json` names,
         * and the weights its constants point at, all into memory, so the package's files can go once this returns.
         */
        fun load(packageDirectory: File): MLProgram {
            val manifest = try {
                Json.parseToJsonElement(File(packageDirectory, "Manifest.json").readText()).jsonObject
            } catch (e: Exception) {
                unsupported("no readable Manifest.json: $e")
            }
            val path = rootModelPath(manifest) ?: unsupported("Manifest.json names no root model")
            val specFile = resolve(File(packageDirectory, "Data"), path) ?: unsupported("unsafe model path $path")
            val spec = try {
                specFile.readBytes()
            } catch (e: Exception) {
                unsupported("no model spec at $path: $e")
            }
            val modelDirectory = specFile.parentFile ?: unsupported("model spec has no directory")
            return parse(spec) { fileName ->
                val relative = fileName.removePrefix(MODEL_PATH_PREFIX)
                if (relative == fileName) unsupported("weights file $fileName outside the package")
                val file = resolve(modelDirectory, relative) ?: unsupported("unsafe weights path $fileName")
                file.readBytes()
            }
        }

        /** The ML Program in [spec], its weights files read through [readFile] by their `@model_path/…` name. */
        internal fun parse(spec: ByteArray, readFile: (String) -> ByteArray): MLProgram {
            val model = try {
                MLModelSpec.parse(spec)
            } catch (e: ProtobufReader.Malformed) {
                unsupported("model spec doesn't parse: ${e.message}")
            }
            val program = model.mlProgram ?: unsupported("the model is not an ML Program")
            val main = program.functions["main"] ?: unsupported("no main function")
            val block = main.blockSpecializations[main.opset]
                ?: main.blockSpecializations.values.singleOrNull()
                ?: unsupported("no block for opset ${main.opset}")

            val description = model.description
            val inputFeatures = description.inputs.associateBy { it.name }
            val functionInputs = main.inputs.map { input ->
                val type = input.type ?: unsupported("input ${input.name} is not a tensor")
                val feature = inputFeatures[input.name] ?: unsupported("input ${input.name} isn't described")
                FunctionInput(input.name, type, feature.multiArray?.sizeRanges)
            }

            val weights = HashMap<String, MILBlobStorage>()
            val constantReader = ConstantReader { fileName ->
                weights.getOrPut(fileName) {
                    try {
                        MILBlobStorage(readFile(fileName))
                    } catch (e: MILBlobStorage.Malformed) {
                        unsupported("weights file $fileName: ${e.message}")
                    } catch (e: java.io.IOException) {
                        unsupported("weights file $fileName: $e")
                    }
                }
            }
            val constants = HashMap<String, MLTensor>()
            val defined = functionInputs.map { it.name }.toMutableSet()
            val steps = mutableListOf<Step>()
            for (op in block.operations) {
                if (op.blockCount > 0) unsupported("op ${op.type} has nested blocks")
                val output = op.outputs.singleOrNull() ?: unsupported("op ${op.type} has ${op.outputs.size} outputs")
                val type = output.type ?: unsupported("op ${op.type} output ${output.name} is not a tensor")
                if (op.type == "const") {
                    val value = op.attributes["val"] ?: unsupported("const ${output.name} has no value")
                    constants[output.name] = constantReader.read(value, value.type ?: type, output.name)
                } else {
                    val context = MLProgramOps.Context(op, constants, defined, constantReader)
                    steps += Step(op.type, output.name, type, MLProgramOps.compile(context))
                }
                defined += output.name
            }
            block.outputs.forEach { if (it !in defined) unsupported("output $it is never computed") }
            description.outputs.forEach { if (it.name !in block.outputs) unsupported("output ${it.name} isn't returned") }

            return MLProgram(
                ModelDescription(
                    inputDescriptionsByName = description.inputs.associate {
                        it.name to FeatureDescription(it.name, it.multiArray?.shape ?: emptyList())
                    },
                    outputDescriptionsByName = description.outputs.associate {
                        it.name to FeatureDescription(it.name, it.multiArray?.shape ?: emptyList())
                    },
                    creatorDefinedMetadata = description.userDefinedMetadata,
                ),
                functionInputs, constants, steps, block.outputs,
            )
        }

        private fun rootModelPath(manifest: JsonObject): String? {
            val root = manifest["rootModelIdentifier"]?.jsonPrimitive?.content ?: return null
            val entry = manifest["itemInfoEntries"]?.jsonObject?.get(root)?.jsonObject ?: return null
            return entry["path"]?.jsonPrimitive?.content
        }

        /** [relative] under [directory], or `null` for a path that could leave it, as `StoredZipArchive` refuses. */
        private fun resolve(directory: File, relative: String): File? {
            val components = relative.split("/")
            val safe = relative.isNotEmpty() && !relative.contains("\\") &&
                components.all { it.isNotEmpty() && it != "." && it != ".." }
            return if (safe) components.fold(directory) { parent, name -> File(parent, name) } else null
        }

        /**
         * The op's result in the type its output declares, rank and fixed sizes checked. An fp16 result keeps its
         * float32 values (see the class comment).
         */
        private fun conform(result: MLTensor, type: MLModelSpec.TensorType, what: String): MLTensor {
            checkShape(result.dims, type, what)
            return when (type.dataType) {
                MLModelSpec.FLOAT16 -> {
                    val values = result.floats ?: failed("$what is ${result.dataType}, declared fp16")
                    MLTensor(MLTensor.DataType.float16, result.dims, floats = values)
                }
                MLModelSpec.FLOAT32 -> {
                    if (!result.isFloat) failed("$what is ${result.dataType}, declared fp32")
                    result.with(result.dims, MLTensor.DataType.float32)
                }
                MLModelSpec.INT32 -> {
                    if (result.ints == null || result.dataType != MLTensor.DataType.int32) failed("$what isn't int32")
                    result
                }
                MLModelSpec.BOOL -> {
                    if (result.ints == null || result.dataType != MLTensor.DataType.bool) failed("$what isn't bool")
                    result
                }
                else -> failed("$what is declared with MIL type ${type.dataType}")
            }
        }

        private fun checkShape(dims: IntArray, type: MLModelSpec.TensorType, what: String) {
            if (type.rank != dims.size) failed("$what has rank ${dims.size}, declared ${type.rank}")
            type.dimensions.forEachIndexed { axis, size ->
                if (size != null && axis < dims.size && size != dims[axis].toLong()) {
                    failed("$what has shape ${dims.toList()}, declared ${type.dimensions}")
                }
            }
        }

        /** A package this interpreter can't run: logged with the reason, thrown as the contract's error. */
        internal fun unsupported(reason: String): Nothing {
            logger.error("Trick model package not runnable: $reason")
            throw TrickModelError.DescriptorMissing
        }

        /** A run that went wrong: logged with the reason, thrown as the contract's error. */
        internal fun failed(reason: String): Nothing {
            logger.error("Trick model run failed: $reason")
            throw TrickModelError.UnexpectedOutput
        }
    }

    /** Turns a spec value (inline, or a blob in a weights file) into a tensor of its declared type. */
    internal class ConstantReader(private val storage: (String) -> MILBlobStorage) {
        fun read(value: MLModelSpec.Value, type: MLModelSpec.TensorType, name: String): MLTensor {
            val dims = IntArray(type.rank) { axis ->
                val size = type.dimensions.getOrNull(axis) ?: unsupported("const $name has an unknown dimension")
                if (size < 0 || size > Int.MAX_VALUE) unsupported("const $name has dimension $size")
                size.toInt()
            }
            if (type.dimensions.size != type.rank) unsupported("const $name has ${type.dimensions.size} dimensions")
            val count = MLTensor.elementCount(dims)
            value.blobFile?.let { blob ->
                val weights = storage(blob.fileName)
                return try {
                    when (type.dataType) {
                        MLModelSpec.FLOAT16 -> MLTensor(
                            MLTensor.DataType.float16, dims, floats = weights.floats(blob.offset, type.dataType, count),
                        )
                        MLModelSpec.FLOAT32 -> MLTensor(
                            MLTensor.DataType.float32, dims, floats = weights.floats(blob.offset, type.dataType, count),
                        )
                        MLModelSpec.INT32 -> MLTensor(MLTensor.DataType.int32, dims, ints = weights.ints(blob.offset, count))
                        else -> unsupported("const $name: blob of MIL type ${type.dataType}")
                    }
                } catch (e: MILBlobStorage.Malformed) {
                    unsupported("const $name: ${e.message}")
                }
            }
            val immediate = value.immediate ?: unsupported("const $name has no value")
            val tensor = when (type.dataType) {
                MLModelSpec.FLOAT32, MLModelSpec.FLOAT16 -> {
                    val floats = when (immediate) {
                        is MLModelSpec.TensorValue.Floats -> immediate.values.toFloatArray()
                        is MLModelSpec.TensorValue.Doubles -> FloatArray(immediate.values.size) {
                            immediate.values[it].toFloat()
                        }
                        is MLModelSpec.TensorValue.Bytes -> littleEndianFloats(immediate.value, type.dataType, name)
                        else -> unsupported("const $name: float tensor without float values")
                    }
                    val dataType = if (type.dataType == MLModelSpec.FLOAT16) {
                        MLTensor.DataType.float16
                    } else {
                        MLTensor.DataType.float32
                    }
                    val rounded = if (dataType == MLTensor.DataType.float16) {
                        FloatArray(floats.size) { Float16.round(floats[it]) }
                    } else {
                        floats
                    }
                    MLTensor(dataType, dims, floats = rounded)
                }
                MLModelSpec.INT32 -> {
                    val values = when (immediate) {
                        is MLModelSpec.TensorValue.Ints -> immediate.values
                        is MLModelSpec.TensorValue.LongInts -> immediate.values
                        else -> unsupported("const $name: int tensor without int values")
                    }
                    MLTensor(MLTensor.DataType.int32, dims, ints = IntArray(values.size) { values[it].toInt() })
                }
                MLModelSpec.BOOL -> {
                    val values = (immediate as? MLModelSpec.TensorValue.Bools)?.values
                        ?: unsupported("const $name: bool tensor without bool values")
                    MLTensor(MLTensor.DataType.bool, dims, ints = IntArray(values.size) { if (values[it] != 0L) 1 else 0 })
                }
                MLModelSpec.STRING -> {
                    val values = (immediate as? MLModelSpec.TensorValue.Strings)?.values
                        ?: unsupported("const $name: string tensor without strings")
                    MLTensor(MLTensor.DataType.string, dims, strings = values)
                }
                else -> unsupported("const $name has MIL type ${type.dataType}")
            }
            val size = tensor.floats?.size ?: tensor.ints?.size ?: tensor.strings?.size ?: 0
            if (size != count) unsupported("const $name holds $size values for shape ${dims.toList()}")
            return tensor
        }

        private fun littleEndianFloats(bytes: ByteArray, dataType: Int, name: String): FloatArray {
            fun byte(i: Int) = bytes[i].toInt() and 0xff
            return when (dataType) {
                MLModelSpec.FLOAT16 -> {
                    if (bytes.size % 2 != 0) unsupported("const $name: odd fp16 byte count")
                    FloatArray(bytes.size / 2) { Float16.toFloat(byte(2 * it) or (byte(2 * it + 1) shl 8)) }
                }
                else -> {
                    if (bytes.size % 4 != 0) unsupported("const $name: fp32 byte count not a multiple of 4")
                    FloatArray(bytes.size / 4) {
                        Float.fromBits(
                            byte(4 * it) or (byte(4 * it + 1) shl 8) or (byte(4 * it + 2) shl 16) or
                                (byte(4 * it + 3) shl 24),
                        )
                    }
                }
            }
        }
    }
}
