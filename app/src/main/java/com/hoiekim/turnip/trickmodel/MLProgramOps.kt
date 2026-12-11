package com.hoiekim.turnip.trickmodel

import com.hoiekim.turnip.trickmodel.MLProgram.Companion.failed
import com.hoiekim.turnip.trickmodel.MLProgram.Companion.unsupported
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min

/**
 * The MIL ops [MLProgram] runs: those `Training/export_coreml.py` builds its classifier from (`slice_by_index`,
 * `reshape`, `transpose`, `expand_dims`, `avg_pool` with valid padding, `sub`, `abs`, `concat`, `squeeze`, `mul`,
 * `linear`, `softmax`, `identity`), and the `cast`s coremltools' fp16 pass inserts around the fp32 head. Semantics are
 * MIL's (iOS 15 opset and later, which agree on these ops); anything else, an op or a parameter value, refuses to
 * load rather than run with a guess.
 *
 * [compile] prepares one op: the parameters MIL takes as constants are read once, here, and the returned kernel reads
 * only its data inputs from the values computed before it. Kernels compute in float32 (accumulating sums in double)
 * and leave rounding to the precision the op's output is typed with to [MLProgram].
 */
internal object MLProgramOps {
    /** What compiling one op can see: the op, the constants so far, and the names in scope. */
    class Context(
        val op: MLModelSpec.Operation,
        private val constants: Map<String, MLTensor>,
        private val defined: Set<String>,
        private val constantReader: MLProgram.ConstantReader,
    ) {
        private val label get() = "${op.type} ${op.outputs.firstOrNull()?.name}"

        /** A data input, read when the op runs. */
        fun input(name: String): Source = optionalInput(name) ?: unsupported("$label has no $name")

        fun optionalInput(name: String): Source? {
            val bindings = op.inputs[name] ?: return null
            val binding = bindings.singleOrNull() ?: unsupported("$label takes one $name")
            return source(binding, name)
        }

        /** A variadic data input, `concat`'s `values`. */
        fun inputs(name: String): List<Source> =
            (op.inputs[name] ?: unsupported("$label has no $name")).map { source(it, name) }

        private fun source(binding: MLModelSpec.Binding, name: String): Source {
            binding.value?.let { value ->
                val type = value.type ?: unsupported("$label: inline $name has no type")
                return Source.Constant(constantReader.read(value, type, "$label $name"))
            }
            val reference = binding.name ?: unsupported("$label: empty $name")
            if (reference !in defined) unsupported("$label reads $reference before it is computed")
            return constants[reference]?.let { Source.Constant(it) } ?: Source.Named(reference)
        }

        /** A parameter MIL takes as a constant, or `null` when the op leaves it out. */
        fun constant(name: String): MLTensor? {
            val source = optionalInput(name) ?: return null
            return (source as? Source.Constant)?.tensor ?: unsupported("$label: $name is not a constant")
        }

        fun ints(name: String): IntArray? = constant(name)?.let {
            if (it.dataType != MLTensor.DataType.int32) unsupported("$label: $name is not int32")
            it.ints
        }

        fun requiredInts(name: String): IntArray = ints(name) ?: unsupported("$label has no $name")

        fun int(name: String): Int? = ints(name)?.let { it.singleOrNull() ?: unsupported("$label: $name isn't one int") }

        fun bools(name: String): BooleanArray? = constant(name)?.let { tensor ->
            if (tensor.dataType != MLTensor.DataType.bool) unsupported("$label: $name is not bool")
            val values = tensor.ints ?: unsupported("$label: $name is not bool")
            BooleanArray(values.size) { values[it] != 0 }
        }

        fun bool(name: String): Boolean? =
            bools(name)?.let { it.singleOrNull() ?: unsupported("$label: $name isn't one bool") }

        fun string(name: String): String? = constant(name)?.let {
            it.strings?.singleOrNull() ?: unsupported("$label: $name isn't one string")
        }

        fun unsupportedValue(name: String, value: Any?): Nothing = unsupported("$label: $name $value")
    }

    sealed interface Source {
        fun resolve(values: Map<String, MLTensor>): MLTensor

        class Named(val name: String) : Source {
            override fun resolve(values: Map<String, MLTensor>) = values[name] ?: failed("no value for $name")
        }

        class Constant(val tensor: MLTensor) : Source {
            override fun resolve(values: Map<String, MLTensor>) = tensor
        }
    }

