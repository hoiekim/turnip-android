package com.hoiekim.turnip.trickmodel

/**
 * A tensor as [MLProgram] takes, passes between its ops and returns them: a shape and its elements in row-major
 * order, `MLMultiArray`'s counterpart. Float tensors (fp16 and fp32 alike) keep their values as float32, an fp16
 * tensor's already rounded to binary16; int32 and bool tensors keep ints (a bool as 0 or 1); a string tensor is the
 * scalar parameter some ops take (`cast`'s `dtype`, `avg_pool`'s `pad_type`).
 */
class MLTensor internal constructor(
    val dataType: DataType,
    internal val dims: IntArray,
    internal val floats: FloatArray? = null,
    internal val ints: IntArray? = null,
    internal val strings: List<String>? = null,
) {
    enum class DataType { float16, float32, int32, bool, string }

    val shape: List<Int> get() = dims.toList()

    val rank: Int get() = dims.size

    /** The number of elements; 1 for a scalar. */
    val count: Int get() = elementCount(dims)

    internal val isFloat: Boolean get() = floats != null

    /** The elements as floats, row-major: a copy of a float tensor's, or an int tensor's widened. */
    fun floatValues(): FloatArray = floats?.copyOf()
        ?: ints?.let { values -> FloatArray(values.size) { values[it].toFloat() } }
        ?: throw TrickModelError.UnexpectedOutput

    /** The same elements under another shape or type tag; the caller has checked the element count. */
    internal fun with(dims: IntArray, dataType: DataType = this.dataType): MLTensor =
        MLTensor(dataType, dims, floats, ints, strings)

    companion object {
        /** A float32 tensor of [shape] holding [values], row-major. */
        fun float32(shape: List<Int>, values: FloatArray): MLTensor {
            val dims = shape.toIntArray()
            require(elementCount(dims) == values.size) { "${values.size} values for shape $shape" }
            return MLTensor(DataType.float32, dims, floats = values)
        }

        internal fun elementCount(dims: IntArray): Int {
            var count = 1L
            for (dim in dims) {
                count *= dim
                if (count > Int.MAX_VALUE) throw TrickModelError.UnexpectedOutput
            }
            return count.toInt()
        }
    }
}
