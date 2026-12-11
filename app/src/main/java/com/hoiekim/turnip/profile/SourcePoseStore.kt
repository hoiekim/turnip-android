package com.hoiekim.turnip.profile

import com.hoiekim.turnip.contribution.ContributionPose
import com.hoiekim.turnip.foundation.TurnipLog
import com.hoiekim.turnip.foundation.hexString
import com.hoiekim.turnip.foundation.sha256
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * The pose the clip library keeps (`docs/PROFILE_DESIGN.md` §2.2): each one a gzipped TKP1 file in a `poses/`
 * directory beside the library file, so the library's own file, rewritten whole on every change, stays small. Once
 * the original is gone from the gallery these files are the only copy, so they live with the library in
 * [com.hoiekim.turnip.foundation.AppDirectories.applicationSupport], which is never evicted.
 *
 * A file is named by the hash of the pose it holds. Two clips of one person share a file without anything tracking
 * that, and a second analysis of the same video can't overwrite the pose an earlier clip was cut from, which a
 * person's ID alone couldn't promise: it only means something inside one analysis.
 */
data class SourcePoseStore(
    /** `null` when the app has no Application Support directory, and nothing is kept. */
    val directory: File?,
) {
    /**
     * Writes [pose] unless it is already here, and returns the ID its clips name. `null` when it couldn't be written.
     */
    fun store(pose: ContributionPose): String? {
        // VideoIdentity.sha256Hex on iOS: the lowercase hex SHA-256 of the blob.
        val id = pose.tkp1.sha256().hexString()
        val directory = directory ?: return null
        val file = fileURL(id) ?: return null
        val blob = pose.gzippedTKP1 ?: return null
        if (file.exists()) return id
        return try {
            Files.createDirectories(directory.toPath())
            writeAtomically(file, blob)
            id
        } catch (error: IOException) {
            logger.error("Pose write failed: ${error.message}", error)
            null
        }
    }

    /** The stored pose, or `null` when it is missing or unreadable. */
    fun pose(id: String): ContributionPose? {
        val file = fileURL(id) ?: return null
        val blob = try {
            file.readBytes()
        } catch (_: IOException) {
            return null
        }
        return ContributionPose.gzippedTKP1(blob)
    }

    fun remove(id: String) {
        val file = fileURL(id) ?: return
        if (!file.exists()) return
        try {
            Files.delete(file.toPath())
        } catch (error: IOException) {
            logger.error("Pose delete failed: ${error.message}", error)
        }
    }

    private fun fileURL(id: String): File? = directory?.resolve("$id.tkp1.gz")

    companion object {
        private val logger = TurnipLog("ClipLibrary")

        /** The store in the `poses/` directory beside the library file at [fileURL]. */
        fun besideLibraryFile(fileURL: File?): SourcePoseStore =
            SourcePoseStore(directory = fileURL?.absoluteFile?.parentFile?.resolve("poses"))

        /** Data's `.atomic` write: a sibling file moved over the destination in one step. */
        private fun writeAtomically(file: File, bytes: ByteArray) {
            val temporary = File(file.parentFile, ".${file.name}.${System.nanoTime()}.tmp")
            try {
                temporary.writeBytes(bytes)
                Files.move(
                    temporary.toPath(),
                    file.toPath(),
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING,
                )
            } finally {
                temporary.delete()
            }
        }
    }
}