    fun compile(context: Context): MLProgram.Kernel = with(context) {
        when (op.type) {
            "cast" -> cast(context)
            "identity" -> input("x").let { x -> MLProgram.Kernel { x.resolve(it) } }
            "slice_by_index" -> sliceByIndex(context)
            "reshape" -> {
                val x = input("x")
                val shape = requiredInts("shape")
                MLProgram.Kernel { reshape(x.resolve(it), shape) }
            }
            "transpose" -> {
                val x = input("x")
                val perm = requiredInts("perm")
                MLProgram.Kernel { transpose(x.resolve(it), perm) }
            }
            "expand_dims" -> {
                val x = input("x")
                val axes = requiredInts("axes")
                MLProgram.Kernel { expandDims(x.resolve(it), axes) }
            }
            "squeeze" -> {
                val x = input("x")
                val axes = ints("axes")
                MLProgram.Kernel { squeeze(x.resolve(it), axes) }
            }
            "concat" -> {
                val values = inputs("values")
                val axis = int("axis") ?: unsupportedValue("axis", null)
                if (bool("interleave") == true) unsupportedValue("interleave", true)
                MLProgram.Kernel { env -> concat(values.map { it.resolve(env) }, axis) }
            }
            "sub" -> binary(context) { x, y -> x - y }
            "mul" -> binary(context) { x, y -> x * y }
            "abs" -> input("x").let { x -> MLProgram.Kernel { elementwise(x.resolve(it)) { value -> abs(value) } } }
            "avg_pool" -> avgPool(context)
            "linear" -> {
                val x = input("x")
                val weight = input("weight")
                val bias = optionalInput("bias")
                MLProgram.Kernel { env -> linear(x.resolve(env), weight.resolve(env), bias?.resolve(env)) }
            }
            "softmax" -> {
                val x = input("x")
                val axis = int("axis") ?: -1
                MLProgram.Kernel { softmax(x.resolve(it), axis) }
            }
            else -> unsupported("op ${op.type}")
        }
    }

    // MARK: - Element types

    /** `cast` to fp16 or fp32, the two the fp16 pass inserts; both keep float32 values ([MLProgram]). */
    private fun cast(context: Context): MLProgram.Kernel = with(context) {
        val x = input("x")
        when (val dtype = string("dtype")) {
            "fp16", "fp32" -> MLProgram.Kernel { env ->
                val value = x.resolve(env)
                if (!value.isFloat) failed("cast of ${value.dataType}")
                value
            }
            else -> unsupportedValue("dtype", dtype)
        }
    }

    // MARK: - Shapes

    /**
     * `slice_by_index`: per axis, Python's `x[begin:end:stride]`, a masked `begin` or `end` left out of the slice, and
     * a `squeeze_mask` axis (one element) dropped from the result.
     */
    private fun sliceByIndex(context: Context): MLProgram.Kernel = with(context) {
        val x = input("x")
        val begin = requiredInts("begin")
        val end = requiredInts("end")
        val stride = ints("stride")
        val beginMask = bools("begin_mask")
        val endMask = bools("end_mask")
        val squeezeMask = bools("squeeze_mask")
        MLProgram.Kernel { env ->
            val value = x.resolve(env)
            val rank = value.rank
            val lists = listOfNotNull(begin, end, stride).map { it.size } +
                listOfNotNull(beginMask, endMask, squeezeMask).map { it.size }
            if (lists.any { it != rank }) failed("slice_by_index parameters of the wrong length for rank $rank")
            val starts = IntArray(rank)
            val steps = IntArray(rank)
            val counts = IntArray(rank)
            for (axis in 0 until rank) {
                val step = stride?.get(axis) ?: 1
                if (step == 0) failed("slice_by_index stride 0")
                val dim = value.dims[axis]
                val from = if (beginMask?.get(axis) == true) null else begin[axis]
                val to = if (endMask?.get(axis) == true) null else end[axis]
                val (start, count) = pythonSlice(dim, from, to, step)
                starts[axis] = start
                steps[axis] = step
                counts[axis] = count
                if (squeezeMask?.get(axis) == true && count != 1) failed("slice_by_index squeezes $count elements")
            }
            val strides = strides(value.dims)
            val sliced = gather(value, counts) { index ->
                var flat = 0
                for (axis in 0 until rank) flat += (starts[axis] + index[axis] * steps[axis]) * strides[axis]
                flat
            }
            val kept = (0 until rank).filter { squeezeMask?.get(it) != true }.map { counts[it] }.toIntArray()
            sliced.with(kept)
        }
    }

