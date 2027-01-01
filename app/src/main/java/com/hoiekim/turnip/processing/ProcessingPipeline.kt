package com.hoiekim.turnip.processing

import com.hoiekim.turnip.foundation.CGSize
import com.hoiekim.turnip.foundation.TimeInterval
import com.hoiekim.turnip.foundation.TurnipLog
import com.hoiekim.turnip.livepose.*
import com.hoiekim.turnip.media.*
import com.hoiekim.turnip.personalization.*
import com.hoiekim.turnip.pose.*
import com.hoiekim.turnip.settings.*
import com.hoiekim.turnip.trickdetection.*
import com.hoiekim.turnip.trickmodel.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.cancellation.CancellationException
import kotlin.random.Random

/** Typed failures of a processing run, surfaced by the screen's error state. */
sealed class ProcessingError(message: String) : Exception(message) {
    class AssetHasNoVideoTrack : ProcessingError("The selected video has no video track to analyze.")
}

/** One progress report from a pipeline run. */
data class ProcessingProgress(
    /** 1-based count of frames run through inference so far. */
    val frame: Int,
    /** Estimated from the track's duration × frame rate; null when the track reports no frame rate. */
    val totalFrames: Int?,
    /**
     * The just-processed frame's position in the source video and the poses it scored there — the processing
     * screen scrubs its preview to this timestamp and draws the skeletons over it, so the video visibly tracks the
     * progress bar rather than sitting static and paused. One skeleton when the run follows one person, everyone's
     * when it follows everyone. Defaulted so the pipeline's own reports are the only required call site; a caller
     * with no frame in hand (tests, the screenshot harness) gets an inert progress report.
     */
    val timestamp: TimeInterval = 0.0,
    val skeletons: List<List<PoseKeypoint>> = emptyList(),
) {
    /** 0…1 for the progress bar; null when the total is unknown, in which case the view shows an indeterminate
     * spinner next to the frame counter. */
    val fraction: Double?
        get() {
            val totalFrames = totalFrames ?: return null
            if (totalFrames <= 0) return null
            return minOf(maxOf(frame.toDouble() / totalFrames.toDouble(), 0.0), 1.0)
        }

    /**
     * "Analyzing frame 400 of 1200" per `docs/UIUX.md` § "Processing". The denominator is dropped when the track
     * reports no frame rate, and also when the count has overrun it: the estimate comes from an average frame rate,
     * which variable-frame-rate capture beats, and "frame 412 of 400" reads as a bug where a bare counter reads as an
     * unknown length. The counts render bare, never grouped for the locale ("1,200"), as `docs/UIUX.md` asks.
     */
    val label: String
        get() {
            val totalFrames = totalFrames
            if (totalFrames == null || frame > totalFrames) return "Analyzing frame $frame…"
            return "Analyzing frame $frame of $totalFrames"
        }
}

/**
 * One detected trick ready for triage: its time window plus the crop rect the pipeline computed from the window's
 * pose keypoints (docs/DESIGN.md steps 5-6).
 *
 * This is the processing screen's output contract. It deliberately mirrors — rather than reuses — `ClipListItem`:
 * a screen's output contract should not be its neighbour's view model, so the home flow maps each clip to a
 * `ClipListItem` when it wires the two.
 */
data class ProcessedClip(
    val window: TrickWindow,
    val cropRect: NormalizedRect,
    /** Whose trick this is, a `PoseTrack.id` in `DetectedClips.people`, when the run followed everyone; null when it
     * followed one person. */
    val personID: Int? = null,
    /** How the trick model proposed the clip, with the names it starts with; null when the heuristic found it. */
    val proposal: ModelProposal? = null,
    /**
     * The canonical frames the trick model proposed, before any clamp to the video: what a trashed proposal leaves
     * behind (`docs/PERSONALIZATION_DESIGN.md` §3). Null when the heuristic found it.
     */
    val proposedFrames: IntRange? = null,
    /**
     * How sure detection is that the clip holds a trick, 0…1: the trick model's segment score
     * (`ProposedClip.confidence`) or the heuristic's (`DetectedWindow.confidence`). What Clip List's confidence
     * filter reads.
     */
    val confidence: Float? = null,
)

/**
 * What detection yields for one video: the clips, with every sampled frame they were cut from. The frames travel
 * with the clips because the editor needs frames beyond a clip's own window — Auto follow frames whatever keypoints
 * the trimmed window holds, and a trim handle dragged outward pulls in frames the clip didn't start with — and both
 * the file pipeline and the camera's live scoring are sources of them.
 */
data class DetectedClips(
    /** One clip per detected trick window, in video order. */
    val clips: List<ProcessedClip>,
    /**
     * Every scored frame of the video, in video order, in the display-orientation normalized space the clips' crop
     * rects were computed in: the pose of the person the model was surest of in each. What a clip without a person
     * reads.
     */
    val poseFrames: List<PoseFrameResult>,
    /** The people whose tricks became clips, when the run followed everyone. Only those. */
    val people: List<PoseTrack> = emptyList(),
    /** The trick model's embeddings over each pose it proposed clips from: the one person's, or each of [people]'s.
     * Empty when the heuristic proposed. */
    val windowEmbeddings: List<WindowEmbeddings> = emptyList(),
) {
    /** The frames a clip's crop, follow path and the editor's Auto follow read: its own person's when it has one,
     * every scored frame otherwise. */
    fun poseFrames(personID: Int?): List<PoseFrameResult> =
        personID?.let { id -> people.firstOrNull { it.id == id }?.frames } ?: poseFrames
}

