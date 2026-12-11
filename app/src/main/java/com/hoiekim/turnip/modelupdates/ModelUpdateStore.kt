package com.hoiekim.turnip.modelupdates

import com.hoiekim.turnip.foundation.*
import kotlinx.serialization.Serializable
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * On-disk home for the OTA trick-detection model. The app's update check stages models here (see
 * [ModelUpdateLifecycle]); `TrickModelLoader` loads one once per launch and reports whether it loaded. Pose detection
 * never comes through here: MoveNet is always the bundled file.
 *
 * Two slots, so a new model never costs the one that works (`MODEL_CONTRACT.md` §4):
 * - **active**: the model that last loaded.
 * - **pending**: a model staged since, not yet loaded. The loader tries it first. If it loads, it becomes active and
 *   the old active model is deleted ([markLoaded]). If it doesn't, it is deleted and the active model loads instead
 *   ([discard]).
 *
 * Layout inside [baseURL] ([production]'s Application Support directory in the app, a temp dir in tests):
 * - `<version>.mlpackage.zip`: a model's artifact, the bytes the farm served.
 * - `<version>.manifest.json`: the manifest it arrived with, as served.
 * - `staged-models.json`: `{ "active": "<version>", "pending": "<version>" }`, either absent when its slot is empty,
 *   written atomically *after* the files it names, so a crash between the two leaves it naming complete files.
 *
 * After each write of `staged-models.json`, everything else in the directory that isn't one of its two models' files
 * is deleted: a replaced pending model, the active model a newer one succeeded, and any file the record doesn't name,
 * such as a crash's leftovers. The versions are persisted, not cached, because a staged model waits for the next
 * launch, and the next launch's store has to read them back.
 *
 * Every write takes one process-wide lock: the update check and the loader each write through their own store over
 * the same directory, and an interleaved stage and promotion could otherwise lose a slot and sweep away a model still
 * in use.
 */
data class ModelUpdateStore(
    /**
     * Directory holding the models and their record. Not created until the first stage: a store that never stages
     * anything leaves no trace.
     */
    val baseURL: File,
) {
    /** A model in the store. */
    data class StagedModel(
        val version: ModelVersion,
        /** The artifact as downloaded: the export's zip holding `TrickDetector.mlpackage`. */
        val artifactURL: File,
        /**
         * The manifest the artifact arrived with, exactly as the farm served it, kept for its `vocabulary`,
         * `output_desc` and `name_metrics`.
         */
        val manifestURL: File,
    ) {
        internal constructor(version: ModelVersion, directory: File) : this(
            version,
            File(directory, "${version.rawValue}.mlpackage.zip"),
            File(directory, "${version.rawValue}.manifest.json"),
        )
    }

    /** The model that last loaded, or `null` when none has, or its artifact is missing. */
    fun activeModel(): StagedModel? = model(readableRecord()?.active)

    /**
     * The model staged since the active one, waiting to be loaded, or `null` when there is none or its artifact is
     * missing.
     */
    fun pendingModel(): StagedModel? = model(readableRecord()?.pending)

    /**
     * Stages a verified artifact as the pending model, replacing any pending model before it. The active model stays
     * until the new one loads.
     *
     * Staging the active model's own version restores its files and leaves nothing pending. The update check never
     * does: it skips a manifest that names the active model.
     */
    fun stage(artifact: ByteArray, manifest: ModelUpdateManifest) {
        validate(manifest.version)
        lock.withLock {
            if (!baseURL.isDirectory && !baseURL.mkdirs()) throw IOException("Couldn't create $baseURL")
            val staged = StagedModel(manifest.version, baseURL)
            writeAtomically(staged.artifactURL, artifact)
            writeAtomically(staged.manifestURL, manifest.json)
            // An unreadable record (corrupt, or of another schema) must not wedge the store, since a throwing read here
            // could never heal: it counts as nothing staged, and the sweep clears what it named.
            val record = readableRecord() ?: Record()
            write(record.copy(pending = if (record.active == manifest.version) null else manifest.version))
        }
    }

    /**
     * Makes the pending model [version] the active one, once it has loaded, and deletes the model it succeeds. A no-op
     * when [version] is no longer pending: an update staged a newer model while it loaded, and that one waits for the
     * next launch, with the active model still kept.
     *
     * Best-effort, like [discard]: a failed write leaves the slots as they were, and the next launch loads the same
     * pending model and tries again.
     */
    fun markLoaded(version: ModelVersion) {
        lock.withLock {
            val record = readableRecord() ?: return
            if (record.pending != version) return
            try {
                write(Record(active = version, pending = null))
            } catch (_: Exception) {
                // The slots stay as they were; the next launch tries the same pending model again.
            }
        }
    }

    /**
     * Deletes the pending model [version], which didn't load, so the active model stays the one in use. A no-op when
     * [version] is no longer pending.
     */
    fun discard(version: ModelVersion) {
        lock.withLock {
            val record = readableRecord() ?: return
            if (record.pending != version) return
            try {
                write(record.copy(pending = null))
            } catch (_: Exception) {
                // Best-effort: the next launch discards it again.
            }
        }
    }

    private val recordURL: File get() = File(baseURL, RECORD_FILE_NAME)

    private fun model(version: ModelVersion?): StagedModel? {
        val staged = StagedModel(version ?: return null, baseURL)
        return if (staged.artifactURL.exists()) staged else null
    }

    private fun readableRecord(): Record? = try {
        TurnipJson.decodeFromString(Record.serializer(), recordURL.readText())
    } catch (_: Exception) {
        null
    }

    /**
     * Writes the record, then sweeps the directory down to it. The sweep is best-effort: the slots are already right,
     * and a file it misses goes on the next write.
     */
    private fun write(record: Record) {
        writeAtomically(recordURL, TurnipJson.encodeToString(Record.serializer(), record).toByteArray())
        val kept = listOfNotNull(record.active, record.pending).flatMap { version ->
            val staged = StagedModel(version, baseURL)
            listOf(staged.artifactURL.name, staged.manifestURL.name)
        }.toSet() + RECORD_FILE_NAME
        for (name in baseURL.list().orEmpty()) {
            if (name !in kept) File(baseURL, name).deleteRecursively()
        }
    }

    /** Foundation's `.atomic` write: the bytes go to a file beside [file], which then replaces it in one rename. */
    private fun writeAtomically(file: File, bytes: ByteArray) {
        val temporary = File(file.parentFile, ".${file.name}.${UUID.randomUUID()}.tmp")
        try {
            temporary.writeBytes(bytes)
            Files.move(
                temporary.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING,
            )
        } finally {
            temporary.delete()
        }
    }

    companion object {
        private const val RECORD_FILE_NAME = "staged-models.json"

        private val lock = ReentrantLock()

        /**
         * The characters a version may hold, since it names the store's files: ASCII only (`[A-Za-z0-9._-]`), spelled
         * out so a Unicode letter or digit that passes for one (Cyrillic `м`) doesn't.
         */
        private const val VERSION_ALLOWED_CHARACTERS =
            "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789._-"

        /**
         * Throws [ModelUpdateError.InvalidManifest] for a version that can't name a file here: an empty one, one with a
         * character outside the allowlist (a slash, a lookalike), or one with a leading dot, which would hide the
         * file. The service checks it before any download, and [stage] before any write.
         */
        fun validate(version: ModelVersion) {
            val raw = version.rawValue
            if (raw.isEmpty() || raw.startsWith(".") || !raw.all { it in VERSION_ALLOWED_CHARACTERS }) {
                throw ModelUpdateError.InvalidManifest
            }
        }

        /**
         * The store the app wires: `<Application Support>/ModelUpdates` (`noBackupFilesDir`, outside backups). The
         * directory is not created until the first stage — a device that never receives an update leaves no trace on
         * disk. `null` before the app has installed its context, which the lifecycle hook treats as nothing to do.
         */
        val production: ModelUpdateStore?
            get() = try {
                ModelUpdateStore(File(AppDirectories.applicationSupport, "ModelUpdates"))
            } catch (_: IllegalStateException) {
                null
            }
    }
}

/** The persisted slots; serializable so the store stays a thin file wrapper with no bespoke format to drift. */
@Serializable
private data class Record(val active: ModelVersion? = null, val pending: ModelVersion? = null)
