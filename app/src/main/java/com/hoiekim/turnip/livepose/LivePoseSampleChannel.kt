package com.hoiekim.turnip.livepose

import com.hoiekim.turnip.foundation.TimeInterval
import com.hoiekim.turnip.pose.PoseModelInput
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.suspendCancellableCoroutine
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlin.coroutines.resume

/**
 * One kept live frame, already reduced to its model input. Holds no reference to the image it came from, so the
 * analysis use case can recycle that buffer as soon as the analyzer closes it.
 */
data class LivePoseSample(
    /**
     * The frame's approximate index in the written file: file-relative time × capture frame rate. Approximate
     * because the live path never sees the file's own sample numbering.
     */
    val frameIndex: Int,
    /** File-relative, see [LivePoseTimestampAnchor]. */
    val timestamp: TimeInterval,
    val input: PoseModelInput,
)

/**
 * The hand-off between the analysis thread (a synchronous analyzer callback that cannot suspend) and the inference
 * consumer (a coroutine loop). A [BoundedSampleQueue] under a lock, plus one parked continuation for the consumer to
 * wait on when the queue is empty.
 *
 * Single consumer by contract: exactly one [LivePoseRecording] drains a channel, so at most one [next] is ever in
 * flight. [finish] lets the consumer drain what is queued and then return null — inference is allowed to lag behind
 * the recording and finish after it. [cancel] empties the queue first, so the consumer returns null immediately after
 * the sample it is on.
 */
class LivePoseSampleChannel(capacity: Int = defaultCapacity) {
    data class Stats(
        val dropCount: Int,
        val maxDepth: Int,
        val pushCount: Int,
    )

    private val lock = ReentrantLock()
    private val queue = BoundedSampleQueue<LivePoseSample>(capacity)
    private var waiter: CancellableContinuation<LivePoseSample?>? = null
    private var isFinished = false
    private var cancelled = false

    val stats: Stats
        get() = lock.withLock { Stats(queue.dropCount, queue.maxDepth, queue.pushCount) }

    val isCancelled: Boolean
        get() = lock.withLock { cancelled }

    /**
     * Producer side. A push after [finish] or [cancel] is dropped silently and left out of `stats.pushCount`, which
     * the recording reports as its kept count: the recording it belonged to is over.
     */
    fun push(sample: LivePoseSample) {
        val handoff = lock.withLock {
            if (isFinished) return@withLock null
            queue.push(sample)
            val parked = waiter ?: return@withLock null
            val next = queue.pop() ?: return@withLock null
            waiter = null
            parked to next
        }
        handoff?.first?.resume(handoff.second)
    }

    /**
     * Consumer side: the oldest queued sample, waiting for one if the queue is empty; null once the channel is
     * finished and drained, or cancelled.
     */
    suspend fun next(): LivePoseSample? = suspendCancellableCoroutine { continuation ->
        val ready: Pair<Boolean, LivePoseSample?> = lock.withLock {
            val sample = queue.pop()
            when {
                sample != null -> true to sample
                isFinished -> true to null
                else -> {
                    check(waiter == null) { "LivePoseSampleChannel has one consumer; a second next() is a bug" }
                    waiter = continuation
                    false to null
                }
            }
        }
        if (ready.first) {
            continuation.resume(ready.second)
        } else {
            // A consumer cancelled while parked leaves; nothing else would ever clear its continuation.
            continuation.invokeOnCancellation {
                lock.withLock { if (waiter === continuation) waiter = null }
            }
        }
    }

    /** No more pushes will come; the consumer drains what is queued, then sees null. */
    fun finish() {
        close(discardingQueued = false)
    }

    /** Nothing queued will be consumed; the consumer sees null as soon as it asks. */
    fun cancel() {
        close(discardingQueued = true)
    }

    private fun close(discardingQueued: Boolean) {
        val parked = lock.withLock {
            isFinished = true
            if (discardingQueued) {
                cancelled = true
                queue.removeAll()
            }
            val parked = waiter
            waiter = null
            parked
        }
        // A parked waiter means the queue was already empty, so there is nothing left to drain.
        parked?.resume(null)
    }

    companion object {
        /**
         * 30 samples ≈ 3 s at the normal rate and ≈ 7.7 MB of tensors: a few seconds of lag before the oldest work
         * is shed, small enough that shedding is what happens instead of memory growth.
         */
        const val defaultCapacity: Int = 30
    }
}
