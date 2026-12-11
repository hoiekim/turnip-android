package com.hoiekim.turnip.processing

import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import com.hoiekim.turnip.foundation.AppDirectories
import com.hoiekim.turnip.foundation.AppEnvironment
import com.hoiekim.turnip.foundation.CGSize
import com.hoiekim.turnip.foundation.TimeInterval
import com.hoiekim.turnip.foundation.TurnipJson
import com.hoiekim.turnip.foundation.TurnipLog
import com.hoiekim.turnip.foundation.sha256Hex
import com.hoiekim.turnip.livepose.*
import com.hoiekim.turnip.pose.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import java.io.File
import java.io.IOException
import java.net.URI
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/**
 * The pose of every video Turnip has scored, kept on the device until the app is deleted (`docs/DESIGN.md` § "Pose
 * archive"): what an analysis scored from the file, and what the camera scored live while recording a take.
 * Analyzing a video again — after backing out of its clip list without saving, or days later — reads the frames
 * already scored instead of running the pose model over the file a second time.
 *
 * One entry per video, by its `MediaAsset.localIdentifier`: the frames in [PoseFrameStore]'s own file format, and
 * beside them what reusing them takes — the spacing they were scored at, the size their keypoints are normalized
 * against, the pose model that scored them, and the fingerprint of the file they were scored from ([Fingerprint]),
 * so an entry for a video edited in the gallery since is passed over. An entry holds whatever was scored, the whole
 * video or part of it: Processing scores only what it misses ([PoseBackfill]), and keeps the merged take in its
 * place.
 *
 * In `AppDirectories.applicationSupport`, which the system never purges and which is `noBackupFilesDir`, so it is
 * out of device backups: it can always be scored again from the video.
 */
