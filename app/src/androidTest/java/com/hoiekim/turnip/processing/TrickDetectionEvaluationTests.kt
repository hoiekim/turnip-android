package com.hoiekim.turnip.processing

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hoiekim.turnip.foundation.CGSize
import com.hoiekim.turnip.foundation.TimeInterval
import com.hoiekim.turnip.foundation.TurnipJson
import com.hoiekim.turnip.media.AVURLAsset
import com.hoiekim.turnip.media.SelectedVideo
import com.hoiekim.turnip.media.VideoTrackGeometry
import com.hoiekim.turnip.pose.PoseFrameResult
import com.hoiekim.turnip.pose.PoseKeypoint
import com.hoiekim.turnip.settings.PersonMode
import com.hoiekim.turnip.trickdetection.LabelledTrick
import com.hoiekim.turnip.trickdetection.TrickDetectionScore
import com.hoiekim.turnip.trickdetection.TrickDetectionTally
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Runs detection end to end — `ProcessingPipeline.run` with the bundled model — on hand-labelled footage, and reports
 * how the clips score against the labels ([TrickDetectionScore]).
 *
 * Skipped unless the run names the evaluation directory: pass the instrumentation argument `TURNIP_EVAL_DIR=<dir>`
 * (`-Pandroid.testInstrumentationRunnerArguments.TURNIP_EVAL_DIR=<dir>`, or `am instrument -e TURNIP_EVAL_DIR <dir>`),
 * a directory on the device the app can read and write, such as under its external files directory. The directory
 * holds the videos and a `labels.json` ([EvaluationManifest]); they are recordings of real people, so they live
 * outside the repository. Each run writes its scored clips to `<dir>/results/<label>.json` (`TURNIP_EVAL_LABEL`,
 * default `run`) and the pose it scored to `<dir>/pose/`; both are overwritten by the next run with the same label or
 * the next full run, so neither is a history. `TURNIP_EVAL_REUSE_POSE=1` re-runs detection on that saved pose instead
 * of the model: seconds instead of minutes, and the same frames on both sides of a detector change.
 * `TURNIP_EVAL_PEOPLE=everyone` runs the pipeline following everyone ([PersonMode]) instead of one person; the saved
 * pose is one person's, so reusing it always follows one. The report's lines go to logcat (`System.out`), each
 * prefixed `TURNIP_EVAL`.
 */
@RunWith(AndroidJUnit4::class)
class TrickDetectionEvaluationTests {
    /** A run takes minutes of real decoding and inference, so it blocks rather than running on virtual time. */
    @Test
    fun testScoreDetectionOnLabelledFootage(): Unit = runBlocking {
        val arguments = InstrumentationRegistry.getArguments()
        val path = arguments.getString("TURNIP_EVAL_DIR")
        assumeTrue(
            "Pass the instrumentation argument TURNIP_EVAL_DIR to a labelled footage directory to run this.",
            path != null,
        )
        val directory = File(path!!)
        val manifest = json.decodeFromString(
            EvaluationManifest.serializer(), File(directory, "labels.json").readText(),
        )
        val reusePose = arguments.getString("TURNIP_EVAL_REUSE_POSE") == "1"
        val people = arguments.getString("TURNIP_EVAL_PEOPLE")?.let { PersonMode.fromRawValue(it) } ?: PersonMode.one
        val report = EvaluationReport(label = arguments.getString("TURNIP_EVAL_LABEL") ?: "run", reusedPose = reusePose)

        for (clip in manifest.clips) {
            report.add(clip, detected = detectedClips(clip, directory, reusePose = reusePose, people = people))
        }

        for (line in report.lines) {
            println("TURNIP_EVAL $line")
        }
        val results = File(directory, "results")
        results.mkdirs()
        File(results, "${report.label}.json").writeText(report.encoded())
    }

    private suspend fun detectedClips(
        clip: EvaluationManifest.Clip,
        directory: File,
        reusePose: Boolean,
        people: PersonMode,
    ): List<ProcessedClip> {
        val pipeline = ProcessingPipeline()
        val poseURL = File(directory, "pose/${clip.video}.json")
        if (reusePose) {
            val data = runCatching { poseURL.readText() }.getOrNull()
            if (data != null) {
                val saved = json.decodeFromString(SavedPose.serializer(), data)
                return pipeline.detectClips(saved.poseFrames, renderedPixelSize = saved.renderSize)
            }
        }

        val asset = AVURLAsset(File(directory, clip.video))
        val video = SelectedVideo(assetIdentifier = clip.video, asset = asset, duration = asset.loadDuration().seconds)
        val result = pipeline.run(video, people) {}

        val saved = SavedPose.of(result.detection.poseFrames, renderSize = renderSize(asset))
        poseURL.parentFile?.mkdirs()
        poseURL.writeText(json.encodeToString(SavedPose.serializer(), saved))
        return result.clips
    }

    private companion object {
        val json: Json = TurnipJson

        /**
         * The display-orientation size the sampler renders frames at, which `run` measures the keypoints against —
         * needed to re-run detection on saved pose.
         */
        suspend fun renderSize(asset: AVURLAsset): CGSize {
            val track = asset.loadVideoTrack() ?: throw AssertionError("${asset.url} has no video track")
            return VideoTrackGeometry(naturalSize = track.naturalSize, preferredTransform = track.preferredTransform)
                .displayedSize
        }
    }
}

/**
 * `labels.json`: one entry per video in the evaluation directory. Its Swift home is this file; the trick detection
 * port declares the same shape beside its JVM `EvaluationManifestTests`, which can't see this source set.
 */
