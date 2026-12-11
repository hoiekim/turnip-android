package com.hoiekim.turnip.processing

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.hoiekim.turnip.designsystem.*
import com.hoiekim.turnip.media.*
import com.hoiekim.turnip.settings.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.coroutines.ContinuationInterceptor
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.cancellation.CancellationException

/**
 * The processing screen's state machine.
 *
 * Owns the pipeline job: [cancel] stops it and returns the screen to [State.Idle], so a run never outlives its
 * screen and returning to a cancelled run starts a fresh one rather than finding a progress bar with nothing behind
 * it. Cancellation is cooperative — the sampler loop checks between frames — so cancel returns immediately while
 * the in-flight frame finishes; [runGeneration] is what keeps that frame's trailing progress report from repainting
 * the screen the user just left.
 *
 * State is Compose snapshot state, written on the main thread ([scope]'s dispatcher). [close] ends the scope when
 * the screen goes for good.
 */
class ProcessingViewModel(
    private val runner: ProcessingRunning = ProcessingPipeline(),
    private val announce: AccessibilityAnnouncing = ::postAccessibilityAnnouncement,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
) {
    sealed class State {
        data object Idle : State()

        data class Processing(val value: ProcessingProgress) : State()

        data object Succeeded : State()

        data class Failed(val message: String) : State()
    }

    var state: State by mutableStateOf(State.Idle)
        private set
    var result: ProcessingResult? by mutableStateOf(null)
        private set

    /**
     * Drives the navigation to the success destination once a run finishes — including a run that detected zero
     * tricks: its empty [ProcessingResult] still navigates, and Clip List itself says "No tricks found".
     */
    var isShowingClips: Boolean by mutableStateOf(false)

    val isRunning: Boolean
        get() = when (state) {
            State.Idle, is State.Processing -> true
            State.Succeeded, is State.Failed -> false
        }

    /** Where the run's reports land: the main thread, as `MainActor.run` hops on iOS. */
    private val mainContext: CoroutineContext = scope.coroutineContext[ContinuationInterceptor] ?: Dispatchers.Main

    private var runTask: Job? = null

    /**
     * Identifies the run each callback belongs to. A cancelled run keeps decoding its in-flight frame and reports
     * progress afterwards; without this, that report would drive the state machine back to [State.Processing] behind
     * a screen that has no run.
     */
    private var runGeneration = 0

    /**
     * The quarter of the run already spoken, null before a run's first report. Reset with the state machine so a
     * retry speaks its own progress from the start rather than resuming the previous attempt's position.
     */
    private var lastAnnouncedMilestone: Int? = null

    /**
     * Starts the pipeline. Only a fresh view model starts: ignored unless the state is [State.Idle], so re-appearing
     * the screen (the view's launch effect fires on every appear) never re-runs a finished run. [cancel] and [retry]
     * both reset to [State.Idle], so returning to a cancelled run and retrying a failed one still flow through here.
     *
     * The job is checked too, not just the state: a run that has not yet reported its first frame is still
     * [State.Idle], and a second `start` in that gap would orphan it.
     *
     * [people] is the person mode chosen on the screen when the user tapped to start.
     */
    fun start(video: SelectedVideo, people: PersonMode = PersonMode.one) {
        if (runTask != null || state != State.Idle) return
        runGeneration += 1
        val generation = runGeneration
        val runner = runner
        runTask = scope.launch {
            try {
                val result = runner.run(video, people) { progress ->
                    withContext(mainContext) { apply(progress, generation) }
                }
                finish(result, generation)
            } catch (e: CancellationException) {
                // Cancel already returned the screen to idle; there is nothing to show.
            } catch (e: Exception) {
                fail(e.message ?: e.toString(), generation)
            }
        }
    }

    /**
     * Goes straight to the clip list with no clips and no pose frames, leaving the video un-analyzed: the user cuts
     * clips by hand there, or analyzes from it after all ([analyzeFromClips]). Same guard as [start] — only an idle
     * screen with no run in flight can skip. Lands in [State.Succeeded] rather than staying [State.Idle]: pushing the
     * destination disappears this screen, whose [cancel] wipes [result] and [isShowingClips] from any running state,
     * and [State.Idle] counts as running.
     */
    fun skipAnalysis(video: SelectedVideo) {
        if (runTask != null || state != State.Idle) return
        runGeneration += 1
        result = ProcessingResult(
            detection = DetectedClips(clips = emptyList(), poseFrames = emptyList()),
            asset = video.asset,
            analysisSkipped = true,
        )
        state = State.Succeeded
        isShowingClips = true
    }

    /**
     * Leaves the clip list this screen pushed and runs the analysis: an empty Clip List's "Analyze clips". Only from
     * [State.Succeeded], the one state with the list pushed. The state is out of [State.Succeeded] by the time the
     * screen sees [isShowingClips] clear, so its pop to Home on a dismissed list doesn't fire. [result] stays until
     * the run replaces it: the list is still sliding away, built from it.
     */
    fun analyzeFromClips(video: SelectedVideo, people: PersonMode = PersonMode.one) {
        if (state != State.Succeeded) return
        runTask?.cancel()
        runTask = null
        lastAnnouncedMilestone = null
        state = State.Idle
        isShowingClips = false
        start(video, people)
    }

    /**
     * Stops an in-flight run and returns the screen to [State.Idle]. A cancel after the run has already reached a
     * terminal state is a no-op: the view cancels on disappear, and pushing the success destination disappears this
     * screen, so wiping [result] there would pop the destination the user is looking at.
     */
    fun cancel() {
        runTask?.cancel()
        runTask = null
        runGeneration += 1
        lastAnnouncedMilestone = null
        if (!isRunning) return
        state = State.Idle
        result = null
        isShowingClips = false
    }

    /** Restarts after a failure, in the person mode the screen shows when Retry is tapped. */
    fun retry(video: SelectedVideo, people: PersonMode = PersonMode.one) {
        if (isRunning) return
        runTask?.cancel()
        runTask = null
        runGeneration += 1
        lastAnnouncedMilestone = null
        state = State.Idle
        result = null
        isShowingClips = false
        start(video, people)
    }

    /** Ends the view model's scope, and with it any run: what Swift's `deinit` leaves to the released task. */
    fun close() {
        scope.cancel()
    }

    private fun apply(progress: ProcessingProgress, generation: Int) {
        if (generation != runGeneration) return
        state = State.Processing(progress)
        val spoken = ProcessingAnnouncements.progressAnnouncement(progress, lastAnnouncedMilestone) ?: return
        lastAnnouncedMilestone = spoken.milestone
        announce(spoken.message)
    }

    private fun finish(result: ProcessingResult, generation: Int) {
        if (generation != runGeneration) return
        this.result = result
        state = State.Succeeded
        isShowingClips = true
    }

    private fun fail(message: String, generation: Int) {
        if (generation != runGeneration) return
        state = State.Failed(message)
        announce(ProcessingAnnouncements.failureAnnouncement(message))
    }
}