data class VideoPoseArchive(
    /** Null when the app has no Application Support directory, and nothing is kept. */
    val directory: File?,
) {
    /**
     * What tells one version of a video's file from another: its exact length, and a coarse picture of three of its
     * frames ([averageHash]). An edit saved in the gallery changes one or the other — a trim the length; a crop, a
     * rotation or a revert the pictures — and then its old entry reads as none and the video is scored afresh. So
     * does an edit to colour alone, whose pose would have been the same: only scoring it again costs anything.
     */
    @Serializable
    data class Fingerprint(
        /** The file's length in seconds, the container's own figure. */
        val duration: TimeInterval,
        /** [averageHash] of the frames at a quarter, half and three quarters of the length. */
        val frameHashes: List<ULong>,
    ) {
        /** Whether [other] was read off the same file. The length is the same to the millisecond; the pictures, to
         * [hashTolerance] bits. */
        fun matches(other: Fingerprint): Boolean = abs(duration - other.duration) < 0.001 &&
            frameHashes.size == other.frameHashes.size &&
            frameHashes.zip(other.frameHashes).all { (a, b) -> (a xor b).countOneBits() <= hashTolerance }

        /**
         * A picture as 8-bit grey levels (0 black … 255 white), row by row from the top: what [averageHash] reads. A
         * decoded frame becomes one at the platform boundary ([of]), so the hash itself is plain arithmetic.
         */
        class GrayImage(val width: Int, val height: Int, val pixels: IntArray)

        companion object {
            /** The bits two hashes of one file may differ by: another Android can scale a frame down a little
             * differently. A different picture differs by far more. */
            const val hashTolerance = 6

            /**
             * Read off [asset]'s file; null when it has no length or a frame won't decode, and then nothing is kept
             * for it or reused. Decodes the three frames with `MediaMetadataRetriever`, scaled down to at most
             * 64 × 64 and upright, as iOS's `AVAssetImageGenerator` does.
             */
            suspend fun of(asset: URI): Fingerprint? = withContext(Dispatchers.IO) {
                try {
                    val context = AppEnvironment.appContext
                    val duration = MediaVideoAssetLoader.durationMicroseconds(context, asset)?.let { it / 1e6 }
                    if (duration == null || !duration.isFinite() || duration <= 0) return@withContext null
                    val retriever = MediaMetadataRetriever()
                    try {
                        retriever.setDataSource(context, MediaVideoAssetLoader.uri(asset))
                        val hashes = mutableListOf<ULong>()
                        for (fraction in listOf(0.25, 0.5, 0.75)) {
                            val time = (duration * fraction * 1e6).roundToLong()
                            // The exact frame, as `CLOSEST` decodes it, is the same frame on every read.
                            val frame = retriever.getScaledFrameAtTime(
                                time, MediaMetadataRetriever.OPTION_CLOSEST, FRAME_SIDE, FRAME_SIDE,
                            ) ?: return@withContext null
                            val hash = averageHash(grayImage(frame)) ?: return@withContext null
                            frame.recycle()
                            hashes += hash
                        }
                        Fingerprint(duration, hashes)
                    } finally {
                        retriever.release()
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    null
                }
            }

            /**
             * [image] drawn grey at 8 × 8, one bit per pixel brighter than their mean, the first row's leftmost pixel
             * in the lowest bit. An image of another size is first averaged down (or up) onto the 8 × 8 grid, each
             * cell the mean of the source area it covers. Null for an image with no pixels.
             */
            fun averageHash(image: GrayImage): ULong? {
                val side = HASH_SIDE
                if (image.width <= 0 || image.height <= 0 || image.pixels.size < image.width * image.height) {
                    return null
                }
                val pixels = resampled(image, side)
                val mean = pixels.sum() / pixels.size
                var hash = 0uL
                for ((index, value) in pixels.withIndex()) {
                    if (value > mean) {
                        hash = hash or (1uL shl index)
                    }
                }
                return hash
            }

            /** [image] averaged onto a `side` × `side` grid: each cell is the area-weighted mean of the pixels under
             * it, rounded to a grey level. */
            private fun resampled(image: GrayImage, side: Int): IntArray {
                if (image.width == side && image.height == side) return image.pixels.copyOf(side * side)
                val cellWidth = image.width.toDouble() / side
                val cellHeight = image.height.toDouble() / side
                return IntArray(side * side) { index ->
                    val x0 = (index % side) * cellWidth
                    val y0 = (index / side) * cellHeight
                    val x1 = x0 + cellWidth
                    val y1 = y0 + cellHeight
                    var total = 0.0
                    var area = 0.0
                    var y = y0.toInt()
                    while (y < y1 && y < image.height) {
                        val coverY = min(y1, y + 1.0) - max(y0, y.toDouble())
                        var x = x0.toInt()
                        while (x < x1 && x < image.width) {
                            val cover = (min(x1, x + 1.0) - max(x0, x.toDouble())) * coverY
                            if (cover > 0) {
                                total += image.pixels[y * image.width + x] * cover
                                area += cover
                            }
                            x++
                        }
                        y++
                    }
                    if (area > 0) (total / area).roundToInt() else 0
                }
            }

            private const val HASH_SIDE = 8
            private const val FRAME_SIDE = 64
        }
    }

    /** Written beside each entry's frames, last, so an entry whose frames are being replaced has none and reads as
     * no entry. */
    @Serializable
    private data class Metadata(
        val version: Int,
        val poseModel: String,
        val interval: TimeInterval,
        val renderedWidth: Double,
        val renderedHeight: Double,
        val fingerprint: Fingerprint,
    )

    /**
     * Keeps [pose] as the video [assetIdentifier]'s, replacing what was kept for it before. [fingerprint] is the
     * file the pose was scored from. A pose with no frames is not kept. Best effort: a failure is logged, and leaves
     * the video with no entry.
     */
    fun keep(pose: PartialPoseFrames, assetIdentifier: String, fingerprint: Fingerprint) {
        val directory = directory ?: return
        if (pose.store.isEmpty) return
        val files = entryFiles(assetIdentifier, directory)
        val incoming = File(files.frames.path + ".incoming")
        try {
            if (!directory.isDirectory && !directory.mkdirs()) throw IOException("Couldn't create $directory")
            incoming.delete()
            pose.store.copyFile(incoming)
            // The old entry stops being one before its frames go, and the new one becomes one only once its frames
            // are in place: a crash between leaves the video with none.
            files.metadata.delete()
            files.frames.delete()
            if (!incoming.renameTo(files.frames)) throw IOException("Couldn't move the frames into place")
            val metadata = Metadata(
                version = VERSION, poseModel = poseModel, interval = pose.interval,
                renderedWidth = pose.renderedPixelSize.width, renderedHeight = pose.renderedPixelSize.height,
                fingerprint = fingerprint,
            )
            writeAtomically(files.metadata, TurnipJson.encodeToString(Metadata.serializer(), metadata))
        } catch (e: Exception) {
            incoming.delete()
            logger.error("Keeping a pose failed: ${e.message}", e)
        }
    }

    /**
     * The pose kept for [assetIdentifier], as a partial Processing scores the rest of, in a store of its own: the
     * entry stays whatever the run does with it. Null when nothing is kept for the video, the entry can't be read,
     * was kept the old way or by another pose model, or was scored from a file [fingerprint] no longer matches.
     */
    fun pose(assetIdentifier: String, fingerprint: Fingerprint): PartialPoseFrames? {
        val directory = directory ?: return null
        val files = entryFiles(assetIdentifier, directory)
        val metadata = try {
            TurnipJson.decodeFromString(Metadata.serializer(), files.metadata.readText())
        } catch (e: Exception) {
            return null
        }
        if (metadata.version != VERSION || metadata.poseModel != poseModel ||
            !metadata.fingerprint.matches(fingerprint)
        ) {
            return null
        }
        val store = try {
            PoseFrameStore(files.frames)
        } catch (e: Exception) {
            return null
        }
        if (store.isEmpty) return null
        return PartialPoseFrames(
            store = store, interval = metadata.interval,
            renderedPixelSize = CGSize(metadata.renderedWidth, metadata.renderedHeight),
        )
    }

    private class EntryFiles(val frames: File, val metadata: File)

    /** An entry's two files, named by a hash of the identifier, which may carry characters a file name can't. */
    private fun entryFiles(assetIdentifier: String, directory: File): EntryFiles {
        val name = assetIdentifier.sha256Hex()
        return EntryFiles(File(directory, "$name.tpos"), File(directory, "$name.json"))
    }

    private fun writeAtomically(file: File, text: String) {
        val partial = File(file.path + ".partial")
        partial.writeText(text)
        if (!partial.renameTo(file)) {
            partial.delete()
            throw IOException("Couldn't write $file")
        }
    }

    companion object {
        val shared: VideoPoseArchive by lazy { VideoPoseArchive(File(AppDirectories.applicationSupport, "VideoPoses")) }

        /**
         * Bumped when what an entry means changes in a way [poseModel] and the frames' own format version
         * ([PoseFrameStore]) don't already say, such as a new normalization of the keypoints.
         */
        private const val VERSION = 1

        /** The pose model, and the input size it ran at, that every entry kept now was scored by: one scored by
         * another reads as none. */
        private val poseModel = "movenet-multipose-lightning-${MoveNetMultiPoseModel.inputLongSide}"

        private val logger = TurnipLog("VideoPoseArchive")

        /**
         * [bitmap] as grey levels at 8 × 8: scaled down with filtering, then Rec. 601 luma per pixel, the grey a
         * device-gray context draws.
         */
        internal fun grayImage(bitmap: Bitmap): Fingerprint.GrayImage {
            val side = 8
            val scaled = Bitmap.createScaledBitmap(bitmap, side, side, true)
            val argb = IntArray(side * side)
            scaled.getPixels(argb, 0, side, 0, 0, side, side)
            if (scaled !== bitmap) scaled.recycle()
            val levels = IntArray(argb.size) { index ->
                val color = argb[index]
                val red = (color shr 16) and 0xFF
                val green = (color shr 8) and 0xFF
                val blue = color and 0xFF
                (0.299 * red + 0.587 * green + 0.114 * blue).roundToInt().coerceIn(0, 255)
            }
            return Fingerprint.GrayImage(side, side, levels)
        }
    }
}