@Serializable
data class EvaluationManifest(
    val clips: List<Clip>,
) {
    @Serializable
    data class Clip(
        /** File name, relative to the evaluation directory. */
        val video: String,
        /**
         * Totals are reported per group, so footage the detector is not built for (handheld, several people) does not
         * blur the number for footage it is.
         */
        val group: String,
        /**
         * Labelled tricks, each `[start, end]` seconds or an object that also says who did it ([LabelledTrick]); null
         * for a video nobody has labelled, which reports its clips without a score.
         */
        val tricks: List<LabelledTrick>? = null,
    )
}

/** What one evaluation run found, printed and written to the results directory. */
private class EvaluationReport(val label: String, val reusedPose: Boolean) {
    @Serializable
    data class ClipResult(
        val video: String,
        val group: String,
        val windows: List<List<TimeInterval>>,
        /** Each clip's crop as `[minX, minY, maxX, maxY]`, the space a trick's `at` is in. */
        val crops: List<List<Double>>,
        /** [TrickDetectionScore.summary]; null for an unlabelled video. */
        val score: String?,
    )

    /** The encoded report: the label, whether the pose was reused, the clips and the per-group totals. */
    @Serializable
    private data class Encoded(
        val label: String,
        val reusedPose: Boolean,
        val clips: List<ClipResult>,
        val totals: Map<String, String>,
    )

    private val clips = mutableListOf<ClipResult>()
    private val totals = mutableMapOf<String, String>()
    private val tallies = mutableMapOf<String, TrickDetectionTally>()

    fun add(clip: EvaluationManifest.Clip, detected: List<ProcessedClip>) {
        var summary: String? = null
        val tricks = clip.tricks
        if (tricks != null) {
            val score = TrickDetectionScore(clips = detected, tricks = tricks)
            val tally = tallies.getOrPut(clip.group) { TrickDetectionTally() }
            tally.add(score)
            totals[clip.group] = tally.summary
            summary = score.summary
        }
        clips += ClipResult(
            video = clip.video,
            group = clip.group,
            windows = detected.map { listOf(rounded(it.window.startTime), rounded(it.window.endTime)) },
            crops = detected.map { it.cropRect }.map { rect ->
                listOf(rect.minX, rect.minY, rect.maxX, rect.maxY).map {
                    (it.toDouble() * 100).roundedAwayFromZero() / 100
                }
            },
            score = summary,
        )
    }

    val lines: List<String>
        get() {
            val perClip = clips.map { clip ->
                val windows = clip.windows.joinToString(" ") { "${it[0]}-${it[1]}" }
                "${clip.video} [${clip.group}] ${clip.score ?: "${clip.windows.size} clips"}: $windows"
            }
            return listOf("$label${if (reusedPose) " (saved pose)" else ""}") + perClip +
                totals.keys.sorted().map { "TOTAL [$it] ${totals[it] ?: ""}" }
        }

    /** Pretty-printed with sorted keys, as `JSONEncoder`'s `[.prettyPrinted, .sortedKeys]` writes it. */
    fun encoded(): String {
        val prettyJson = Json(from = TurnipJson) { prettyPrint = true }
        val element = prettyJson.encodeToJsonElement(
            Encoded.serializer(),
            Encoded(label = label, reusedPose = reusedPose, clips = clips.toList(), totals = totals.toMap()),
        )
        return prettyJson.encodeToString(JsonElement.serializer(), sortedKeys(element))
    }

    private companion object {
        fun rounded(seconds: TimeInterval): TimeInterval = (seconds * 10).roundedAwayFromZero() / 10

        /** Swift's `rounded()`: to nearest, halves away from zero. */
        fun Double.roundedAwayFromZero(): Double =
            if (this < 0) -Math.round(-this).toDouble() else Math.round(this).toDouble()

        fun sortedKeys(element: JsonElement): JsonElement = when (element) {
            is JsonObject -> JsonObject(element.toSortedMap().mapValues { sortedKeys(it.value) })
            is JsonArray -> JsonArray(element.map { sortedKeys(it) })
            else -> element
        }
    }
}

/** A run's scored frames and the size their keypoints are normalized against. */
@Serializable
private data class SavedPose(
    val width: Double,
    val height: Double,
    val frames: List<Frame>,
) {
    @Serializable
    data class Frame(
        val frameIndex: Int,
        val timestamp: TimeInterval,
        /** `[x, y, confidence]` per keypoint, in `PoseKeypoint.names` order. */
        val keypoints: List<List<Float>>,
    )

    val renderSize: CGSize get() = CGSize(width, height)

    val poseFrames: List<PoseFrameResult>
        get() = frames.map { frame ->
            PoseFrameResult(
                frameIndex = frame.frameIndex,
                timestamp = frame.timestamp,
                keypoints = PoseKeypoint.names.zip(frame.keypoints).map { (name, values) ->
                    PoseKeypoint(name = name, y = values[1], x = values[0], confidence = values[2])
                },
            )
        }

    companion object {
        fun of(frames: List<PoseFrameResult>, renderSize: CGSize): SavedPose = SavedPose(
            width = renderSize.width,
            height = renderSize.height,
            frames = frames.map { frame ->
                val byName = frame.keypoints.associateBy { it.name }
                Frame(
                    frameIndex = frame.frameIndex,
                    timestamp = frame.timestamp,
                    keypoints = PoseKeypoint.names.map { name ->
                        byName[name]?.let { listOf(it.x, it.y, it.confidence) } ?: listOf(0f, 0f, 0f)
                    },
                )
            },
        )
    }
}
