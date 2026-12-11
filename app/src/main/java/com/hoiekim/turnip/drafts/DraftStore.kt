package com.hoiekim.turnip.drafts

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.hoiekim.turnip.cliplist.MediaClipAssetReader
import com.hoiekim.turnip.foundation.AppDirectories
import com.hoiekim.turnip.foundation.AppEnvironment
import com.hoiekim.turnip.foundation.TimeInterval
import com.hoiekim.turnip.foundation.TurnipJson
import com.hoiekim.turnip.foundation.TurnipLog
import com.hoiekim.turnip.foundation.uuidString
import com.hoiekim.turnip.processing.PartialPoseFrames
import com.hoiekim.turnip.processing.VideoPoseArchive
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.Instant
import java.util.UUID

/**
 * Every draft on the device ([Draft], `docs/UIUX.md` § "Drafts"), each in a folder of its own under
 * `Application Support/Drafts/` (`AppDirectories.applicationSupport`, out of device backups, `docs/PRIVACY.md`):
 * the take as `take.mov`, the draft's state as `draft.json`, the analysis its clips were cut from as
 * `analysis.json`, and the pose scored of the take in a pose archive of its own (`Pose/`), which Processing reads
 * and adds to as it does the shared one for a video in the gallery.
 *
 * A draft is kept for a day after it was recorded ([Draft.lifetime]), and goes when it is finished or deleted.
 * Nothing runs in the background, so an expired draft goes the next time the app starts or comes to the
 * foreground; one open on screen waits until its screen closes.
 *
 * Main-thread state, as the iOS store is `@MainActor`: its methods are called from the main thread (or a test's
 * single thread), and only the writes of an analysis or a live pose run off it, on [writeScope].
 */
