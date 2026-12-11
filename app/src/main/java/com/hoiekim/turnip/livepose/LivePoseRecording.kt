package com.hoiekim.turnip.livepose

import com.hoiekim.turnip.foundation.AppEnvironment
import com.hoiekim.turnip.foundation.TimeInterval
import com.hoiekim.turnip.pose.DetectedPerson
import com.hoiekim.turnip.pose.MultiPoseFrame
import com.hoiekim.turnip.pose.PoseModelInput
import com.hoiekim.turnip.pose.PoseResultLogger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import java.util.concurrent.atomic.AtomicReference

/**
 * The inference side of one recording: drains a [LivePoseSampleChannel] through the pose model and collects results
 * in dequeue order, which is timestamp order.
 *
 * Owned by the recording, not the camera screen (docs/LIVE_POSE.md "Inference side"): each Record tap makes a new
 * one, and every path that ends a recording either finishes it — the consumer drains and completes seconds later —
 * or cancels it. A consumer that outlives its recording is always the one for that recording.
 *
 * Takes the inference as a function rather than the model so the drain's branches — the error ending, the cancelled
 * ending, the metrics merge — can be exercised with a stub; the model itself only exists on a device with the
 * bundled `.tflite`. The drain runs in [scope] (the app's scope by default: it outlives the screen, as Swift's
 * unstructured `Task` does).
 */
class LivePoseRecording(
    inference: Inference,
    val channel: LivePoseSampleChannel,
    onResult: ResultHandler = {},
    scope: CoroutineScope = AppEnvironment.appScope,
) {
    /** Scores one prepared input: `MoveNetMultiPoseModel.runInference` on the device, a stub in tests. */
    typealias Inference = suspend (PoseModelInput) -> List<DetectedPerson>

    /**
     * Called with each result as soon as it is scored, off the main thread, so a live consumer (the camera preview
     * overlay) can show it while the recording is still running.
     */
    typealias ResultHandler = (MultiPoseFrame) -> Unit

    private val producerMetrics = AtomicReference<LivePoseMetrics?>(null)
    private val drain: Deferred<LivePoseOutcome> = scope.async(Dispatchers.Default) {
        drain(channel, inference, onResult, producerMetrics)
    }

    /** The capture side is done: record what it measured and let the consumer drain. */
    fun finish(metrics: LivePoseMetrics) {
        producerMetrics.set(metrics.copy())
        channel.finish()
    }

    /**
     * Stop as soon as the in-flight sample is scored. [metrics] may be null when the capture side already finished
     * and only the drain is being cut short.
     */
    fun cancel(metrics: LivePoseMetrics?) {
        if (metrics != null) {
            producerMetrics.set(metrics.copy())
        }
        channel.cancel()
    }

    suspend fun outcome(): LivePoseOutcome = drain.await()

    private companion object {
        /**
         * An inference failure also closes the channel — nothing further can be scored — but it is reported through
         * `errorMessage`, and `wasCancelled` stays false: that ending has a review to show, where an abandoned
         * recording has none.
         */
        suspend fun drain(
            channel: LivePoseSampleChannel,
            inference: Inference,
            onResult: ResultHandler,
            producerMetrics: AtomicReference<LivePoseMetrics?>,
        ): LivePoseOutcome {
            val store = PoseFrameStore()
            var inferenceStats = DurationStats()
            var errorMessage: String? = null
            while (true) {
                val sample = channel.next() ?: break
                val start = uptime()
                try {
                    val people = inference(sample.input)
                    inferenceStats = inferenceStats.record(uptime() - start)
                    val result = MultiPoseFrame(
                        frameIndex = sample.frameIndex,
                        timestamp = sample.timestamp,
                        people = people,
                    )
                    PoseResultLogger.log(result.primary)
                    store.append(result)
                    onResult(result)
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    errorMessage = error.message ?: error.toString()
                    channel.cancel()
                }
            }
            try {
                store.flush()
            } catch (error: Exception) {
                if (errorMessage == null) {
                    errorMessage = error.message ?: error.toString()
                }
            }
            val metrics = producerMetrics.get()?.copy() ?: LivePoseMetrics()
            val stats = channel.stats
            metrics.framesKept = stats.pushCount
            metrics.framesInferred = store.count
            metrics.inference = inferenceStats
            metrics.queueDrops = stats.dropCount
            metrics.maxQueueDepth = stats.maxDepth
            metrics.wasCancelled = errorMessage == null && channel.isCancelled
            return LivePoseOutcome(results = store, metrics = metrics, errorMessage = errorMessage)
        }

        /** A monotonic clock in seconds, `ProcessInfo.systemUptime`'s role for timing one inference. */
        fun uptime(): TimeInterval = System.nanoTime() / 1e9
    }
}
