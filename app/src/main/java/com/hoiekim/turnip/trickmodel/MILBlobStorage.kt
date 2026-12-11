package com.hoiekim.turnip.trickmodel

/**
 * The weights file of an ML Program package (`Data/com.apple.CoreML/weights/weight.bin`), in MIL's blob storage
 * format as coremltools writes it: a 64-byte header (the blob count, then the format version, 2), and per blob a
 * 64-byte metadata record that a const op's `blobFileValue.offset` points at: the `0xDEADBEEF` sentinel, the blob's
 * data type, its size in bytes, and the offset of its data from the start of the file. Everything is little-endian.
 *
 * [blob] reads one blob as the floats a const op declares; any record that doesn't check out (a missing sentinel, a
 * type other than the declared one, data past the end of the file) is [Malformed].
 */
internal class MILBlobStorage(private val bytes: ByteArray) {
    class Malformed(message: String) : Exception(message)

    init {
        if (bytes.size < HEADER_SIZE) throw Malformed("weights file shorter than its header")
        val version = int32(4)
        if (version != 2) throw Malformed("blob storage version $version")
    }

    /** The blob whose metadata sits at [offset], as [count] values of MIL type [dataType] widened to float. */
    fun floats(offset: Long, dataType: Int, count: Int): FloatArray {
        val data = data(offset, dataType, count)
        return when (dataType) {
            MLModelSpec.FLOAT32 -> FloatArray(count) { Float.fromBits(int32(data + 4L * it)) }
            MLModelSpec.FLOAT16 -> FloatArray(count) { Float16.toFloat(uint16(data + 2L * it)) }
            else -> throw Malformed("blob of MIL type $dataType read as floats")
        }
    }

    /** The blob whose metadata sits at [offset], as [count] int32 values. */
    fun ints(offset: Long, count: Int): IntArray {
        val data = data(offset, MLModelSpec.INT32, count)
        return IntArray(count) { int32(data + 4L * it) }
    }

    /** Checks the metadata at [offset] against what the const op declares, and returns where its data starts. */
    private fun data(offset: Long, dataType: Int, count: Int): Long {
        if (offset < HEADER_SIZE || offset + METADATA_SIZE > bytes.size) throw Malformed("blob metadata at $offset")
        if (int32(offset) != SENTINEL) throw Malformed("no sentinel at $offset")
        val blobType = int32(offset + 4)
        val expected = BLOB_TYPES[dataType] ?: throw Malformed("MIL type $dataType has no blob type")
        if (blobType != expected) throw Malformed("blob type $blobType where MIL type $dataType is declared")
        val size = int64(offset + 8)
        val data = int64(offset + 16)
        val width = if (dataType == MLModelSpec.FLOAT16) 2L else 4L
        if (size != width * count) throw Malformed("blob of $size bytes for $count values")
        if (data < 0 || data > bytes.size - size) throw Malformed("blob data past the end of the file")
        return data
    }

    private fun uint16(at: Long): Int {
        val i = at.toInt()
        return (bytes[i].toInt() and 0xff) or ((bytes[i + 1].toInt() and 0xff) shl 8)
    }

    private fun int32(at: Long): Int {
        val i = at.toInt()
        var value = 0
        for (k in 0 until 4) value = value or ((bytes[i + k].toInt() and 0xff) shl (8 * k))
        return value
    }

    private fun int64(at: Long): Long {
        val i = at.toInt()
        var value = 0L
        for (k in 0 until 8) value = value or ((bytes[i + k].toLong() and 0xff) shl (8 * k))
        return value
    }

    private companion object {
        const val HEADER_SIZE = 64
        const val METADATA_SIZE = 64
        const val SENTINEL = 0xDEADBEEF.toInt()

        /** MIL data type → the blob format's `BlobDataType`: Float16 = 1, Float32 = 2, Int32 = 14. */
        val BLOB_TYPES = mapOf(MLModelSpec.FLOAT16 to 1, MLModelSpec.FLOAT32 to 2, MLModelSpec.INT32 to 14)
    }
}