/** The pipeline's terminal output: what the success destination needs. */
data class ProcessingResult(
    val detection: DetectedClips,
    /** The analyzed asset, for thumbnail loading downstream. */
    val asset: AVURLAsset,
    /**
     * `true` when the user went straight to the clip list from Processing's idle state without running the pipeline
     * ([ProcessingViewModel.skipAnalysis]). The detection is then empty by construction, not by finding nothing, so
     * the clip list must not put up its "No tricks found" notice over it — that is the one thing a consumer can't
     * tell from an empty [detection] alone.
     */
    val analysisSkipped: Boolean = false,
) {
    val clips: List<ProcessedClip> get() = detection.clips
}

/** The seam between the pipeline and frame decoding, so tests can feed canned frames without a video file. */
interface FrameSampling {
    suspend fun sampleFrames(asset: AVURLAsset, handler: suspend (SampledFrame) -> Unit)

    /** One frame per wanted time — the first at or after it — rather than a whole-take sweep. */
    suspend fun sampleFrames(asset: AVURLAsset, times: List<TimeInterval>, handler: suspend (SampledFrame) -> Unit)
}

/** [VideoFrameSampler] as the pipeline's [FrameSampling] (Swift conforms it retroactively; Kotlin wraps it). */
fun VideoFrameSampler.asFrameSampling(): FrameSampling {
    val sampler = this
    return object : FrameSampling {
        override suspend fun sampleFrames(asset: AVURLAsset, handler: suspend (SampledFrame) -> Unit) =
            sampler.sampleFrames(asset, handler)

        override suspend fun sampleFrames(
            asset: AVURLAsset,
            times: List<TimeInterval>,
            handler: suspend (SampledFrame) -> Unit,
        ) = sampler.sampleFrames(asset, times, handler)
    }
}

/** The seam the processing view model runs against: the real [ProcessingPipeline] in the app, scripted fakes in
 * tests. */
interface ProcessingRunning {
    /**
     * [people] is read when the user starts the run, not when the screen was built: the screen carries its own
     * choice of mode. [onProgress] is called from the run's own thread; the throttled report is made from inside the
     * sampler's handler.
     */
    suspend fun run(
        video: SelectedVideo,
        people: PersonMode = PersonMode.one,
        onProgress: suspend (ProcessingProgress) -> Unit,
    ): ProcessingResult
}

/**
 * Runs the full detection pipeline for the processing screen: sample frames, run pose inference per frame, then
 * collapse the pose output into trick windows with crop rects (docs/DESIGN.md steps 2-6).
 *
 * Takes a `SelectedVideo` rather than a `MediaAsset`: Home already resolves the picked video and hands over the
 * readable asset, so MediaStore stays out of the pipeline entirely.
 *
 * Progress is per processed frame — `docs/UIUX.md` § "Processing" wants "analyzing frame 400/1200", not a spinner —
 * with the total estimated from the track's duration × frame rate. Cancellation is cooperative: the sampler loop
 * checks between frames, so cancelling the run's job stops the run after the in-flight frame. A
 * `CancellationException` is never wrapped — the view model must see it unwrapped to tell cancel from failure.
 * [run] does its work on `Dispatchers.Default`, as the Swift pipeline's nonisolated `run` does off the main actor.
 */
