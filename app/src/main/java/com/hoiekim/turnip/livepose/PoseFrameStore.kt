package com.hoiekim.turnip.livepose

import com.hoiekim.turnip.foundation.AppDirectories
import com.hoiekim.turnip.foundation.uuidString
import com.hoiekim.turnip.pose.DetectedPerson
import com.hoiekim.turnip.pose.MultiPoseFrame
import com.hoiekim.turnip.trickdetection.NormalizedRect
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.lang.ref.PhantomReference
import java.lang.ref.ReferenceQueue
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Collections
import java.util.UUID

/**
 * A disk-backed, append-only store for packed pose frames, written as the live drain scores them and read back when
 * the take is detected or backfilled. A recording session scores a frame every 100 ms for as long as it runs, so
 * keeping every rich frame in memory grows without bound (~1.8 KB per frame with one person, ~65 MB/hour at
 * 10 samples/s). The store keeps at most one 64 KB write buffer in memory; the frames live in a temp file until a
 * consumer loads them.
 *
 * Lifecycle: appends happen only while the drain runs; reads happen only after the drain has finished and flushed.
 * [discard] deletes the file on the paths the owner controls; once the store is unreachable a cleaner deletes it as a
 * safety net (Swift's `deinit`), so an abandoned recording leaves nothing behind either.
 *
 * The file is device-local, never read by another process, with little-endian values. It is not only scratch: the
 * pose archive keeps copies ([copyFile], `VideoPoseArchive`) that later versions of the app read back, so any change
 * to the layout below must bump [RecordCoder.VERSION], which turns every older copy into one that doesn't parse — and
 * is scored again — rather than one misread. Format: 8-byte header (magic "TPOS", version 1), then records:
 * frameIndex Int64, timestamp Double bits, person count UInt32, then per person score Float, box 4× Float, keypoint
 * count UInt32, keypoints 3× Float each. The same bytes the iOS app writes.
 *
 * Equality is identity (Swift's `Hashable` by `ObjectIdentifier`), which a Kotlin class has by default.
 */
class PoseFrameStore() {
    /**
     * The scratch file. Unique per store; under the temporary directory so it is swept at launch if the app is
     * killed before cleanup runs.
     */
    val fileURL: File = AppDirectories.temporary.resolve("$temporaryFilenamePrefix${UUID.randomUUID().uuidString}.bin")

    /**
     * Bytes buffered in memory, awaiting flush. Never more than the flush threshold — this is the bound the drain
     * relies on, and the property the tests assert.
     */
    val bufferedByteCount: Int
        get() = synchronized(state) { state.buffer.size() }

    val count: Int
        get() = synchronized(state) { state.count }

    val isEmpty: Boolean get() = count == 0

    private val state = StoreState()

    init {
        ScratchFileCleaner.register(this, fileURL, state)
    }

    /**
     * A store prefilled with frames — for tests and for `PartialPoseFrames(frames:)` — the same bytes the drain
     * would have written for them.
     */
    constructor(frames: List<MultiPoseFrame>) : this() {
        for (frame in frames) {
            append(frame)
        }
        flush()
    }

    /**
     * A store over a copy of [url], a file [copyFile] wrote: the store owns the copy and deletes it as it would its
     * own frames, so [url] itself is left alone (`VideoPoseArchive` reads its entries this way). Throws when the file
     * can't be copied or a record in it doesn't parse.
     */
    constructor(url: File) : this() {
        if (fileURL.exists()) throw IOException("$fileURL already exists")
        url.copyTo(fileURL)
        var read = 0
        RecordReader(fileURL).use { reader ->
            while (reader.next() != null) {
                read += 1
            }
        }
        synchronized(state) {
            state.count = read
            state.fileExists = true
        }
    }

