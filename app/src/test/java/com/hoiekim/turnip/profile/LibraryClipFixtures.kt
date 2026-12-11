package com.hoiekim.turnip.profile

import com.hoiekim.turnip.contribution.ClipName
import com.hoiekim.turnip.contribution.LabelOrigin
import java.time.Instant
import java.util.UUID

/** A saved clip for the Profile's view tests: one second of [source], recorded at [at]. */
internal fun libraryClip(
    names: List<String> = emptyList(),
    source: String = "source",
    isMe: Boolean = true,
    at: Instant = Instant.ofEpochSecond(1_793_102_400),
    duration: Double = 1.0,
): LibraryClip = LibraryClip(
    id = UUID.randomUUID(),
    sourceAssetID = source,
    startTime = 0.0,
    endTime = duration,
    exportAssetID = "export-${UUID.randomUUID()}",
    names = names.map { ClipName(name = it, origin = LabelOrigin.typed) },
    isMe = isMe,
    isAutoDetected = false,
    recordedAt = at,
    savedAt = at,
)