class ProcessingPipeline(
    sampler: FrameSampling? = null,
    /**
     * Samples per second of footage this run targets — `TurnipSettings.analysisGranularity` when a caller reads
     * settings, `VideoFrameSampler.targetSamplesPerSecond` otherwise. Drives both the default [sampler] (when the
     * caller doesn't supply its own) and the progress denominator in [estimatedSampledFrames], so the two agree on
     * one rate. Detection needs no rate: its signal is a speed and its thresholds are durations.
     */
    val sampleRate: Int = VideoFrameSampler.targetSamplesPerSecond,
    val makeInference: InferenceFactory = defaultInference,
    val cropRectCalculator: CropRectCalculator = CropRectCalculator(),
    windowDetector: TrickWindowDetector? = null,
    val loadTrickModel: TrickModelFactory = { TrickModelLoader.shared.model() },
    val loadKeepLayer: KeepLayerFactory = {
        withContext(Dispatchers.Main.immediate) { PersonalLayer.shared.keepLayer }
    },
    val proposalRules: TrickProposalRules = TrickProposalRules(),
    /**
     * Where a run looks first for a pose an earlier run, or the camera, scored of the same video, and where it keeps
     * what it scored ([VideoPoseArchive]). Null keeps nothing and reuses nothing: the tests, and the camera's own
     * detection, whose take is kept once it is in the gallery.
     */
    val poseArchive: VideoPoseArchive? = null,
    /** What a run reads off the asset's file besides its frames ([VideoAssetLoading]); a fake in the JVM tests. */
    val assetLoader: VideoAssetLoading = MediaVideoAssetLoader(),
) : ProcessingRunning {
    /**
     * Builds the per-frame inference function once per run, so the model loads a single time rather than per frame.
     * The default loads the bundled MoveNet MultiPose model; tests inject a stub.
     */
    typealias InferenceFactory = suspend () -> (suspend (SampledFrame) -> List<DetectedPerson>)

    /** The trick model a run proposes clips with, or null for the heuristic: none is staged, or it failed to load. The
     * default is the app's one shared loader. */
    typealias TrickModelFactory = suspend () -> TrickModel?

    /** The personal keep layer in use, if any (`docs/PERSONALIZATION_DESIGN.md` §4.3). */
    typealias KeepLayerFactory = suspend () -> PersonalKeepLayer?

    val sampler: FrameSampling = sampler ?: VideoFrameSampler(sampleRate).asFrameSampling()
    val windowDetector: TrickWindowDetector = windowDetector ?: TrickWindowDetector()
    val personTracker: PersonTracker = PersonTracker()

    override suspend fun run(
        video: SelectedVideo,
        people: PersonMode,
        onProgress: suspend (ProcessingProgress) -> Unit,
    ): ProcessingResult = withContext(Dispatchers.Default) {
        val mode = people
        val asset = video.asset
        val videoTrack = assetLoader.loadVideoTrack(asset) ?: throw ProcessingError.AssetHasNoVideoTrack()
        // The asset's duration, loaded here so the detected windows are clamped before they reach triage: without it
        // the trailing buffer lets the last window run past the file, and the card labels a longer clip than the
        // export produces. It is also what a kept pose is checked against.
        val duration = assetLoader.loadDuration(asset).seconds
        var fingerprint: VideoPoseArchive.Fingerprint? = null
        if (poseArchive != null) {
            fingerprint = assetLoader.fingerprint(asset)
        }
        val analyzed = Analyzed(video, duration, fingerprint)
        // The archive's entry before the camera's frames on the video: once the take is in the gallery the entry
        // holds those frames too, and every analysis of the video since.
        val kept = fingerprint?.let { poseArchive?.pose(video.assetIdentifier, it) }
        val scored = kept ?: video.partialPose
        if (scored != null) {
            return@withContext backfill(scored, analyzed, isKept = kept != null, mode = mode, onProgress = onProgress)
        }
        val totalFrames = estimatedSampledFrames(videoTrack, sampleRate)
        val interval = sampleInterval(videoTrack, sampleRate)

        val infer = makeInference()
        // The scored frames stream to a disk-backed store, not a list: a long take's frames would otherwise sit in
        // memory twice over — once here, once in the result. The store holds 64 KB in memory; the detection pass
        // re-reads it from disk.
        val store = PoseFrameStore()
        try {
            val firstRenderSize = FirstRenderSize()
            val reportClock = ProgressReportClock()
            try {
                sampler.sampleFrames(asset) { frame ->
                    val scoredFrame = MultiPoseFrame(frame.frameIndex, frame.timestamp, infer(frame))
                    store.append(scoredFrame)
                    firstRenderSize.set(frame.renderSize)
                    if (reportClock.shouldReport()) {
                        onProgress(
                            ProcessingProgress(
                                frame = store.count, totalFrames = totalFrames,
                                timestamp = frame.timestamp, skeletons = mode.skeletons(scoredFrame),
                            ),
                        )
                    }
                }
                store.flush()
            } catch (e: Throwable) {
                // A run cancelled or failed partway keeps what it did score, so the next analysis of the video scores
                // only the rest.
                try {
                    store.flush()
                } catch (_: Exception) {
                }
                keep(store, analyzed, interval, firstRenderSize.value)
                throw e
            }

            // Pose keypoints are measured in the composition's display-orientation space (see
            // SampledFrame.renderSize), so the crop rect is computed against the frames' renderSize, not the track's
            // encoded size: on a rotated (portrait phone) clip the encoded size transposes the dimensions and the
            // aspect-ratio snap lands on a wrongly-proportioned rect. No sampled frames means no keypoints, so the
            // size is unused there — `CGSize.zero` marks it unknown, which the calculator treats as unlocatable and
            // buildClips turns into the full-frame fallback.
            val renderedPixelSize = firstRenderSize.value ?: CGSize.zero
            keep(store, analyzed, interval, renderedPixelSize)
            ProcessingResult(
                detection = detectStreaming(
                    frames = { store.frames() }, mode = mode, renderedPixelSize = renderedPixelSize,
                    duration = duration, proposer = loadProposer(),
                ),
                asset = asset,
            )
        } finally {
            store.discard()
        }
    }

    /** The video a run scores, and what its pose is kept under in [poseArchive]. */
    private class Analyzed(
        val video: SelectedVideo,
        /** The asset's length in seconds, which every window is clamped to. */
        val duration: TimeInterval,
        /** The file the pose is scored from ([VideoPoseArchive.Fingerprint]); null keeps nothing: no archive, or a
         * file that couldn't be read. */
        val fingerprint: VideoPoseArchive.Fingerprint?,
    )

    /**
     * A video already scored, in whole or part — by an earlier analysis the archive kept ([isKept]), or live by the
     * camera (`video.partialPose`): scores only the times [PoseBackfill] plans for the stretches those frames miss,
     * and detects over the two merged. The spacing is the frames' own, or the current granularity's when that is
     * finer, so a video analyzed again at a higher granularity has the stretches between its kept frames filled in —
     * but never finer than the file's own frames, which would ask again for frames already kept. Frames past the end
     * of the file are dropped first: the camera keeps scoring between Stop and its own hand-off. Progress counts the
     * frames in hand as already processed, so the bar starts where they left off. The merged take is kept in the
     * archive — also when the run is cancelled or fails partway — unless it is the archive's own entry with nothing
     * added.
     */
    private suspend fun backfill(
        partial: PartialPoseFrames,
        analyzed: Analyzed,
        isKept: Boolean,
        mode: PersonMode,
        onProgress: suspend (ProcessingProgress) -> Unit,
    ): ProcessingResult {
        val asset = analyzed.video.asset
        val duration = analyzed.duration
        val frameDuration = frameDuration(asset)
        val interval = maxOf(minOf(partial.interval, 1 / sampleRate.toDouble()), frameDuration)
        // An unreadable store (the system may purge temporary files while the app is in the background) reads as no
        // live frames: the whole file is sampled instead of failing the run. Only the timestamps are collected — the
        // live frames themselves stream from the store at detection, so the live take never sits in memory as a list.
        val liveTimes = partial.store.frames().map { it.timestamp }.filter { it < duration }.toList()
        val wanted = PoseBackfill.sampleable(
            PoseBackfill.wantedTimes(liveTimes, interval, duration),
            duration = duration, frameDuration = frameDuration,
        )

        // The gaps are sampled into a fresh store, and detection streams the live and backfilled stores merged by
        // timestamp — neither take sits in memory as a list.
        val store = PoseFrameStore()
        try {
            val frames = MergedPoseFrames(partial.store, store, interval, duration)
            val firstRenderSize = FirstRenderSize()
            if (wanted.isNotEmpty()) {
                try {
                    val infer = makeInference()
                    val reportClock = ProgressReportClock()
                    val totalFrames = liveTimes.size + wanted.size
                    sampler.sampleFrames(asset, wanted) { frame ->
                        val scoredFrame = MultiPoseFrame(frame.frameIndex, frame.timestamp, infer(frame))
                        store.append(scoredFrame)
                        firstRenderSize.set(frame.renderSize)
                        if (reportClock.shouldReport()) {
                            onProgress(
                                ProcessingProgress(
                                    frame = liveTimes.size + store.count, totalFrames = totalFrames,
                                    timestamp = frame.timestamp, skeletons = mode.skeletons(scoredFrame),
                                ),
                            )
                        }
                    }
                    store.flush()
                } catch (e: Throwable) {
                    // What this run added before it stopped is kept with the frames it started from, so the next
                    // analysis scores only what is still missing.
                    try {
                        store.flush()
                    } catch (_: Exception) {
                    }
                    val scoredSize = firstRenderSize.value ?: partial.renderedPixelSize
                    keepMerged(frames, analyzed, interval, scoredSize)
                    throw e
                }
            }

            // The file's composition size when any frame came from the file, as `run` uses; the live pass's own
            // measure of the same picture otherwise.
            val renderedPixelSize = firstRenderSize.value ?: partial.renderedPixelSize
            if (!(isKept && wanted.isEmpty())) {
                keepMerged(frames, analyzed, interval, renderedPixelSize)
            }
            return ProcessingResult(
                detection = detectStreaming(
                    frames = { frames }, mode = mode, renderedPixelSize = renderedPixelSize,
                    duration = duration, proposer = loadProposer(),
                ),
                asset = asset,
            )
        } finally {
            store.discard()
        }
    }

    /**
     * Keeps [store] as the video's pose in [poseArchive], when there is one and the file could be fingerprinted. A
     * run that scored nothing has no size to keep and keeps nothing.
     */
    private fun keep(store: PoseFrameStore, analyzed: Analyzed, interval: TimeInterval, renderedPixelSize: CGSize?) {
        val poseArchive = poseArchive ?: return
        val fingerprint = analyzed.fingerprint ?: return
        if (renderedPixelSize == null) return
        poseArchive.keep(
            PartialPoseFrames(store = store, interval = interval, renderedPixelSize = renderedPixelSize),
            assetIdentifier = analyzed.video.assetIdentifier, fingerprint = fingerprint,
        )
    }

    /** Keeps a merged take: written to a store of its own first, since the archive copies a file. */
    private fun keepMerged(
        frames: MergedPoseFrames,
        analyzed: Analyzed,
        interval: TimeInterval,
        renderedPixelSize: CGSize,
    ) {
        if (poseArchive == null || analyzed.fingerprint == null) return
        val merged = PoseFrameStore()
        try {
            try {
                for (frame in frames) {
                    merged.append(frame)
                }
                merged.flush()
            } catch (e: Exception) {
                return
            }
            keep(merged, analyzed, interval, renderedPixelSize)
        } finally {
            merged.discard()
        }
    }

    /** The file's own frame spacing, from the track's declared rate; 0 when it declares none. */
    private suspend fun frameDuration(asset: AVURLAsset): TimeInterval {
        val track = try {
            assetLoader.loadVideoTrack(asset)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        } ?: return 0.0
        val frameRate = track.nominalFrameRate
        if (!(frameRate > 0)) return 0.0
        return 1 / frameRate.toDouble()
    }

    /** The trick model and keep layer an analysis proposes with; null without a model, when the heuristic proposes
     * and there is no band for a layer to decide. */
    suspend fun loadProposer(): TrickProposer? {
        val model = loadTrickModel() ?: return null
        return TrickProposer(model = model, keepLayer = loadKeepLayer())
    }

    /**
     * Steps 4-6 for a take whose frames hold everyone the model found. Following one person, they run once over the
     * person the model was surest of in each frame. Following everyone, the people are tracked across the take
     * ([PersonTracker]) and they run once per person, so each person's speed is measured against their own activity
     * and each clip frames its own person. Both frame sources call this: the file sampler above and the camera's
     * hand-off. [duration] is the asset's length in seconds when the caller knows it (the file runs); null for the
     * camera's live inference, where no file exists yet and the windows reach triage unclamped. A non-null duration
     * clamps every window at the pipeline boundary, so the triage card, the export confirmation row, and the exported
     * file all read the same window instead of the card labelling up to the trailing buffer past the clip that
     * actually exports. With a [proposer], its model proposes the clips, run once over each pose, its keep layer
     * deciding the band; without one, the heuristic does.
     */
    fun detect(
        frames: List<MultiPoseFrame>,
        mode: PersonMode,
        renderedPixelSize: CGSize,
        duration: TimeInterval? = null,
        proposer: TrickProposer? = null,
    ): DetectedClips {
        val primary = frames.map { it.primary }
        if (mode != PersonMode.everyone) {
            val found = proposeClips(primary, null, renderedPixelSize, duration, proposer)
            return DetectedClips(
                clips = found.clips, poseFrames = primary, windowEmbeddings = listOfNotNull(found.embeddings),
            )
        }
        return detectEveryone(
            tracks = personTracker.tracks(frames.asSequence(), renderedPixelSize),
            poseFrames = primary,
            renderedPixelSize = renderedPixelSize,
            duration = duration,
            proposer = proposer,
        )
    }

    /**
     * Steps 4-6 over a take streamed from its store, one pass per step instead of one list held through all of
     * them: the frames are re-read from disk each pass, so a long take's memory is the result the editor needs —
     * every scored frame, in order — plus a few seconds of working set, not the take held twice over. The steps are
     * the same ones [detect] runs, and the result is the same one: the equivalence tests pin it. [frames] must be
     * re-iterable — the store's sequences are — because the heuristic's crop sweep passes over the take again after
     * the signal.
     */
    private fun detectStreaming(
        frames: () -> Sequence<MultiPoseFrame>,
        mode: PersonMode,
        renderedPixelSize: CGSize,
        duration: TimeInterval,
        proposer: TrickProposer?,
    ): DetectedClips {
        // Pass 1: the result's frames and the motion signal, in one walk. The signal streamer holds a few seconds of
        // frames; the primaries accumulate into the result — the editor needs every scored frame, so this is the
        // run's floor.
        val poseFrames = mutableListOf<PoseFrameResult>()
        val signal = StreamingMotionSignal(renderedPixelSize)
        for (frame in frames()) {
            val primary = frame.primary
            poseFrames += primary
            signal.consume(primary)
        }
        val samples = signal.finish()

        if (mode != PersonMode.everyone) {
            if (proposer != null) {
                // Whole-take inference by nature: it runs over the result list, no extra copy — the same call
                // `detect` makes.
                val found = proposeClips(poseFrames, null, renderedPixelSize, duration, proposer)
                return DetectedClips(
                    clips = found.clips, poseFrames = poseFrames, windowEmbeddings = listOfNotNull(found.embeddings),
                )
            }
            val clips = heuristicClips(frames, samples, renderedPixelSize, duration)
            return DetectedClips(clips = clips, poseFrames = poseFrames, windowEmbeddings = emptyList())
        }
        return detectEveryone(
            tracks = personTracker.tracks(frames(), renderedPixelSize),
            poseFrames = poseFrames,
            renderedPixelSize = renderedPixelSize,
            duration = duration,
            proposer = proposer,
        )
    }

    /**
     * Runs proposal per track, suppresses cross-track duplicates covering the same trick in both time and pose space,
     * and retains only the tracks (and embeddings) that still own a clip.
     */
    private fun detectEveryone(
        tracks: List<PoseTrack>,
        poseFrames: List<PoseFrameResult>,
        renderedPixelSize: CGSize,
        duration: TimeInterval?,
        proposer: TrickProposer?,
    ): DetectedClips {
        val clips = mutableListOf<ProcessedClip>()
        val people = mutableListOf<PoseTrack>()
        val embeddings = mutableListOf<WindowEmbeddings>()
        for (track in tracks) {
            val found = proposeClips(track.frames, track.id, renderedPixelSize, duration, proposer)
            if (found.clips.isEmpty()) continue
            people += track
            clips += found.clips
            embeddings += listOfNotNull(found.embeddings)
        }
        val survivingClips = deduplicateAcrossTracks(clips = clips, people = people)
        val survivingIDs = survivingClips.mapNotNull { it.personID }.toSet()
        return DetectedClips(
            clips = survivingClips,
            poseFrames = poseFrames,
            people = people.filter { it.id in survivingIDs },
            windowEmbeddings = embeddings.filter { it.personID in survivingIDs },
        )
    }

    /**
     * The heuristic's clips over a streamed take: its windows, from the streamed signal, then one sweep over the
     * take collecting each frame into the windows containing it — the same window-to-frames pairing [buildClips]
     * does, window by window. Windows are clamped before the sweep, so a frame past the asset's end cannot land in
     * one: the batch form filters by the clamped window.
     */
    private fun heuristicClips(
        frames: () -> Sequence<MultiPoseFrame>,
        samples: List<MotionSample>,
        renderedPixelSize: CGSize,
        duration: TimeInterval,
    ): List<ProcessedClip> {
        val candidates = windowDetector.detect(samples)
            .mapNotNull { detected ->
                detected.window.clamped(duration)?.let { Candidate(window = it, confidence = detected.confidence) }
            }
            .sortedBy { it.window.startTime }
        val inWindows = List(candidates.size) { mutableListOf<PoseFrameResult>() }
        for (frame in frames()) {
            val primary = frame.primary
            for ((index, candidate) in candidates.withIndex()) {
                if (primary.timestamp >= candidate.window.startTime && primary.timestamp <= candidate.window.endTime) {
                    inWindows[index] += primary
                }
            }
        }
        val clips = mutableListOf<ProcessedClip>()
        for ((index, candidate) in candidates.withIndex()) {
            clips += buildClips(listOf(candidate), null, inWindows[index], renderedPixelSize, duration)
        }
        return clips
    }

    private class Found(val clips: List<ProcessedClip>, val embeddings: WindowEmbeddings?)

    /**
     * Steps 4-6 over one person's frames, proposed by the trick model when one is loaded. A model that fails at
     * inference is logged and the heuristic proposes instead, so an analysis always ends with proposals from one of
     * the two.
     */
    private fun proposeClips(
        frames: List<PoseFrameResult>,
        personID: Int?,
        renderedPixelSize: CGSize,
        duration: TimeInterval?,
        proposer: TrickProposer?,
    ): Found {
        if (proposer != null) {
            try {
                val found = proposer.proposals(frames, duration, personID, proposalRules, Random.Default)
                val clips = buildClips(
                    found.clips.map { Candidate(window = it.window, confidence = it.confidence, model = it) },
                    personID, frames, renderedPixelSize, duration,
                )
                return Found(clips, found.embeddings)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logger.error("Trick model failed, the heuristic proposes: $e")
            }
        }
        val detected = windowDetector.detect(MotionSignalBuilder.buildSignal(frames, renderedPixelSize))
        val clips = buildClips(
            detected.map { Candidate(window = it.window, confidence = it.confidence) },
            personID, frames, renderedPixelSize, duration,
        )
        return Found(clips, null)
    }

    /**
     * Steps 4-6 over frames that have already been scored, by the heuristic: motion signal, trick windows, crop
     * rects. Both frame sources reach it — the file sampler above and the camera's live inference, whose results
     * arrive in the same frame-normalized, display-orientation space with file-relative timestamps at the same
     * sample rate.
     */
    fun detectClips(
        frames: List<PoseFrameResult>,
        renderedPixelSize: CGSize,
        duration: TimeInterval? = null,
    ): List<ProcessedClip> = proposeClips(frames, null, renderedPixelSize, duration, null).clips

    /** Pairs each detected window with the sampled frames inside it and computes its crop rect. */
    fun buildClips(
        windows: List<TrickWindow>,
        frames: List<PoseFrameResult>,
        renderedPixelSize: CGSize,
        duration: TimeInterval? = null,
    ): List<ProcessedClip> =
        buildClips(windows.map { Candidate(window = it) }, null, frames, renderedPixelSize, duration)

    /**
     * A window proposed for a clip, before it is clamped and cropped: how sure its proposer is
     * ([ProcessedClip.confidence]), and the trick model's proposal when the model made it.
     */
    private class Candidate(
        val window: TrickWindow,
        val confidence: Float? = null,
        val model: ProposedClip? = null,
    )

    /**
     * Pairs each proposed window with the sampled frames inside it and computes its crop rect. A window whose frames
     * carry no usable keypoints still becomes a clip, with a full-frame rect: the trick was detected, so dropping it
     * would hide a real candidate from triage; the editor can tighten the crop. With a duration, windows are clamped
     * to the asset first, and a window with nothing inside the asset is dropped: it cannot become a clip, and a
     * zero-length window would break the looper and the export.
     */
    private fun buildClips(
        proposed: List<Candidate>,
        personID: Int?,
        frames: List<PoseFrameResult>,
        renderedPixelSize: CGSize,
        duration: TimeInterval?,
    ): List<ProcessedClip> = proposed.mapNotNull { candidate ->
        var window = candidate.window
        if (duration != null) {
            window = window.clamped(duration) ?: return@mapNotNull null
        }
        val inWindow = frames.filter { it.timestamp >= window.startTime && it.timestamp <= window.endTime }
        val cropRect = cropRectCalculator.cropRect(inWindow, renderedPixelSize)
            ?: NormalizedRect(minX = 0f, maxX = 1f, minY = 0f, maxY = 1f)
        ProcessedClip(
            window = window, cropRect = cropRect, personID = personID, proposal = candidate.model?.proposal,
            proposedFrames = candidate.model?.frames, confidence = candidate.confidence,
        )
    }

    companion object {
        private val logger = TurnipLog("TrickModel")

        /** Clips in start order, and by person where two start together. */
        private val clipOrder: Comparator<ProcessedClip> =
            compareBy<ProcessedClip>({ it.window.startTime }, { it.personID ?: -1 })

        /**
         * Suppresses duplicate clips from different tracks that cover the same trick in both time and located pose
         * space (for example, after a track split or bystander handoff mid-trick), while preserving simultaneous
         * tricks by spatially distinct people.
         */
        fun deduplicateAcrossTracks(clips: List<ProcessedClip>, people: List<PoseTrack>): List<ProcessedClip> {
            if (clips.size <= 1) return clips.sortedWith(clipOrder)
            val tracksByID = people.associate { it.id to it.frames }
            val footprints = clips.map { clip -> ClipFootprint(clip, clip.personID?.let { tracksByID[it] }) }
            val ranked = footprints.indices.sortedWith { a, b -> footprints[a].compareRank(footprints[b]) }

            val kept = mutableListOf<Int>()
            for (index in ranked) {
                val candidate = footprints[index]
                if (kept.none { footprints[it].suppresses(candidate) }) {
                    kept.add(index)
                }
            }
            return kept.map { clips[it] }.sortedWith(clipOrder)
        }

        /** Loads the active pose engine once, then answers each frame with everyone it found. */
        private val defaultInference: InferenceFactory = {
            val model = PoseEngineLoader.load()
            val infer: suspend (SampledFrame) -> List<DetectedPerson> = { frame ->
                model.runInference(frame.pixelBuffer)
            }
            infer
        }

        /** The spacing a whole-file run samples at: the sampler's stride over the track's frame rate, which is what a
         * kept pose's gaps are measured against when a later run fills them. */
        fun sampleInterval(track: VideoAssetTrack, sampleRate: Int): TimeInterval {
            val frameRate = track.nominalFrameRate
            val step = VideoFrameSampler.stride(frameRate, sampleRate)
            // The sampler's own fallback for a track that declares no rate: 30 fps.
            return step.toDouble() / (if (frameRate > 0) frameRate else 30f).toDouble()
        }

        /**
         * Estimates how many frames the sampler will keep, for the progress denominator: the track's frame count
         * divided by the sampler stride, rounded the way the sampler rounds — it keeps frame 0, so a 10-frame track at
         * stride 3 yields 4 frames, not 3. Null when the track reports no usable frame rate; the view then shows an
         * indeterminate spinner with a counter.
         */
        fun estimatedSampledFrames(
            track: VideoAssetTrack,
            sampleRate: Int = VideoFrameSampler.targetSamplesPerSecond,
        ): Int? {
            val duration = track.timeRange.duration
            if (!duration.isValid || !(duration.seconds > 0)) return null
            val frameRate = track.nominalFrameRate
            if (!(frameRate > 0)) return null
            val total = roundedAwayFromZero(duration.seconds.toFloat() * frameRate)
            val stride = VideoFrameSampler.stride(frameRate, sampleRate)
            return sampledFrameCount(trackFrameCount = total, stride = stride)
        }

        /** `ceil(count / stride)`, floored at 1. Requires `stride > 0`. */
        fun sampledFrameCount(trackFrameCount: Int, stride: Int): Int {
            require(stride > 0) { "sampledFrameCount requires stride > 0 (got $stride)" }
            return maxOf((trackFrameCount + stride - 1) / stride, 1)
        }

        /** Swift's `Float.rounded()`: to nearest, halves away from zero (Kotlin's `round` takes halves to even). */
        private fun roundedAwayFromZero(value: Float): Int = if (value >= 0) Math.round(value) else -Math.round(-value)
    }
}

