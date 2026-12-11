package com.hoiekim.turnip.trickmodel

import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.util.zip.CRC32

/**
 * Unpacks the trick model's artifact: a zip of `TrickDetector.mlpackage` whose entries are stored, not compressed, as
 * turnip-ml's export writes it (`MODEL_CONTRACT.md` §2). A stored archive needs no inflater: each entry's bytes sit in
 * the file as they are. The bytes are a model the app will run, so anything this reader doesn't expect fails the whole
 * extraction rather than being skipped: a compressed or encrypted entry, ZIP64, a size or checksum that doesn't add
 * up, or a path that would land outside the destination. (`java.util.zip` would unpack more than this allows, so the
 * reader stays the same strict one the iOS app has.)
 */
object StoredZipArchive {
    sealed class Failure(message: String) : Exception(message) {
        data object Malformed : Failure("malformed")

        data class UnsupportedEntry(val value: String) : Failure("unsupportedEntry($value)")

        data class UnsafePath(val value: String) : Failure("unsafePath($value)")

        data class ChecksumMismatch(val value: String) : Failure("checksumMismatch($value)")
    }

    private const val END_OF_CENTRAL_DIRECTORY_SIGNATURE = 0x0605_4b50L
    private const val CENTRAL_DIRECTORY_SIGNATURE = 0x0201_4b50L
    private const val LOCAL_HEADER_SIGNATURE = 0x0403_4b50L
    private const val END_OF_CENTRAL_DIRECTORY_SIZE = 22
    private const val CENTRAL_DIRECTORY_HEADER_SIZE = 46
    private const val LOCAL_HEADER_SIZE = 30
    private const val UINT16_MAX = 0xFFFF
    private const val UINT32_MAX = 0xFFFF_FFFFL

    /**
     * Writes every file entry of [archive] under [directory], creating the folders its paths name; the export's zip
     * lists files only, never their folders.
     */
    fun extract(archive: ByteArray, directory: File) {
        val end = endOfCentralDirectory(archive)
        val entryCount = read16(archive, end + 10)
        val directoryOffset = read32(archive, end + 16)
        if (entryCount == UINT16_MAX || directoryOffset == UINT32_MAX) throw Failure.UnsupportedEntry("ZIP64")
        var offset = directoryOffset
        repeat(entryCount) {
            offset = extractEntry(offset, archive, directory)
        }
    }

    /**
     * The offset of the end-of-central-directory record, searched backwards from the end of the file past a trailing
     * comment of any length.
     */
    private fun endOfCentralDirectory(bytes: ByteArray): Long {
        var offset = (bytes.size - END_OF_CENTRAL_DIRECTORY_SIZE).toLong()
        val lowest = maxOf(0L, offset - UINT16_MAX)
        while (offset >= lowest) {
            if (read32(bytes, offset) == END_OF_CENTRAL_DIRECTORY_SIGNATURE) return offset
            offset -= 1
        }
        throw Failure.Malformed
    }

    /** Extracts the entry whose central-directory header starts at [offset] and returns the offset of the next one. */
    private fun extractEntry(offset: Long, bytes: ByteArray, directory: File): Long {
        if (read32(bytes, offset) != CENTRAL_DIRECTORY_SIGNATURE) throw Failure.Malformed
        val flags = read16(bytes, offset + 8)
        val method = read16(bytes, offset + 10)
        val crc = read32(bytes, offset + 16)
        val compressedSize = read32(bytes, offset + 20)
        val size = read32(bytes, offset + 24)
        val nameLength = read16(bytes, offset + 28)
        val extraLength = read16(bytes, offset + 30)
        val commentLength = read16(bytes, offset + 32)
        val localOffset = read32(bytes, offset + 42)
        val nameStart = offset + CENTRAL_DIRECTORY_HEADER_SIZE
        val name = string(bytes, nameStart, nameLength)

        // Bit 0 is encryption. Method 0 is stored; anything else is compressed.
        if (flags and 1 != 0 || method != 0 || compressedSize != size) throw Failure.UnsupportedEntry(name)
        val components = safeComponents(name)
        val next = nameStart + nameLength + extraLength + commentLength
        if (name.endsWith("/")) return next

        if (read32(bytes, localOffset) != LOCAL_HEADER_SIGNATURE) throw Failure.Malformed
        val localNameLength = read16(bytes, localOffset + 26)
        val localExtraLength = read16(bytes, localOffset + 28)
        val dataStart = localOffset + LOCAL_HEADER_SIZE + localNameLength + localExtraLength
        if (dataStart + size > bytes.size) throw Failure.Malformed
        val start = dataStart.toInt()
        val count = size.toInt()
        val computed = CRC32().apply { update(bytes, start, count) }.value
        if (computed != crc) throw Failure.ChecksumMismatch(name)

        val destination = components.fold(directory) { parent, component -> File(parent, component) }
        val parent = destination.parentFile
        if (parent != null && !parent.isDirectory && !parent.mkdirs()) throw IOException("Couldn't create $parent")
        destination.writeBytes(bytes.copyOfRange(start, start + count))
        return next
    }

    /**
     * The entry's path components, refusing any name that could resolve outside the destination: an absolute path, a
     * `.` or `..` component, an empty component, or a backslash, which some unzippers read as a separator.
     */
    private fun safeComponents(name: String): List<String> {
        val path = if (name.endsWith("/")) name.dropLast(1) else name
        val components = path.split("/")
        val safe = path.isNotEmpty() && !path.contains("\\") &&
            components.all { it.isNotEmpty() && it != "." && it != ".." }
        if (!safe) throw Failure.UnsafePath(name)
        return components
    }

    private fun string(bytes: ByteArray, start: Long, count: Int): String {
        if (start < 0 || start + count > bytes.size) throw Failure.Malformed
        val decoder = Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        return try {
            decoder.decode(ByteBuffer.wrap(bytes, start.toInt(), count)).toString()
        } catch (_: CharacterCodingException) {
            throw Failure.Malformed
        }
    }

    private fun read16(bytes: ByteArray, offset: Long): Int = read(bytes, offset, 2).toInt()

    private fun read32(bytes: ByteArray, offset: Long): Long = read(bytes, offset, 4)

    /** A little-endian unsigned integer of [size] bytes at [offset]. */
    private fun read(bytes: ByteArray, offset: Long, size: Int): Long {
        if (offset < 0 || offset + size > bytes.size) throw Failure.Malformed
        var value = 0L
        for (i in 0 until size) value = value or ((bytes[(offset + i).toInt()].toLong() and 0xff) shl (i * 8))
        return value
    }
}
