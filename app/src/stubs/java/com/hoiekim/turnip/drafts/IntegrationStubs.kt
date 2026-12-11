package com.hoiekim.turnip.drafts

import com.hoiekim.turnip.cliplist.ClipListItem
import com.hoiekim.turnip.foundation.TimeInterval
import com.hoiekim.turnip.pose.PoseFrameResult
import com.hoiekim.turnip.processing.DetectedClips
import java.io.File
import java.time.Instant
import java.util.UUID


// Stubs for the home part (docs/PORTING.md §7): replaced by the real port of Turnip/Drafts.

data class Draft(
    val id: UUID,
    val recordedAt: Instant,
    val duration: TimeInterval,
    val clips: List<ClipListItem>? = null,
) {
    val assetIdentifier: String get() = TODO("stub")

    companion object {
        val assetIdentifierPrefix: String get() = TODO("stub")
    }
}

data class DraftAnalysis(val poseFrames: List<PoseFrameResult> = emptyList()) {
    val detection: DetectedClips get() = TODO("stub")
}

class DraftStore(directory: File?, now: () -> Instant = Instant::now) {
    val drafts: List<Draft> get() = TODO("stub")

    fun draft(id: UUID): Draft? = TODO("stub")

    fun videoURL(id: UUID): File? = TODO("stub")

    suspend fun analysis(id: UUID): DraftAnalysis? = TODO("stub")

    suspend fun create(source: File): Draft = TODO("stub")

    fun saveAnalysis(analysis: DraftAnalysis, id: UUID): Unit = TODO("stub")

    fun update(id: UUID, change: (Draft) -> Draft): Unit = TODO("stub")

    fun finish(id: UUID): Unit = TODO("stub")

    fun open(id: UUID): Unit = TODO("stub")

    fun close(id: UUID): Unit = TODO("stub")

    companion object {
        val shared: DraftStore get() = TODO("stub")
    }
}