    /** `slice(begin, end, step).indices(dim)` as Python computes it: the first index and how many follow. */
    private fun pythonSlice(dim: Int, begin: Int?, end: Int?, step: Int): Pair<Int, Int> = if (step > 0) {
        val start = when {
            begin == null -> 0
            begin < 0 -> max(begin + dim, 0)
            else -> min(begin, dim)
        }
        val stop = when {
            end == null -> dim
            end < 0 -> max(end + dim, 0)
            else -> min(end, dim)
        }
        start to if (stop > start) (stop - start + step - 1) / step else 0
    } else {
        val start = when {
            begin == null -> dim - 1
            begin < 0 -> max(begin + dim, -1)
            else -> min(begin, dim - 1)
        }
        val stop = when {
            end == null -> -1
            end < 0 -> max(end + dim, -1)
            else -> min(end, dim - 1)
        }
        start to if (start > stop) (start - stop - step - 1) / -step else 0
    }

    /** `reshape`: one `-1` takes what the other sizes leave, and a `0` keeps the input's size on that axis. */
    private fun reshape(x: MLTensor, shape: IntArray): MLTensor {
        val dims = IntArray(shape.size)
        var inferred = -1
        var known = 1L
        shape.forEachIndexed { axis, size ->
            when {
                size == -1 -> {
                    if (inferred >= 0) failed("reshape with two -1s")
                    inferred = axis
                }
                size == 0 -> dims[axis] = x.dims.getOrNull(axis) ?: failed("reshape copies axis $axis of rank ${x.rank}")
                size > 0 -> dims[axis] = size
                else -> failed("reshape to size $size")
            }
            if (size != -1) known *= dims[axis]
        }
        if (inferred >= 0) {
            if (known == 0L || x.count % known != 0L) failed("reshape of ${x.shape} to ${shape.toList()}")
            dims[inferred] = (x.count / known).toInt()
        }
        if (MLTensor.elementCount(dims) != x.count) failed("reshape of ${x.shape} to ${shape.toList()}")
        return x.with(dims)
    }

    private fun transpose(x: MLTensor, perm: IntArray): MLTensor {
        val rank = x.rank
        val axes = perm.map { if (it < 0) it + rank else it }
        if (axes.size != rank || axes.sorted() != (0 until rank).toList()) failed("transpose by ${perm.toList()}")
        val strides = strides(x.dims)
        val dims = IntArray(rank) { x.dims[axes[it]] }
        return gather(x, dims) { index ->
            var flat = 0
            for (j in 0 until rank) flat += index[j] * strides[axes[j]]
            flat
        }
    }

    private fun expandDims(x: MLTensor, axes: IntArray): MLTensor {
        val rank = x.rank + axes.size
        val inserted = axes.map { if (it < 0) it + rank else it }.toSet()
        if (inserted.size != axes.size || inserted.any { it !in 0 until rank }) failed("expand_dims at ${axes.toList()}")
        var source = 0
        val dims = IntArray(rank) { if (it in inserted) 1 else x.dims[source++] }
        return x.with(dims)
    }

    private fun squeeze(x: MLTensor, axes: IntArray?): MLTensor {
        val removed = axes?.map { if (it < 0) it + x.rank else it }?.toSet()
            ?: x.dims.indices.filter { x.dims[it] == 1 }.toSet()
        if (removed.any { it !in 0 until x.rank || x.dims[it] != 1 }) failed("squeeze of ${x.shape} at ${axes?.toList()}")
        return x.with(x.dims.indices.filter { it !in removed }.map { x.dims[it] }.toIntArray())
    }

    private fun concat(values: List<MLTensor>, axis: Int): MLTensor {
        val first = values.firstOrNull() ?: failed("concat of nothing")
        val rank = first.rank
        val along = if (axis < 0) axis + rank else axis
        if (along !in 0 until rank) failed("concat along $axis of rank $rank")
        values.forEach { value ->
            if (value.rank != rank || value.isFloat != first.isFloat ||
                (0 until rank).any { it != along && value.dims[it] != first.dims[it] }
            ) {
                failed("concat of ${values.map { it.shape }} along $axis")
            }
        }
        val dims = first.dims.copyOf().also { dims -> dims[along] = values.sumOf { it.dims[along] } }
        val outer = first.dims.take(along).fold(1) { a, b -> a * b }
        val inner = first.dims.drop(along + 1).fold(1) { a, b -> a * b }
        if (first.isFloat) {
            val out = FloatArray(MLTensor.elementCount(dims))
            var position = 0
            for (o in 0 until outer) {
                for (value in values) {
                    val run = value.dims[along] * inner
                    System.arraycopy(value.floats!!, o * run, out, position, run)
                    position += run
                }
            }
            return MLTensor(first.dataType, dims, floats = out)
        }
        val out = IntArray(MLTensor.elementCount(dims))
        var position = 0
        for (o in 0 until outer) {
            for (value in values) {
                val run = value.dims[along] * inner
                System.arraycopy(value.ints ?: failed("concat of ${value.dataType}"), o * run, out, position, run)
                position += run
            }
        }
        return MLTensor(first.dataType, dims, ints = out)
    }

