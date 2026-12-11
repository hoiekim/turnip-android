package com.hoiekim.turnip.contribution

import com.hoiekim.turnip.foundation.TimeInterval
import com.hoiekim.turnip.foundation.uuidString
import com.hoiekim.turnip.trickdetection.TrickWindow
import com.hoiekim.turnip.trickmodel.ModelProposal
import kotlinx.coroutines.delay
import kotlinx.serialization.Serializable
import java.util.UUID

/**
 * One clip as contribution sends it: its id (the same UUID Clip List minted for its tile), its window in source
 * seconds, whether that window is still the detector's, its names, and how the trick model proposed it, null when
 * it didn't.
 */
@Serializable
data class ClipContribution(
    @Serializable(with = UUIDSerializer::class) val clipID: UUID,
    @Serializable(with = TrickWindowSerializer::class) val window: TrickWindow,
    val autoDetected: Boolean,
    val names: List<ClipName>,
    @Serializable(with = ModelProposalSerializer::class) val proposal: ModelProposal? = null,
)

/**
 * Everything contribution sends for one source video: its `video_id`, its pose, and the clips of it the user
 * confirmed.
 */
@Serializable
data class SourceContribution(
    val videoID: String,
    val pose: ContributionPose,
    val clips: List<ClipContribution>,
)

/**
 * The clips the farm's read-back doesn't hold as sent: missing, or with other names than these. Names compare the
 * way the farm dedupes them, ignoring case and spacing.
 */
fun SourceContribution.clipsNotHeld(stored: RemoteSource): List<ClipContribution> {
    fun names(list: List<ClipName>): Set<String> = list.map { TrickVocabulary.normalized(it.name) }.toSet()
    val held = mutableMapOf<String, Set<String>>()
    for (clip in stored.clips) held.putIfAbsent(clip.id, names(clip.labels))
    return clips.filter { held[it.clipID.uuidString.lowercase()] != names(it.names) }
}

/** The pose couldn't be compressed for upload; nothing was sent. */
class PoseEncodingError : Exception("Couldn't prepare the pose for upload.") {
    override fun equals(other: Any?): Boolean = other is PoseEncodingError

    override fun hashCode(): Int = javaClass.hashCode()
}

/**
 * Runs the farm's upload protocol for one source (`docs/CONTRIBUTION_DESIGN.md` §5.1): register the source with its
 * key, PUT the pose blob unless the farm already holds it, wait for the farm's ingest to land it, send the clips
 * with their names, then read the source back — what it returns is what the farm now holds, not what the app hoped
 * it would.
 *
 * Every step is an upsert keyed by ids the app owns, so running it again after a failure at any step is safe; a
 * repeated PUT overwrites the same staged bytes.
 */
data class ContributionUploader(
    val client: FarmClient,
    val credentials: FarmCredentials,
    /**
     * How long to wait before each re-registration that asks whether the uploaded pose has been ingested yet. The
     * farm sweeps its staging area every 30 seconds, so this covers a few sweeps before giving up with
     * [FarmError.BlobMissing], which a retry picks up from.
     */
    var ingestPollDelays: List<TimeInterval> = listOf(3.0, 5.0, 5.0, 10.0, 10.0, 15.0, 15.0, 20.0, 20.0, 30.0),
    var sleep: suspend (TimeInterval) -> Unit = { seconds -> delay((seconds * 1000).toLong()) },
) {
    suspend fun contribute(source: SourceContribution, session: String): RemoteSource {
        val key = credentials.sourceKeyMintingIfNeeded(source.videoID)
        val request = SourceRegistrationRequest(
            videoID = source.videoID,
            sourceKey = key,
            frameCount = source.pose.canonicalFrameCount,
            sampleRate = source.pose.sampleRate.toDouble(),
        )
        var registration = try {
            client.registerSource(request, session)
        } catch (_: FarmError.SourceAlreadyClaimed) {
            // Claimed under a different key, so this one owns nothing, even kept from an earlier try; keeping it
            // would claim a contribution there isn't.
            credentials.removeSourceKey(source.videoID)
            throw FarmError.SourceAlreadyClaimed
        }
        if (!registration.blobPresent) {
            val blob = source.pose.gzippedTKP1 ?: throw PoseEncodingError()
            client.uploadPose(blob, registration.uploadURL)
            for (delay in ingestPollDelays) {
                if (registration.blobPresent) continue
                sleep(delay)
                registration = client.registerSource(request, session)
            }
            if (!registration.blobPresent) throw FarmError.BlobMissing
        }
        val submissions = source.clips.map { clip ->
            val frames = source.pose.canonicalFrames(clip.window)
            ClipSubmission(
                clipID = clip.clipID,
                sourceID = source.videoID,
                sourceKey = key,
                startFrame = frames.start,
                endFrame = frames.end,
                autoDetected = clip.autoDetected,
                proposalModelVersion = clip.proposal?.modelVersion,
                suggestedNames = clip.proposal?.suggestedNames ?: emptyList(),
                suggestionsWithheld = clip.proposal?.suggestionsWithheld ?: false,
                labels = clip.names,
            )
        }
        client.submitClips(submissions, session)
        return client.source(source.videoID, key, session)
    }
}