/** What a progress overlay draws for one frame: the followed person's skeleton, or everyone's. */
fun PersonMode.skeletons(frame: MultiPoseFrame): List<List<PoseKeypoint>> = when (this) {
    PersonMode.one -> if (frame.primary.keypoints.isEmpty()) emptyList() else listOf(frame.primary.keypoints)
    PersonMode.everyone -> frame.people.map { it.keypoints }
}

/**
 * The first sampled frame's render size: the composition grid the run's frames were rendered onto, in display
 * orientation. The sampler builds one composition per run, so the first frame's size stands for all of them; pose
 * keypoints are measured in this space, so the crop math denormalizes against it rather than the track's encoded
 * size. The sampler's handler runs off the main thread, so the size crosses through an atomic rather than a captured
 * `var`. Null when the sampler produced no frame.
 */
private class FirstRenderSize {
    private val size = AtomicReference<CGSize?>(null)

    val value: CGSize? get() = size.get()

    /** Records the first size seen; later frames keep the same composition. */
    fun set(size: CGSize) {
        this.size.compareAndSet(null, size)
    }
}

/**
 * Rate-limits progress reports. Each report hops to the main thread and writes the view model's observed state,
 * which forces a recomposition; a three-minute 30 fps clip samples ~1,800 frames, so reporting every one of them
 * would serialize decoding against redraws no one can read.
 */