    /**
     * Writes the frames, flushed first, to a new file at [url] in this store's own format: what the copying
     * constructor reads back. Throws on a store with nothing in it, or one discarded.
     */
    fun copyFile(url: File) {
        flush()
        if (!synchronized(state) { state.fileExists && !state.discarded }) throw PoseFrameStoreError.Discarded
        if (url.exists()) throw IOException("$url already exists")
        fileURL.copyTo(url)
    }

    /**
     * Packs one frame and buffers it, flushing to the file at 64 KB. A failure surfaces to the drain, which reports
     * it the same way it reports an inference failure.
     */
    fun append(frame: MultiPoseFrame) {
        synchronized(state) {
            if (state.discarded) throw PoseFrameStoreError.Discarded
            if (state.count == 0 && state.buffer.size() == 0) {
                appendFileHeader(state.buffer)
            }
            RecordCoder.encode(PackedPoseFrame(frame), state.buffer)
            state.count += 1
            if (state.buffer.size() >= FLUSH_THRESHOLD) {
                flushLocked()
            }
        }
    }

    /**
     * Writes the buffered bytes to the file. Called automatically at 64 KB and by the drain before it hands the
     * outcome over — a store that was never flushed is missing its tail.
     */
    fun flush() {
        synchronized(state) { flushLocked() }
    }

    /**
     * The stored frames in timestamp order, unpacked. Loads the whole file: call once and keep the list — the file is
     * read again on every call. Throws when the file cannot be read; an empty store (nothing ever appended) returns
     * an empty list without touching the disk.
     */
    fun loadAll(): List<MultiPoseFrame> {
        if (!synchronized(state) { state.fileExists }) return emptyList()
        val frames = ArrayList<MultiPoseFrame>(count)
        RecordReader(fileURL).use { reader ->
            while (true) {
                val packed = reader.next() ?: break
                frames.add(packed.unpack())
            }
        }
        return frames
    }

    /**
     * The stored frames in timestamp order, unpacked one record at a time as the sequence is consumed — the file is
     * never read whole. A fresh file stream is opened per iteration, so the sequence can be iterated more than once.
     * A record that fails to parse ends the sequence: the file is only ever written by this store, so a short read
     * means the file was truncated. Consume on the coroutine that created the sequence.
     */
    fun frames(): Sequence<MultiPoseFrame> = Sequence { FrameIterator(fileURL) }

    /** Deletes the file. Idempotent; safe to call after the frames were loaded. */
    fun discard() {
        synchronized(state) {
            if (state.discarded) return
            state.discarded = true
            state.buffer.reset()
            fileURL.delete()
        }
    }

    private fun flushLocked() {
        if (state.buffer.size() == 0) return
        if (!state.fileExists) {
            fileURL.parentFile?.mkdirs()
            fileURL.createNewFile()
            state.fileExists = true
        }
        FileOutputStream(fileURL, true).use { state.buffer.writeTo(it) }
        state.buffer.reset()
    }

    private fun appendFileHeader(data: ByteArrayOutputStream) {
        data.writeUInt32(RecordCoder.MAGIC)
        data.writeUInt32(RecordCoder.VERSION)
    }

    companion object {
        /**
         * Filename prefix for the scratch files. A bare UUID would be indistinguishable from every other temp file;
         * the prefix lets the launch sweep recognize files this store created — and only those.
         */
        const val temporaryFilenamePrefix: String = "turnip-live-pose-"

        private const val FLUSH_THRESHOLD = 64 * 1024
    }
}

/** A store's mutable state, guarded by its own monitor. Shared with the cleaner, which must not reach the store. */
private class StoreState {
    val buffer = ByteArrayOutputStream()
    var count = 0
    var fileExists = false
    var discarded = false
}

sealed class PoseFrameStoreError(message: String) : Exception(message) {
    /** An append or read after the store was discarded. */
    data object Discarded : PoseFrameStoreError("The pose frame store was discarded")

    /** A short or implausible record in the file. */
    data object Corrupt : PoseFrameStoreError("The pose frame store's file is corrupt")
}