    // MARK: - Arithmetic

    /** An elementwise op over two float tensors, broadcast as numpy broadcasts. */
    private fun binary(context: Context, operation: (Float, Float) -> Float): MLProgram.Kernel = with(context) {
        val x = input("x")
        val y = input("y")
        MLProgram.Kernel { env ->
            val a = x.resolve(env)
            val b = y.resolve(env)
            val left = a.floats ?: failed("${op.type} of ${a.dataType}")
            val right = b.floats ?: failed("${op.type} of ${b.dataType}")
            val rank = max(a.rank, b.rank)
            val dims = IntArray(rank)
            val leftStrides = IntArray(rank)
            val rightStrides = IntArray(rank)
            val aStrides = strides(a.dims)
            val bStrides = strides(b.dims)
            for (axis in 0 until rank) {
                val i = axis - (rank - a.rank)
                val j = axis - (rank - b.rank)
                val da = if (i >= 0) a.dims[i] else 1
                val db = if (j >= 0) b.dims[j] else 1
                if (da != db && da != 1 && db != 1) failed("${op.type} of ${a.shape} and ${b.shape}")
                dims[axis] = if (da == 1) db else da
                leftStrides[axis] = if (i >= 0 && da != 1) aStrides[i] else 0
                rightStrides[axis] = if (j >= 0 && db != 1) bStrides[j] else 0
            }
            val out = FloatArray(MLTensor.elementCount(dims))
            forEachIndex(dims) { index, flat ->
                var l = 0
                var r = 0
                for (axis in 0 until rank) {
                    l += index[axis] * leftStrides[axis]
                    r += index[axis] * rightStrides[axis]
                }
                out[flat] = operation(left[l], right[r])
            }
            MLTensor(a.dataType, dims, floats = out)
        }
    }

    private inline fun elementwise(x: MLTensor, transform: (Float) -> Float): MLTensor {
        val values = x.floats ?: failed("elementwise op of ${x.dataType}")
        return MLTensor(x.dataType, x.dims, floats = FloatArray(values.size) { transform(values[it]) })
    }

    /**
     * `avg_pool` over `x` of shape `[N, C, *spatial]` with `pad_type = "valid"` (or custom padding of zero, the same
     * thing): each output is the mean of the input under its kernel window, output size `(D - K) / S + 1`.
     */
    private fun avgPool(context: Context): MLProgram.Kernel = with(context) {
        val x = input("x")
        val kernel = requiredInts("kernel_sizes")
        val steps = ints("strides") ?: IntArray(kernel.size) { 1 }
        val padType = string("pad_type") ?: unsupportedValue("pad_type", null)
        val pad = ints("pad")
        if (padType != "valid" && !(padType == "custom" && pad?.all { it == 0 } == true)) {
            unsupportedValue("pad_type", padType)
        }
        if (bool("ceil_mode") == true) unsupportedValue("ceil_mode", true)
        if (steps.size != kernel.size || kernel.any { it < 1 } || steps.any { it < 1 }) {
            unsupportedValue("kernel_sizes/strides", "${kernel.toList()}/${steps.toList()}")
        }
        MLProgram.Kernel { env ->
            val value = x.resolve(env)
            val input = value.floats ?: failed("avg_pool of ${value.dataType}")
            val spatial = kernel.size
            if (value.rank != spatial + 2) failed("avg_pool of rank ${value.rank} with ${spatial}D kernel")
            val inDims = value.dims.copyOfRange(2, value.rank)
            val outDims = IntArray(spatial) { (inDims[it] - kernel[it]) / steps[it] + 1 }
            if (outDims.any { it < 1 } || (0 until spatial).any { inDims[it] < kernel[it] }) {
                failed("avg_pool of ${value.shape} by ${kernel.toList()}")
            }
            val channels = value.dims[0] * value.dims[1]
            val inPlane = MLTensor.elementCount(inDims)
            val outPlane = MLTensor.elementCount(outDims)
            val inStrides = strides(inDims)
            val window = MLTensor.elementCount(kernel)
            val out = FloatArray(channels * outPlane)
            for (plane in 0 until channels) {
                forEachIndex(outDims) { position, flat ->
                    var origin = plane * inPlane
                    for (axis in 0 until spatial) origin += position[axis] * steps[axis] * inStrides[axis]
                    var sum = 0.0
                    forEachIndex(kernel) { offset, _ ->
                        var at = origin
                        for (axis in 0 until spatial) at += offset[axis] * inStrides[axis]
                        sum += input[at]
                    }
                    out[plane * outPlane + flat] = (sum / window).toFloat()
                }
            }
            MLTensor(value.dataType, value.dims.copyOfRange(0, 2) + outDims, floats = out)
        }
    }