class ProgressReportClock(private val minimumInterval: TimeInterval = 0.1) {
    private val mutex = Mutex()
    private var lastReport: TimeInterval? = null

    /** True for the first call and thereafter at most once per [minimumInterval]. [now] is in seconds of uptime. */
    suspend fun shouldReport(now: TimeInterval = systemUptime()): Boolean = mutex.withLock {
        val lastReport = lastReport
        if (lastReport != null && now - lastReport < minimumInterval) {
            return@withLock false
        }
        this.lastReport = now
        true
    }

    companion object {
        /** `ProcessInfo.systemUptime`: a monotonic clock in seconds. */
        fun systemUptime(): TimeInterval = System.nanoTime() / 1e9
    }
}

/**
 * Time window and located-pose footprint of one [ProcessedClip], used by [ProcessingPipeline.deduplicateAcrossTracks]
 * to identify duplicate clips of the same trick across different tracks without collapsing simultaneous tricks by
 * spatially distinct people.
 */
private class ClipFootprint(clip: ProcessedClip, trackFrames: List<PoseFrameResult>?) {
    val personID: Int? = clip.personID
    val window: TrickWindow = clip.window
    val duration: TimeInterval = maxOf(0.0, clip.window.endTime - clip.window.startTime)
    val confidence: Float = clip.confidence ?: 0f
    val inWindowFrames: List<PoseFrameResult> = (trackFrames ?: emptyList()).filter {
        it.timestamp >= clip.window.startTime && it.timestamp <= clip.window.endTime
    }
    val locatedFrames: Int = inWindowFrames.count { it.usableKeypointCount >= MotionSignalBuilder.minimumSharedJoints }
    val poseBox: NormalizedRect? = poseBox(inWindowFrames)