/**
 * The on-disk record format. Encoding appends little-endian values; decoding reads exact byte counts and rejects
 * short reads and implausible counts.
 */
private object RecordCoder {
    const val MAGIC: Long = 0x5450_4F53 // "TPOS"
    const val VERSION: Long = 1
    const val HEADER_BYTE_COUNT = 8
    const val RECORD_HEADER_BYTE_COUNT = 20
    const val PERSON_HEADER_BYTE_COUNT = 24

    /** Sanity bound for a record: production frames carry 17 joints; anything above this is a corrupt file. */
    const val MAX_KEYPOINTS_PER_PERSON = 64

    fun encode(frame: PackedPoseFrame, data: ByteArrayOutputStream) {
        data.writeInt64(frame.frameIndex.toLong())
        data.writeInt64(frame.timestamp.toRawBits())
        data.writeUInt32(frame.people.size.toLong())
        for (person in frame.people) {
            data.writeFloat(person.score)
            data.writeFloat(person.box.minX)
            data.writeFloat(person.box.maxX)
            data.writeFloat(person.box.minY)
            data.writeFloat(person.box.maxY)
            data.writeUInt32((person.keypoints.size / 3).toLong())
            for (value in person.keypoints) {
                data.writeFloat(value)
            }
        }
    }
}

/**
 * Reads one record at a time from the store file. [next] returns null at a clean end and throws on a short or
 * implausible record.
 */
private class RecordReader(file: File) : AutoCloseable {
    private val input: InputStream = BufferedInputStream(FileInputStream(file))
    private var checkedHeader = false

    fun next(): PackedPoseFrame? {
        if (!checkedHeader) {
            checkedHeader = true
            val header = readExactly(RecordCoder.HEADER_BYTE_COUNT)
            if (header.isEmpty()) return null
            if (header.size != RecordCoder.HEADER_BYTE_COUNT ||
                header.uint32(0) != RecordCoder.MAGIC ||
                header.uint32(4) != RecordCoder.VERSION
            ) {
                throw PoseFrameStoreError.Corrupt
            }
        }
        val recordHeader = readExactly(RecordCoder.RECORD_HEADER_BYTE_COUNT)
        if (recordHeader.isEmpty()) return null
        if (recordHeader.size != RecordCoder.RECORD_HEADER_BYTE_COUNT) throw PoseFrameStoreError.Corrupt
        val personCount = recordHeader.uint32(16)
        if (personCount > DetectedPerson.maximumCount) throw PoseFrameStoreError.Corrupt
        val frameIndex = recordHeader.int64(0)
        val timestampBits = recordHeader.int64(8)
        val people = ArrayList<PackedPosePerson>(personCount.toInt())
        repeat(personCount.toInt()) {
            people.add(nextPerson())
        }
        return PackedPoseFrame(
            frameIndex = frameIndex.toInt(),
            timestamp = Double.fromBits(timestampBits),
            people = people,
        )
    }

    /** One person: score, box, keypoint count, then the keypoint floats. */
    private fun nextPerson(): PackedPosePerson {
        val personHeader = readExactly(RecordCoder.PERSON_HEADER_BYTE_COUNT)
        if (personHeader.size != RecordCoder.PERSON_HEADER_BYTE_COUNT) throw PoseFrameStoreError.Corrupt
        val keypointCount = personHeader.uint32(20)
        if (keypointCount > RecordCoder.MAX_KEYPOINTS_PER_PERSON) throw PoseFrameStoreError.Corrupt
        val keypointByteCount = keypointCount.toInt() * 3 * Float.SIZE_BYTES
        val keypointBytes = readExactly(keypointByteCount)
        if (keypointBytes.size != keypointByteCount) throw PoseFrameStoreError.Corrupt
        val keypoints = ArrayList<Float>(keypointCount.toInt() * 3)
        for (offset in 0 until keypointByteCount step Float.SIZE_BYTES) {
            keypoints.add(keypointBytes.float(offset))
        }
        return PackedPosePerson(
            score = personHeader.float(0),
            box = NormalizedRect(
                minX = personHeader.float(4),
                maxX = personHeader.float(8),
                minY = personHeader.float(12),
                maxY = personHeader.float(16),
            ),
            keypoints = keypoints,
        )
    }

