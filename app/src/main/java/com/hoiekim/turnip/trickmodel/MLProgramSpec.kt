package com.hoiekim.turnip.trickmodel

/**
 * The parts of a Core ML model spec (`CoreML.Specification.Model`, the package's `model.mlmodel`) that running an
 * ML Program needs, decoded from protobuf with [ProtobufReader]. Field numbers are those of coremltools' `Model.proto`,
 * `FeatureTypes.proto` and `MIL.proto` (coremltools 9). A field this doesn't name is skipped, so a newer spec with
 * fields of its own still reads; a model of another kind (a neural network, a pipeline) has no [mlProgram].
 */
internal data class MLModelSpec(
    val specificationVersion: Int,
    val description: Description,
    val mlProgram: Program?,
) {
    data class Description(
        val inputs: List<Feature>,
        val outputs: List<Feature>,
        val userDefinedMetadata: Map<String, String>,
    )

    /** A model input or output. [multiArray] is `null` for a feature that isn't a multi-array (an image, a dict). */
    data class Feature(val name: String, val multiArray: MultiArray?)

    /**
     * A multi-array feature: its default [shape], its element type (Core ML's `ArrayDataType`), and, for a flexible
     * input, each dimension's bounds; an upper bound below zero is unbounded.
     */
    data class MultiArray(val shape: List<Long>, val dataType: Int, val sizeRanges: List<SizeRange>?)

    data class SizeRange(val lowerBound: Long, val upperBound: Long)

    data class Program(val version: Long, val functions: Map<String, Function>)

    data class Function(val inputs: List<NamedValueType>, val opset: String, val blockSpecializations: Map<String, Block>)

    data class Block(val inputs: List<NamedValueType>, val outputs: List<String>, val operations: List<Operation>)

    data class Operation(
        val type: String,
        val inputs: Map<String, List<Binding>>,
        val outputs: List<NamedValueType>,
        val blockCount: Int,
        val attributes: Map<String, Value>,
    )

    /** One argument of an operation: the name of a value in scope, or a value written inline. */
    data class Binding(val name: String?, val value: Value?)

    data class NamedValueType(val name: String, val type: TensorType?)

    /**
     * A tensor type: MIL's `DataType` code, the rank, and each dimension's size, `null` where it is unknown until the
     * program runs. Only tensors are read; a list, tuple, dictionary or state type reads as a `null` [TensorType].
     */
    data class TensorType(val dataType: Int, val rank: Int, val dimensions: List<Long?>)

    /** A value: written inline in the spec, or stored in a weights file at [BlobFile.offset]. */
    data class Value(val type: TensorType?, val immediate: TensorValue?, val blobFile: BlobFile?)

    data class BlobFile(val fileName: String, val offset: Long)

    sealed interface TensorValue {
        class Floats(val values: List<Float>) : TensorValue

        class Doubles(val values: List<Double>) : TensorValue

        class Ints(val values: List<Long>) : TensorValue

        class LongInts(val values: List<Long>) : TensorValue

        class Bools(val values: List<Long>) : TensorValue

        class Strings(val values: List<String>) : TensorValue

        /** Raw little-endian elements, how coremltools writes an inline fp16 tensor. */
        class Bytes(val value: ByteArray) : TensorValue

        /** A tuple, list or dictionary immediate, which no op this interpreter runs takes. */
        data object Other : TensorValue
    }

    companion object {
        /** MIL's `DataType` codes (`MIL.proto`). */
        const val BOOL = 1
        const val STRING = 2
        const val FLOAT16 = 10
        const val FLOAT32 = 11
        const val INT32 = 23

        fun parse(bytes: ByteArray): MLModelSpec {
            var version = 0
            var description = Description(emptyList(), emptyList(), emptyMap())
            var program: Program? = null
            ProtobufReader(bytes).forEachField { field ->
                when (field.number) {
                    1 -> version = field.int32()
                    2 -> description = description(field.message())
                    502 -> program = program(field.message())
                }
            }
            return MLModelSpec(version, description, program)
        }

        private fun description(reader: ProtobufReader): Description {
            val inputs = mutableListOf<Feature>()
            val outputs = mutableListOf<Feature>()
            val metadata = mutableMapOf<String, String>()
            reader.forEachField { field ->
                when (field.number) {
                    1 -> inputs += feature(field.message())
                    10 -> outputs += feature(field.message())
                    100 -> field.message().forEachField { meta ->
                        if (meta.number == 100) {
                            val (key, value) = stringEntry(meta.message())
                            metadata[key] = value
                        }
                    }
                }
            }
            return Description(inputs, outputs, metadata)
        }

        private fun feature(reader: ProtobufReader): Feature {
            var name = ""
            var multiArray: MultiArray? = null
            reader.forEachField { field ->
                when (field.number) {
                    1 -> name = field.string()
                    3 -> field.message().forEachField { type ->
                        if (type.number == 5) multiArray = multiArray(type.message())
                    }
                }
            }
            return Feature(name, multiArray)
        }

        private fun multiArray(reader: ProtobufReader): MultiArray {
            val shape = mutableListOf<Long>()
            var dataType = 0
            var ranges: List<SizeRange>? = null
            reader.forEachField { field ->
                when (field.number) {
                    1 -> field.varints(shape)
                    2 -> dataType = field.int32()
                    31 -> {
                        val sizeRanges = mutableListOf<SizeRange>()
                        field.message().forEachField { range ->
                            if (range.number == 1) sizeRanges += sizeRange(range.message())
                        }
                        ranges = sizeRanges
                    }
                }
            }
            return MultiArray(shape, dataType, ranges)
        }

        private fun sizeRange(reader: ProtobufReader): SizeRange {
            var lower = 0L
            var upper = -1L
            reader.forEachField { field ->
                when (field.number) {
                    1 -> lower = field.varint()
                    2 -> upper = field.varint()
                }
            }
            return SizeRange(lower, upper)
        }

        private fun program(reader: ProtobufReader): Program {
            var version = 0L
            val functions = mutableMapOf<String, Function>()
            reader.forEachField { field ->
                when (field.number) {
                    1 -> version = field.varint()
                    2 -> entry(field.message(), ::function)?.let { (key, value) -> functions[key] = value }
                }
            }
            return Program(version, functions)
        }

        private fun function(reader: ProtobufReader): Function {
            val inputs = mutableListOf<NamedValueType>()
            var opset = ""
            val blocks = mutableMapOf<String, Block>()
            reader.forEachField { field ->
                when (field.number) {
                    1 -> inputs += namedValueType(field.message())
                    2 -> opset = field.string()
                    3 -> entry(field.message(), ::block)?.let { (key, value) -> blocks[key] = value }
                }
            }
            return Function(inputs, opset, blocks)
        }

        private fun block(reader: ProtobufReader): Block {
            val inputs = mutableListOf<NamedValueType>()
            val outputs = mutableListOf<String>()
            val operations = mutableListOf<Operation>()
            reader.forEachField { field ->
                when (field.number) {
                    1 -> inputs += namedValueType(field.message())
                    2 -> outputs += field.string()
                    3 -> operations += operation(field.message())
                }
            }
            return Block(inputs, outputs, operations)
        }

        private fun operation(reader: ProtobufReader): Operation {
            var type = ""
            val inputs = mutableMapOf<String, List<Binding>>()
            val outputs = mutableListOf<NamedValueType>()
            var blockCount = 0
            val attributes = mutableMapOf<String, Value>()
            reader.forEachField { field ->
                when (field.number) {
                    1 -> type = field.string()
                    2 -> entry(field.message(), ::argument)?.let { (key, value) -> inputs[key] = value }
                    3 -> outputs += namedValueType(field.message())
                    4 -> {
                        field.message()
                        blockCount++
                    }
                    5 -> entry(field.message(), ::value)?.let { (key, value) -> attributes[key] = value }
                }
            }
            return Operation(type, inputs, outputs, blockCount, attributes)
        }

        private fun argument(reader: ProtobufReader): List<Binding> {
            val bindings = mutableListOf<Binding>()
            reader.forEachField { field ->
                if (field.number == 1) {
                    var name: String? = null
                    var value: Value? = null
                    field.message().forEachField { binding ->
                        when (binding.number) {
                            1 -> name = binding.string()
                            2 -> value = value(binding.message())
                        }
                    }
                    bindings += Binding(name, value)
                }
            }
            return bindings
        }

        private fun namedValueType(reader: ProtobufReader): NamedValueType {
            var name = ""
            var type: TensorType? = null
            reader.forEachField { field ->
                when (field.number) {
                    1 -> name = field.string()
                    2 -> type = valueType(field.message())
                }
            }
            return NamedValueType(name, type)
        }

        private fun valueType(reader: ProtobufReader): TensorType? {
            var tensor: TensorType? = null
            reader.forEachField { field ->
                if (field.number == 1) tensor = tensorType(field.message())
            }
            return tensor
        }

        private fun tensorType(reader: ProtobufReader): TensorType {
            var dataType = 0
            var rank = 0
            val dimensions = mutableListOf<Long?>()
            reader.forEachField { field ->
                when (field.number) {
                    1 -> dataType = field.int32()
                    2 -> rank = field.varint().toInt()
                    3 -> {
                        var size: Long? = null
                        field.message().forEachField { dimension ->
                            if (dimension.number == 1) {
                                dimension.message().forEachField { constant ->
                                    if (constant.number == 1) size = constant.varint()
                                }
                            }
                        }
                        dimensions += size
                    }
                }
            }
            return TensorType(dataType, rank, dimensions)
        }

        private fun value(reader: ProtobufReader): Value {
            var type: TensorType? = null
            var immediate: TensorValue? = null
            var blobFile: BlobFile? = null
            reader.forEachField { field ->
                when (field.number) {
                    2 -> type = valueType(field.message())
                    3 -> immediate = immediateValue(field.message())
                    5 -> {
                        var fileName = ""
                        var offset = 0L
                        field.message().forEachField { blob ->
                            when (blob.number) {
                                1 -> fileName = blob.string()
                                2 -> offset = blob.varint()
                            }
                        }
                        blobFile = BlobFile(fileName, offset)
                    }
                }
            }
            return Value(type, immediate, blobFile)
        }

        private fun immediateValue(reader: ProtobufReader): TensorValue {
            var value: TensorValue = TensorValue.Other
            reader.forEachField { field ->
                if (field.number == 1) value = tensorValue(field.message())
            }
            return value
        }

        private fun tensorValue(reader: ProtobufReader): TensorValue {
            var value: TensorValue = TensorValue.Other
            reader.forEachField { field ->
                val repeated = field.message()
                value = when (field.number) {
                    1 -> TensorValue.Floats(mutableListOf<Float>().also { list -> repeated.each { it.floats(list) } })
                    2 -> TensorValue.Ints(mutableListOf<Long>().also { list -> repeated.each { it.varints(list) } })
                    3 -> TensorValue.Bools(mutableListOf<Long>().also { list -> repeated.each { it.varints(list) } })
                    4 -> TensorValue.Strings(mutableListOf<String>().also { list -> repeated.each { list += it.string() } })
                    5 -> TensorValue.LongInts(mutableListOf<Long>().also { list -> repeated.each { it.varints(list) } })
                    6 -> TensorValue.Doubles(mutableListOf<Double>().also { list -> repeated.each { it.doubles(list) } })
                    7 -> {
                        var raw = ByteArray(0)
                        repeated.forEachField { if (it.number == 1) raw = it.bytes() }
                        TensorValue.Bytes(raw)
                    }
                    else -> TensorValue.Other
                }
            }
            return value
        }

        /** Field 1 of a `Repeated*` wrapper message, each occurrence. */
        private inline fun ProtobufReader.each(action: (ProtobufReader.Field) -> Unit) {
            forEachField { if (it.number == 1) action(it) }
        }

        /** A map entry: key (field 1, a string) and value (field 2, a message read by [read]). */
        private fun <T> entry(reader: ProtobufReader, read: (ProtobufReader) -> T): Pair<String, T>? {
            var key = ""
            var value: T? = null
            reader.forEachField { field ->
                when (field.number) {
                    1 -> key = field.string()
                    2 -> value = read(field.message())
                }
            }
            return value?.let { key to it }
        }

        private fun stringEntry(reader: ProtobufReader): Pair<String, String> {
            var key = ""
            var value = ""
            reader.forEachField { field ->
                when (field.number) {
                    1 -> key = field.string()
                    2 -> value = field.string()
                }
            }
            return key to value
        }
    }
}
