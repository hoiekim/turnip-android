package com.hoiekim.turnip.contribution

import com.hoiekim.turnip.cliplist.ClipListItem
import com.hoiekim.turnip.foundation.HttpTransport
import com.hoiekim.turnip.foundation.TimeInterval
import com.hoiekim.turnip.pose.PoseFrameResult
import com.hoiekim.turnip.profile.LibraryClip
import com.hoiekim.turnip.settings.TurnipSettingsStore
import kotlinx.serialization.Serializable
import java.io.File
import java.net.URI
import java.time.Instant
import java.util.UUID

// Stubs for the cliplist part (docs/PORTING.md §7): deleted at merge, replaced by the real port.

@Serializable
enum class LabelOrigin { typed, vocabulary, model }

@Serializable
data class ClipName(val name: String, val origin: LabelOrigin)

data class ClipContribution(val clipID: UUID)

data class SourceContribution(val videoID: String, val clips: List<ClipContribution>)

class ContributionPlan(
    items: List<ClipListItem>,
    videoID: String,
    duration: TimeInterval,
    poseFrames: (Int?) -> List<PoseFrameResult>,
) {
    enum class ClipStatus { ready, someoneElse, otherPerson }

    enum class Quality { good, patchy, unusable }

    val clips: List<Pair<ClipListItem, ClipStatus>> get() = TODO("stub")
    val quality: Quality get() = TODO("stub")
    val source: SourceContribution? get() = TODO("stub")
    val hasClips: Boolean get() = TODO("stub")
    val hasReadyClips: Boolean get() = TODO("stub")
}

data class TrickVocabulary(val taxonomyVersion: Int) {
    fun canonicalName(name: String): String? = TODO("stub")

    fun names(query: String): List<String> = TODO("stub")

    fun suggestedCorrection(typed: String): String? = TODO("stub")

    companion object {
        val seed: TrickVocabulary get() = TODO("stub")

        fun normalized(name: String): String = TODO("stub")
    }
}

class FarmClient(
    baseURL: URI,
    transport: HttpTransport,
    storefrontCountry: suspend () -> String? = { null },
)

class VocabularyStore(client: FarmClient?, cacheURL: File?, synonymsURL: File? = null) {
    val current: TrickVocabulary get() = TODO("stub")

    suspend fun refreshIfStale(now: Instant = Instant.now()): Unit = TODO("stub")
}

interface SecretStore

class FarmCredentials(store: SecretStore) {
    val hasConsented: Boolean get() = TODO("stub")

    fun signedIn(sessionToken: String, appleUserID: String): Unit = TODO("stub")

    fun signedOut(): Unit = TODO("stub")
}

class FarmAccount(client: FarmClient?, val credentials: FarmCredentials) {
    val isAvailable: Boolean get() = TODO("stub")

    companion object {
        val shared: FarmAccount get() = TODO("stub")
    }
}

class ContributionOutboxStore(directory: File?)

class ContributionOutbox(
    account: FarmAccount,
    settings: TurnipSettingsStore,
    store: ContributionOutboxStore,
    savedClip: (UUID) -> LibraryClip?,
    vocabulary: () -> TrickVocabulary,
) {
    val waitingClipCount: Int get() = TODO("stub")

    suspend fun enqueue(source: SourceContribution): Unit = TODO("stub")

    suspend fun cancelAll(): Unit = TODO("stub")

    companion object {
        val shared: ContributionOutbox get() = TODO("stub")
    }
}

object VideoIdentity {
    fun videoID(localIdentifier: String): String = TODO("stub")
}

object ContributionRegion {
    enum class Availability { available, unavailableHere, needsAppStoreAccount }

    suspend fun currentAvailability(): Availability = TODO("stub")
}

object ContributionInvitation {
    suspend fun offerOnce(
        settings: TurnipSettingsStore = TurnipSettingsStore.shared,
        availability: suspend () -> ContributionRegion.Availability = { ContributionRegion.currentAvailability() },
    ): Boolean = TODO("stub")
}

/** FarmTestDoubles (contribution test helpers). */
class ScriptedFarm(replies: List<Reply>) {
    class Reply

    val client: FarmClient get() = TODO("stub")
}

class MemorySecrets : SecretStore

fun FarmCredentials.agreeAndRecordOnFarm(): Unit = TODO("stub")