    /**
     * Comparator order (negative means `this` outranks [other]): prefers the track that actually followed the athlete
     * through the trick (more usable frames, then longer coverage, then higher confidence), with deterministic
     * tie-breaking.
     */
    fun compareRank(other: ClipFootprint): Int {
        if (locatedFrames != other.locatedFrames) return other.locatedFrames.compareTo(locatedFrames)
        if (duration != other.duration) return other.duration.compareTo(duration)
        if (confidence != other.confidence) return other.confidence.compareTo(confidence)
        if (window.startTime != other.window.startTime) return window.startTime.compareTo(other.window.startTime)
        return (personID ?: -1).compareTo(other.personID ?: -1)
    }

    /** True when [other] belongs to a different track and overlaps heavily in both time and located pose space. */
    fun suppresses(other: ClipFootprint): Boolean {
        val myID = personID ?: return false
        val otherID = other.personID ?: return false
        if (myID == otherID) return false

        val sharedStart = maxOf(window.startTime, other.window.startTime)
        val sharedEnd = minOf(window.endTime, other.window.endTime)
        val overlap = maxOf(0.0, sharedEnd - sharedStart)
        val union = duration + other.duration - overlap
        val minDuration = minOf(duration, other.duration)
        val temporalIoU = if (union > 0.0) overlap / union else 0.0
        val temporalContainment = if (minDuration > 0.0) overlap / minDuration else 0.0
        if (temporalIoU < TEMPORAL_IOU_THRESHOLD && temporalContainment < TEMPORAL_CONTAINMENT_THRESHOLD) {
            return false
        }

        val myBox = poseBox ?: return false
        val otherBox = other.poseBox ?: return false
        if (boxesOverlap(myBox, otherBox)) return true
        val sharedMyBox = poseBox(inWindowFrames, from = sharedStart, to = sharedEnd)
        val sharedOtherBox = poseBox(other.inWindowFrames, from = sharedStart, to = sharedEnd)
        if (sharedMyBox != null && sharedOtherBox != null) {
            return boxesOverlap(sharedMyBox, sharedOtherBox)
        }
        return false
    }