class DraftStore(
    /** `null` when the app has no storage for drafts: then no draft can be made, and a take goes to the gallery. */
    private val directory: File?,
    private val now: () -> Instant = Instant::now,
    /** The take's length in seconds, `AVURLAsset(url:).load(.duration)`'s counterpart; `null` when unreadable. */
    private val readDuration: suspend (File) -> TimeInterval? = { MediaClipAssetReader().duration(it.toURI()) },
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
    private val writeScope: CoroutineScope = AppEnvironment.appScope,
) {
    /**
     * The drafts Home's Drafts row shows, the most recently recorded first: none expired, finished or deleted.
     */
    var drafts: List<Draft> by mutableStateOf(emptyList())
        private set

    /** Every draft read or written, finished ones included until they go. */
    private val all = LinkedHashMap<UUID, Draft>()

    /** The drafts open on Home's cover, which expiry passes over until they close. */
    private val openIDs = mutableSetOf<UUID>()
    private var publishIsScheduled = false

    /**
     * Each draft's latest write off the main thread (its analysis, or what the camera scored live), which waits for
     * the one before it. A read of either waits for it, and a removed draft's folder goes only after it, so no
     * write lands in a folder already gone.
     */
    private val writes = mutableMapOf<UUID, Job>()

    init {
        load()
    }

    // Reading

    fun draft(id: UUID): Draft? = all[id]

    /** The take's file. */
    fun videoURL(id: UUID): File? = folder(id)?.resolve("take.mov")

    /**
     * The pose archive of the draft's own, in its folder: Processing reads what the camera scored live from it and
     * keeps what an analysis scores in it, and it goes with the draft.
     */
    fun poseArchive(id: UUID): VideoPoseArchive = VideoPoseArchive(folder(id)?.resolve("Pose"))

    /**
     * The analysis the draft's clips were cut from, read off the main thread once any write of it still going has
     * landed; `null` when none was kept or it can't be read.
     */
    suspend fun analysis(id: UUID): DraftAnalysis? {
        val file = folder(id)?.resolve("analysis.json") ?: return null
        writesLanded(id)
        return withContext(Dispatchers.IO) {
            try {
                TurnipJson.decodeFromString(DraftAnalysis.serializer(), file.readText())
            } catch (_: Exception) {
                null
            }
        }
    }

    // Writing

    /**
     * Makes a draft of a take that just stopped recording, moving its file in from wherever the camera wrote it.
     * The move and a first write of the draft happen together, with nothing to wait on between them, so from the
     * moment the take leaves where the camera wrote it a kill leaves it on Home's Drafts row. Its length is read
     * after, and the draft written again.
     */
    suspend fun create(source: File): Draft {
        val directory = directory ?: throw DraftStoreError.NoStorage
        val stoppedAt = now().asDate()
        var draft = Draft(id = UUID.randomUUID(), recordedAt = stoppedAt, duration = 0.0)
        val folder = directory.resolve(draft.id.uuidString)
        val take = folder.resolve("take.mov")
        withContext(Dispatchers.IO) {
            Files.createDirectories(folder.toPath())
            try {
                Files.move(source.toPath(), take.toPath())
            } catch (e: IOException) {
                folder.deleteRecursively()
                throw e
            }
        }
        try {
            write(draft)
        } catch (e: Exception) {
            // The take goes back where it was, for the caller to save to the gallery instead. Should it not move,
            // it stays in the folder rather than going with it.
            val movedBack = try {
                Files.move(take.toPath(), source.toPath())
                true
            } catch (_: IOException) {
                false
            }
            if (movedBack) folder.deleteRecursively()
            throw e
        }
        all[draft.id] = draft
        val seconds = readDuration(take) ?: 0.0
        if (seconds.isFinite() && seconds > 0 && all[draft.id] != null) {
            val recordedAt = stoppedAt.addingTimeInterval(-seconds).asDate()
            draft = Draft(id = draft.id, recordedAt = recordedAt, duration = seconds)
            all[draft.id] = draft
            try {
                write(draft)
            } catch (_: Exception) {
                // The first write stands, recorded at the stop.
            }
        }
        publish()
        return draft
    }

    /**
     * Keeps [analysis] with the draft, written off the main thread: a long take's pose is megabytes. Best effort:
     * a draft whose analysis is lost reopens on Processing, as one never analyzed does, where "Clip it" brings
     * back its clips.
     */
    fun saveAnalysis(analysis: DraftAnalysis, id: UUID) {
        if (all[id] == null) return
        val file = folder(id)?.resolve("analysis.json") ?: return
        enqueueWrite(id) {
            try {
                writeAtomically(file, TurnipJson.encodeToString(DraftAnalysis.serializer(), analysis))
            } catch (e: Exception) {
                logger.error("Keeping a draft's analysis failed: ${e.message}", e)
            }
        }
    }

    /**
     * Keeps what the camera scored live of the take in the draft's pose archive, off the main thread, as the
     * shared archive keeps it for a take in the gallery: analyzing the draft reuses it.
     */
    fun keepLivePose(pose: PartialPoseFrames, draft: Draft) {
        if (all[draft.id] == null) return
        val file = videoURL(draft.id) ?: return
        val archive = poseArchive(draft.id)
        val identifier = draft.assetIdentifier
        enqueueWrite(draft.id) {
            val fingerprint = VideoPoseArchive.Fingerprint.of(file.toURI())
            if (fingerprint != null) archive.keep(pose, identifier, fingerprint)
        }
    }

    /**
     * Copies the pose kept with the draft into the shared archive under the gallery identifier its take landed as,
     * so analyzing the video from the gallery later reuses it. Waits for the draft's own pose to be kept first.
     */
    suspend fun archivePose(id: UUID, assetIdentifier: String, shared: VideoPoseArchive = VideoPoseArchive.shared) {
        writesLanded(id)
        val draft = all[id] ?: return
        val file = videoURL(id) ?: return
        val archive = poseArchive(id)
        val draftIdentifier = draft.assetIdentifier
        withContext(Dispatchers.IO) {
            val fingerprint = VideoPoseArchive.Fingerprint.of(file.toURI()) ?: return@withContext
            val pose = archive.pose(draftIdentifier, fingerprint) ?: return@withContext
            shared.keep(pose, assetIdentifier, fingerprint)
            pose.store.discard()
        }
    }

    /**
     * Changes the draft and writes it at once: a kill a moment later keeps the change. A draft already gone is
     * left gone. The Drafts row hears of it a moment later ([schedulePublish]): a clip list writes its draft as the
     * list is made.
     */
    fun update(id: UUID, change: (Draft) -> Draft) {
        val draft = all[id] ?: return
        val changed = change(draft)
        if (changed == draft) return
        all[id] = changed
        try {
            write(changed)
        } catch (e: Exception) {
            logger.error("Writing a draft failed: ${e.message}", e)
        }
        schedulePublish()
    }

    /**
     * Marks the draft done with — saved, or deleted by the user — so it leaves the Drafts row at once and its
     * files go when its screen closes ([close]), or now when none is open on it.
     */
    fun finish(id: UUID) {
        update(id) { it.copy(isFinished = true) }
        if (id in openIDs) {
            publish()
        } else {
            remove(id)
        }
    }

    /** The draft is on screen: expiry waits for it. */
    fun open(id: UUID) {
        openIDs.add(id)
    }

    /** The draft's screen has closed: a finished draft goes now, and one past its day too. */
    fun close(id: UUID) {
        openIDs.remove(id)
        val draft = all[id] ?: return
        if (draft.isFinished || draft.expiresAt <= now()) remove(id)
    }

    /**
     * Deletes every draft past its day or finished, except those open on screen. At launch, and whenever the app
     * comes to the foreground.
     */
    fun purgeExpired() {
        val date = now()
        for (draft in all.values.toList()) {
            if (draft.id !in openIDs && (draft.isFinished || draft.expiresAt <= date)) remove(draft.id)
        }
        publish()
    }

    // Files

    private fun load() {
        val folders = directory?.listFiles()?.filter { !it.name.startsWith(".") } ?: return
        for (folder in folders) {
            val id = parseUuid(folder.name) ?: continue
            val draft = try {
                TurnipJson.decodeFromString(Draft.serializer(), folder.resolve("draft.json").readText())
            } catch (_: Exception) {
                null
            }
            if (draft == null || draft.id != id || !folder.resolve("take.mov").exists()) {
                // A folder a kill left before its draft was written, or one with no take left.
                folder.deleteRecursively()
                continue
            }
            all[id] = draft
        }
        purgeExpired()
    }

    private fun folder(id: UUID): File? = directory?.resolve(id.uuidString)

    private fun write(draft: Draft) {
        val file = folder(draft.id)?.resolve("draft.json") ?: throw DraftStoreError.NoStorage
        writeAtomically(file, TurnipJson.encodeToString(Draft.serializer(), draft))
    }

    private fun remove(id: UUID) {
        all.remove(id)
        val folder = folder(id)
        if (folder != null) {
            val pending = writes.remove(id)
            if (pending != null) {
                writeScope.launch(Dispatchers.IO) {
                    pending.join()
                    folder.deleteRecursively()
                }
            } else {
                folder.deleteRecursively()
            }
        }
        publish()
    }

    /** Runs [work] off the main thread after the draft's write before it. */
    private fun enqueueWrite(id: UUID, work: suspend () -> Unit) {
        val previous = writes[id]
        writes[id] = writeScope.launch(Dispatchers.IO) {
            previous?.join()
            work()
        }
    }

    /** Returns once every write of the draft started so far has landed. */
    private suspend fun writesLanded(id: UUID) {
        while (true) {
            val pending = writes[id] ?: return
            pending.join()
            if (writes[id] === pending) writes.remove(id)
        }
    }

    /** Publishes on the main thread's next turn, once however many changes come before it. */
    private fun schedulePublish() {
        if (publishIsScheduled) return
        publishIsScheduled = true
        scope.launch {
            publishIsScheduled = false
            publish()
        }
    }

    private fun publish() {
        val date = now()
        val shown = all.values
            .filter { !it.isFinished && it.expiresAt > date }
            .sortedByDescending { it.recordedAt }
        if (shown != drafts) drafts = shown
    }

    companion object {
        val shared: DraftStore by lazy { DraftStore(AppDirectories.applicationSupport.resolve("Drafts")) }

        private val logger = TurnipLog("DraftStore")

        private val uuidPattern = Regex("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$")

        /** `UUID(uuidString:)`: only the canonical 8-4-4-4-12 form. */
        private fun parseUuid(string: String): UUID? =
            if (uuidPattern.matches(string)) UUID.fromString(string) else null

        /** Writes [text] whole or not at all, as `Data.write(to:options: .atomic)`. */
        private fun writeAtomically(file: File, text: String) {
            val partial = File(file.parentFile, ".${file.name}.partial")
            partial.writeText(text)
            Files.move(
                partial.toPath(),
                file.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE,
            )
        }
    }
}

sealed class DraftStoreError(message: String) : Exception(message) {
    /** The app has no storage to keep a draft in. */
    object NoStorage : DraftStoreError("Turnip couldn't keep the take as a draft.") {
        private fun readResolve(): Any = NoStorage
    }
}
