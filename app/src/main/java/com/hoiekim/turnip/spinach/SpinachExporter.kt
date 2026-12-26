package com.hoiekim.turnip.spinach

import android.content.Context
import androidx.core.net.toUri
import androidx.media3.common.MediaItem
import androidx.media3.effect.Presentation
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import com.hoiekim.turnip.foundation.AppEnvironment
import com.hoiekim.turnip.foundation.CGSize
import com.hoiekim.turnip.foundation.uuidString
import com.hoiekim.turnip.media.AVURLAsset
import com.hoiekim.turnip.trickdetection.TrickWindow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import kotlin.math.roundToLong

/** One segment to stitch sequentially into a Spinach collage video. */
data class SpinachExportSegment(
    val asset: AVURLAsset,
    val window: TrickWindow,
    val sourceDuration: Double,
    val displaySize: CGSize,
    val hasAudio: Boolean,
)

/** Typed failures for Spinach collage composition and export. */
sealed class SpinachExportError(message: String) : Exception(message) {
    data object EmptySequence : SpinachExportError("Select at least one clip to export.")
    data object NoVideoTrack : SpinachExportError("One of the selected videos has no video track.")
    data object InvalidTimeRange : SpinachExportError("One of the clips has an invalid trim range.")
    data class ExportFailed(val reason: String) : SpinachExportError("Couldn't export the patched video. ($reason)")
    data object Cancelled : SpinachExportError("The export was cancelled.")
}

/**
 * Stitches multiple trimmed video clips sequentially into one continuous MP4 video using Media3's [Transformer] and
 * [Composition]. Every segment is uprighted and aspect-fitted onto one shared output canvas derived from the first
 * clip's upright dimensions.
 */
class SpinachExporter(
    private val context: () -> Context = { AppEnvironment.appContext },
) {
    /** Exports [segments] sequentially into an MP4 file inside [directory]. */
    suspend fun export(
        segments: List<SpinachExportSegment>,
        includeAudio: Boolean,
        directory: File,
        fileName: String = "spinach-${UUID.randomUUID().uuidString}.mp4",
        progress: ((Double) -> Unit)? = null,
    ): File {
        if (segments.isEmpty()) throw SpinachExportError.EmptySequence

        val outputSize = SpinachExportGeometry.outputSize(segments.first().displaySize)
        val width = outputSize.width.toInt().coerceAtLeast(2)
        val height = outputSize.height.toInt().coerceAtLeast(2)
        val presentation = Presentation.createForWidthAndHeight(width, height, Presentation.LAYOUT_SCALE_TO_FIT)
        val anyHasAudio = includeAudio && segments.any { it.hasAudio }

        val editedItems = segments.map { segment ->
            val clamped = SpinachClip.clampedWindow(
                requestedStart = segment.window.startTime,
                requestedEnd = segment.window.endTime,
                duration = segment.sourceDuration,
            )
            val startUs = (clamped.startTime * 1_000_000.0).roundToLong().coerceAtLeast(0L)
            val endUs = (clamped.endTime * 1_000_000.0).roundToLong()
            if (endUs <= startUs) throw SpinachExportError.InvalidTimeRange

            val mediaItem = MediaItem.Builder()
                .setUri(segment.asset.url.toString().toUri())
                .setClippingConfiguration(
                    MediaItem.ClippingConfiguration.Builder()
                        .setStartPositionUs(startUs)
                        .setEndPositionUs(endUs)
                        .build(),
                )
                .build()

            EditedMediaItem.Builder(mediaItem)
                .setRemoveAudio(!anyHasAudio)
                .setEffects(Effects(emptyList(), listOf(presentation)))
                .build()
        }

        val trackTypes = if (anyHasAudio) {
            setOf(androidx.media3.common.C.TRACK_TYPE_VIDEO, androidx.media3.common.C.TRACK_TYPE_AUDIO)
        } else {
            setOf(androidx.media3.common.C.TRACK_TYPE_VIDEO)
        }
        val sequence = EditedMediaItemSequence.Builder(trackTypes)
            .addItems(editedItems)
            .build()
        val composition = Composition.Builder(listOf(sequence)).build()

        withContext(Dispatchers.IO) {
            directory.mkdirs()
        }
        val outputFile = File(directory, fileName)
        withContext(Dispatchers.IO) {
            if (outputFile.exists()) outputFile.delete()
        }

        return try {
            runTransformer(composition, outputFile, progress)
            progress?.invoke(1.0)
            outputFile
        } catch (e: CancellationException) {
            withContext(Dispatchers.IO) { outputFile.delete() }
            throw e
        } catch (e: Exception) {
            withContext(Dispatchers.IO) { outputFile.delete() }
            if (e is SpinachExportError) throw e
            throw SpinachExportError.ExportFailed(e.localizedMessage ?: e.toString())
        }
    }

    private suspend fun runTransformer(
        composition: Composition,
        outputFile: File,
        progress: ((Double) -> Unit)?,
    ) {
        withContext(Dispatchers.Main) {
            val done = CompletableDeferred<Unit>()
            val transformer = Transformer.Builder(context())
                .addListener(
                    object : Transformer.Listener {
                        override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                            done.complete(Unit)
                        }

                        override fun onError(
                            composition: Composition,
                            exportResult: ExportResult,
                            exportException: ExportException,
                        ) {
                            done.completeExceptionally(
                                SpinachExportError.ExportFailed(
                                    exportException.localizedMessage ?: exportException.errorCodeName,
                                ),
                            )
                        }
                    },
                )
                .build()

            transformer.start(composition, outputFile.absolutePath)
            val holder = ProgressHolder()
            try {
                coroutineScope {
                    val poller = launch {
                        while (isActive && !done.isCompleted) {
                            val state = transformer.getProgress(holder)
                            if (state == Transformer.PROGRESS_STATE_AVAILABLE) {
                                progress?.invoke((holder.progress / 100.0).coerceIn(0.0, 1.0))
                            }
                            delay(PROGRESS_POLL_MS)
                        }
                    }
                    try {
                        done.await()
                    } finally {
                        poller.cancel()
                    }
                }
            } catch (e: CancellationException) {
                transformer.cancel()
                throw e
            }
        }
    }

    private companion object {
        const val PROGRESS_POLL_MS = 100L
    }
}
