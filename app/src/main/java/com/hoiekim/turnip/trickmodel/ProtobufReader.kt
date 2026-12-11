package com.hoiekim.turnip.trickmodel

/**
 * Reads protobuf's wire format, as much of it as the Core ML spec (`model.mlmodel`) needs: varints, fixed 32- and
 * 64-bit values, length-delimited fields (strings, bytes, nested messages, packed repeated scalars), and skipping
 * whatever a reader doesn't ask for. The app has no protobuf dependency, and the spec's few messages don't call for
 * one: [MLProgramSpec] reads them field by field.
 *
 * A reader covers `bytes[position, limit)`; [message] hands out a reader over one nested message. Anything that
 * runs past its bounds, or a deprecated group, is [Malformed].
 */
internal class ProtobufReader(
    private val bytes: ByteArray,
    private var position: Int = 0,
    private val limit: Int = bytes.size,
) {
    class Malformed(message: String) : Exception(message)

    val isAtEnd: Boolean get() = position >= limit

    /**
     * Calls [action] with each field of the message in turn. A field the action doesn't read is skipped, so a reader
     * only names the fields it wants, as generated code ignores unknown ones.
     */
    inline fun forEachField(action: (Field) -> Unit) {
        while (!isAtEnd) {
            val tag = readVarint()
            val number = (tag ushr 3).toInt()
            val wireType = (tag and 7).toInt()
            if (number <= 0) throw Malformed("field number $number")
            val field = Field(number, wireType)
            action(field)
            if (!field.consumed) skip(wireType)
        }
    }

    /** One field of the message being read; read it at most once, by the accessor its type calls for. */
    inner class Field(val number: Int, val wireType: Int) {
        var consumed = false
            private set

        private fun take(expected: Int) {
            if (consumed) throw Malformed("field $number read twice")
            if (wireType != expected) throw Malformed("field $number has wire type $wireType, expected $expected")
            consumed = true
        }

        fun varint(): Long {
            take(VARINT)
            return readVarint()
        }

        /** An `int32` or enum: a varint whose low 32 bits are the value (negatives are sign-extended to 64). */
        fun int32(): Int = varint().toInt()

        fun bool(): Boolean = varint() != 0L

        fun float(): Float {
            take(FIXED32)
            return Float.fromBits(readFixed32())
        }

        fun double(): Double {
            take(FIXED64)
            return Double.fromBits(readFixed64())
        }

        fun bytes(): ByteArray {
            take(LENGTH_DELIMITED)
            val length = readLength()
            return bytes.copyOfRange(position, position + length).also { position += length }
        }

        fun string(): String = bytes().decodeToString()

        fun message(): ProtobufReader {
            take(LENGTH_DELIMITED)
            val length = readLength()
            return ProtobufReader(bytes, position, position + length).also { position += length }
        }

        /** A repeated `float`, packed or not: appends this field's values to [into]. */
        fun floats(into: MutableList<Float>) {
            if (wireType == FIXED32) {
                into += float()
                return
            }
            val packed = message()
            while (!packed.isAtEnd) into += Float.fromBits(packed.readFixed32())
        }

        /** A repeated `double`, packed or not. */
        fun doubles(into: MutableList<Double>) {
            if (wireType == FIXED64) {
                into += double()
                return
            }
            val packed = message()
            while (!packed.isAtEnd) into += Double.fromBits(packed.readFixed64())
        }

        /** A repeated varint field (`int32`, `int64`, `uint64`, `bool`), packed or not. */
        fun varints(into: MutableList<Long>) {
            if (wireType == VARINT) {
                into += varint()
                return
            }
            val packed = message()
            while (!packed.isAtEnd) into += packed.readVarint()
        }
    }

    fun readVarint(): Long {
        var result = 0L
        var shift = 0
        while (true) {
            if (position >= limit) throw Malformed("varint runs past the end")
            val byte = bytes[position++].toInt()
            if (shift < 64) result = result or ((byte and 0x7f).toLong() shl shift)
            if (byte and 0x80 == 0) return result
            shift += 7
            if (shift >= 70) throw Malformed("varint longer than ten bytes")
        }
    }

    fun readFixed32(): Int {
        require(4)
        var value = 0
        for (i in 0 until 4) value = value or ((bytes[position + i].toInt() and 0xff) shl (8 * i))
        position += 4
        return value
    }

    fun readFixed64(): Long {
        require(8)
        var value = 0L
        for (i in 0 until 8) value = value or ((bytes[position + i].toLong() and 0xff) shl (8 * i))
        position += 8
        return value
    }

    fun skip(wireType: Int) {
        when (wireType) {
            VARINT -> readVarint()
            FIXED64 -> require(8).also { position += 8 }
            LENGTH_DELIMITED -> readLength().also { position += it }
            FIXED32 -> require(4).also { position += 4 }
            else -> throw Malformed("wire type $wireType")
        }
    }

    private fun readLength(): Int {
        val length = readVarint()
        if (length < 0 || length > limit - position) throw Malformed("length $length runs past the end")
        return length.toInt()
    }

    private fun require(count: Int) {
        if (count > limit - position) throw Malformed("value runs past the end")
    }

    companion object {
        const val VARINT = 0
        const val FIXED64 = 1
        const val LENGTH_DELIMITED = 2
        const val FIXED32 = 5
    }
}