    /** `linear`: `x · weightᵀ + bias` over the last axis of `x`, `weight` of shape `[out, in]`. */
    private fun linear(x: MLTensor, weight: MLTensor, bias: MLTensor?): MLTensor {
        val input = x.floats ?: failed("linear of ${x.dataType}")
        val w = weight.floats ?: failed("linear weight of ${weight.dataType}")
        if (x.rank < 1 || weight.rank != 2 || weight.dims[1] != x.dims.last()) {
            failed("linear of ${x.shape} by ${weight.shape}")
        }
        val outputs = weight.dims[0]
        val width = weight.dims[1]
        val b = bias?.let {
            if (it.rank != 1 || it.dims[0] != outputs) failed("linear bias ${it.shape}")
            it.floats ?: failed("linear bias of ${it.dataType}")
        }
        val rows = x.count / width
        val out = FloatArray(rows * outputs)
        for (row in 0 until rows) {
            for (o in 0 until outputs) {
                var sum = 0.0
                for (k in 0 until width) sum += input[row * width + k].toDouble() * w[o * width + k]
                out[row * outputs + o] = (sum + (b?.get(o) ?: 0f)).toFloat()
            }
        }
        return MLTensor(x.dataType, x.dims.copyOfRange(0, x.rank - 1) + outputs, floats = out)
    }

    /** `softmax` along [axis], shifted by the maximum so `exp` can't overflow. */
    private fun softmax(x: MLTensor, axis: Int): MLTensor {
        val input = x.floats ?: failed("softmax of ${x.dataType}")
        val along = if (axis < 0) axis + x.rank else axis
        if (along !in 0 until x.rank) failed("softmax along $axis of rank ${x.rank}")
        val length = x.dims[along]
        val inner = x.dims.drop(along + 1).fold(1) { a, b -> a * b }
        val outer = x.count / max(1, length * inner)
        val out = FloatArray(input.size)
        for (o in 0 until outer) {
            for (i in 0 until inner) {
                val base = o * length * inner + i
                var largest = Double.NEGATIVE_INFINITY
                for (k in 0 until length) largest = max(largest, input[base + k * inner].toDouble())
                var total = 0.0
                for (k in 0 until length) total += exp(input[base + k * inner] - largest)
                for (k in 0 until length) out[base + k * inner] = (exp(input[base + k * inner] - largest) / total).toFloat()
            }
        }
        return MLTensor(x.dataType, x.dims, floats = out)
    }

    // MARK: - Indexing

    /** Row-major strides of [dims]. */
    private fun strides(dims: IntArray): IntArray {
        val strides = IntArray(dims.size)
        var stride = 1
        for (axis in dims.indices.reversed()) {
            strides[axis] = stride
            stride *= dims[axis]
        }
        return strides
    }

    /** Calls [action] with each multi-index of [dims] in row-major order, and its position in that order. */
    private inline fun forEachIndex(dims: IntArray, action: (index: IntArray, flat: Int) -> Unit) {
        val count = MLTensor.elementCount(dims)
        if (count == 0) return
        val index = IntArray(dims.size)
        for (flat in 0 until count) {
            action(index, flat)
            var axis = dims.size - 1
            while (axis >= 0) {
                if (++index[axis] < dims[axis]) break
                index[axis] = 0
                axis--
            }
        }
    }

    /** A tensor of shape [dims] whose element at each index is [x]'s at [source]`(index)`. */
    private inline fun gather(x: MLTensor, dims: IntArray, source: (IntArray) -> Int): MLTensor {
        val count = MLTensor.elementCount(dims)
        x.floats?.let { values ->
            val out = FloatArray(count)
            forEachIndex(dims) { index, flat -> out[flat] = values[source(index)] }
            return MLTensor(x.dataType, dims, floats = out)
        }
        x.ints?.let { values ->
            val out = IntArray(count)
            forEachIndex(dims) { index, flat -> out[flat] = values[source(index)] }
            return MLTensor(x.dataType, dims, ints = out)
        }
        failed("gather of ${x.dataType}")
    }
}