    /** Up to [count] bytes: fewer only at the end of the file. */
    private fun readExactly(count: Int): ByteArray {
        val data = ByteArray(count)
        var filled = 0
        while (filled < count) {
            val read = input.read(data, filled, count - filled)
            if (read <= 0) break
            filled += read
        }
        return if (filled == count) data else data.copyOf(filled)
    }

    override fun close() {
        input.close()
    }
}

/**
 * The lazy sequence's iterator: opens its own file stream, so each iteration reads the file from the start. A parse
 * failure, or a file that is gone, ends the sequence.
 */
private class FrameIterator(file: File) : Iterator<MultiPoseFrame> {
    private var reader: RecordReader? = try {
        RecordReader(file)
    } catch (_: IOException) {
        null
    }
    private var pending: MultiPoseFrame? = null

    override fun hasNext(): Boolean {
        if (pending != null) return true
        val current = reader ?: return false
        pending = try {
            current.next()?.unpack()
        } catch (_: Exception) {
            null
        }
        if (pending == null) {
            current.close()
            reader = null
        }
        return pending != null
    }

    override fun next(): MultiPoseFrame {
        if (!hasNext()) throw NoSuchElementException()
        val frame = pending!!
        pending = null
        return frame
    }
}

/**
 * Deletes a store's scratch file once the store itself is unreachable and was never discarded: Swift's `deinit`
 * safety net. `java.lang.ref.Cleaner` needs API 33, so this is the same thing by hand — a phantom reference per
 * store and one daemon thread that waits on their queue. What it holds of a store is its file and its state, never
 * the store.
 */
private object ScratchFileCleaner {
    private class StoreReference(
        store: PoseFrameStore,
        queue: ReferenceQueue<PoseFrameStore>,
        val file: File,
        val state: StoreState,
    ) : PhantomReference<PoseFrameStore>(store, queue)

    private val queue = ReferenceQueue<PoseFrameStore>()

    /** Keeps each reference reachable until it is enqueued; a collected reference is never enqueued. */
    private val live: MutableSet<StoreReference> = Collections.synchronizedSet(HashSet())

    init {
        Thread({
            while (true) {
                val reference = try {
                    queue.remove() as StoreReference
                } catch (_: InterruptedException) {
                    continue
                }
                live.remove(reference)
                val discarded = synchronized(reference.state) { reference.state.discarded }
                if (!discarded) reference.file.delete()
            }
        }, "turnip-pose-frame-store-cleaner").apply {
            isDaemon = true
            start()
        }
    }

    fun register(store: PoseFrameStore, file: File, state: StoreState) {
        live.add(StoreReference(store, queue, file, state))
    }
}

private fun ByteArrayOutputStream.writeUInt32(value: Long) {
    write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(value.toInt()).array())
}

private fun ByteArrayOutputStream.writeInt64(value: Long) {
    write(ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(value).array())
}

private fun ByteArrayOutputStream.writeFloat(value: Float) {
    writeUInt32(value.toRawBits().toLong())
}

private fun ByteArray.uint32(offset: Int): Long =
    ByteBuffer.wrap(this, offset, 4).order(ByteOrder.LITTLE_ENDIAN).int.toLong() and 0xFFFF_FFFFL

private fun ByteArray.int64(offset: Int): Long = ByteBuffer.wrap(this, offset, 8).order(ByteOrder.LITTLE_ENDIAN).long

private fun ByteArray.float(offset: Int): Float = Float.fromBits(uint32(offset).toInt())