    companion object {
        private const val TEMPORAL_IOU_THRESHOLD = 0.5
        private const val TEMPORAL_CONTAINMENT_THRESHOLD = 0.7
        private const val SPATIAL_IOU_THRESHOLD = 0.3
        private const val SPATIAL_CONTAINMENT_THRESHOLD = 0.7
        private const val SPATIAL_CONTAINMENT_MIN_IOU = 0.15

        private fun boxesOverlap(first: NormalizedRect, second: NormalizedRect): Boolean {
            val iou = PersonTracker.overlap(first, second)
            if (iou >= SPATIAL_IOU_THRESHOLD) return true
            return iou >= SPATIAL_CONTAINMENT_MIN_IOU && boxContainment(first, second) >= SPATIAL_CONTAINMENT_THRESHOLD
        }

        private fun poseBox(
            frames: List<PoseFrameResult>,
            from: TimeInterval? = null,
            to: TimeInterval? = null,
        ): NormalizedRect? {
            val filtered = if (from != null && to != null) {
                frames.filter { it.timestamp >= from && it.timestamp <= to }
            } else {
                frames
            }
            val points = CropRectCalculator.locatedPoints(filtered)
            val first = points.firstOrNull() ?: return null
            var minX = first.x.toFloat()
            var maxX = first.x.toFloat()
            var minY = first.y.toFloat()
            var maxY = first.y.toFloat()
            for (index in 1 until points.size) {
                val x = points[index].x.toFloat()
                val y = points[index].y.toFloat()
                minX = minOf(minX, x)
                maxX = maxOf(maxX, x)
                minY = minOf(minY, y)
                maxY = maxOf(maxY, y)
            }
            return NormalizedRect(minX = minX, maxX = maxX, minY = minY, maxY = maxY)
        }

        private fun boxContainment(first: NormalizedRect, second: NormalizedRect): Double {
            val width = maxOf(0.0, (minOf(first.maxX, second.maxX) - maxOf(first.minX, second.minX)).toDouble())
            val height = maxOf(0.0, (minOf(first.maxY, second.maxY) - maxOf(first.minY, second.minY)).toDouble())
            val intersection = width * height
            val smaller = minOf(
                maxOf(0f, first.width).toDouble() * maxOf(0f, first.height).toDouble(),
                maxOf(0f, second.width).toDouble() * maxOf(0f, second.height).toDouble(),
            )
            return if (smaller > 0.0) intersection / smaller else 0.0
        }
    }
}
