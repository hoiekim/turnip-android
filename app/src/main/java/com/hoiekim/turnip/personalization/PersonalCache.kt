package com.hoiekim.turnip.personalization

import com.hoiekim.turnip.foundation.AppDirectories
import com.hoiekim.turnip.foundation.TurnipJson
import com.hoiekim.turnip.foundation.TurnipLog
import kotlinx.serialization.Serializable
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * What the personal layer has derived under one model version (`docs/PERSONALIZATION_DESIGN.md` §7): each clip's
 * embedding, each stored pose's band segments, and how far the rebuild has come. Prototypes, the band segments'
 * labels, the keep layer's parameters and both gates are left out because they read the library's current names,
 * clips and trashed proposals, which change after a save, and take milliseconds to work out again.
 */
@Serializable
data class PersonalCache(
    val schemaVersion: Int = currentSchemaVersion,
    val modelVersion: String,
    /** By clip ID. */
    val clips: Map<String, ClipEmbedding> = emptyMap(),
    /** By pose ID: every band segment of the model's run over the pose. */
    val bandSegments: Map<String, List<BandSegment>> = emptyMap(),
    /**
     * The stored poses the model has run over since this version activated, so an interrupted rebuild picks up where
     * it stopped.
     */
    val rebuiltPoseIDs: Set<String> = emptySet(),
    /** Whether the library's poses have all been through this version. Until then the layer is off. */
    val isRebuilt: Boolean = false,
) {
    companion object {
        const val currentSchemaVersion = 2
    }
}

/**
 * The cache's one file in `Caches/` (the app's `cacheDir`): out of backups, and the system may evict it, since the
 * rebuild can make it again from the library. Unreadable reads as absent, for the same reason.
 */
data class PersonalCacheStore(val fileURL: File?) {
    fun load(): PersonalCache? {
        val file = fileURL ?: return null
        val cache = try {
            TurnipJson.decodeFromString(PersonalCache.serializer(), file.readText())
        } catch (_: Exception) {
            return null
        }
        return cache.takeIf { it.schemaVersion == PersonalCache.currentSchemaVersion }
    }

    fun save(cache: PersonalCache) {
        val file = fileURL ?: return
        try {
            val data = TurnipJson.encodeToString(PersonalCache.serializer(), cache)
            val directory = checkNotNull(file.absoluteFile.parentFile)
            directory.mkdirs()
            // Written beside the file and moved over it, so a reader never sees half of it (`.atomic` on iOS).
            val partial = File.createTempFile(file.name, ".tmp", directory)
            try {
                partial.writeText(data)
                Files.move(
                    partial.toPath(),
                    file.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE,
                )
            } finally {
                partial.delete()
            }
        } catch (error: Exception) {
            logger.error("Personal cache write failed: ${error.message}")
        }
    }

    fun delete() {
        val file = fileURL ?: return
        if (!file.exists()) return
        if (!file.delete()) {
            logger.error("Personal cache delete failed: ${file.name}")
        }
    }

    companion object {
        private val logger = TurnipLog("Personalization")

        /** `Caches/Personalization/personal-cache.json`; `null` before the app's directories are known. */
        val defaultFileURL: File?
            get() = try {
                AppDirectories.caches.resolve("Personalization").resolve("personal-cache.json")
            } catch (_: IllegalStateException) {
                null
            }
    }
}
