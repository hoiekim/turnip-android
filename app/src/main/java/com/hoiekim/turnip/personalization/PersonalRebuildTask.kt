package com.hoiekim.turnip.personalization

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.hoiekim.turnip.foundation.AppEnvironment
import com.hoiekim.turnip.foundation.TurnipLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Runs the personal layer's rebuild as deferrable WorkManager work while the device charges and sits idle
 * (`docs/PERSONALIZATION_DESIGN.md` §6.2), the counterpart of iOS's `BGProcessingTask` on external power: work the
 * user never waits on. It is unique work named by [identifier], iOS's task identifier, so there is at most one
 * request at a time, as `BGTaskScheduler` keeps one per identifier.
 */
object PersonalRebuildTask {
    const val identifier = "com.hoiekim.turnip.personal-rebuild"

    private val logger = TurnipLog("Personalization")

    /** The requests the layer makes, kept by `BGTaskScheduler`'s rules over WorkManager. */
    internal val requests = PersonalRebuildRequests(WorkManagerRebuildQueue)

    val scheduler = PersonalRebuildScheduler(schedule = { requests.schedule() }, cancel = { requests.cancel() })

    /**
     * Called as the app launches, as on iOS, where the task has to be registered before launch finishes for the
     * system to hand it back. WorkManager finds [PersonalRebuildWorker] by its class name and keeps a request across
     * launches itself, so all there is to do here is check that WorkManager is there to ask.
     */
    fun register() {
        if (!WorkManager.isInitialized()) {
            logger.error("Personal rebuild task didn't register")
        }
    }

    /** WorkManager's unique work, as the queue [requests] drives. */
    private object WorkManagerRebuildQueue : PersonalRebuildRequests.RebuildQueue {
        override fun enqueue(afterCurrent: Boolean) {
            val request = OneTimeWorkRequestBuilder<PersonalRebuildWorker>()
                .setConstraints(
                    Constraints.Builder()
                        .setRequiresCharging(true)
                        .setRequiresDeviceIdle(true)
                        .build(),
                )
                .build()
            // A request made while the rebuild runs goes behind it; any other is dropped while one is waiting.
            val policy = if (afterCurrent) ExistingWorkPolicy.APPEND_OR_REPLACE else ExistingWorkPolicy.KEEP
            try {
                WorkManager.getInstance(AppEnvironment.appContext).enqueueUniqueWork(identifier, policy, request)
            } catch (error: Exception) {
                // The next time the layer finds work outstanding it asks again.
                logger.notice("Personal rebuild not scheduled: ${error.message}")
            }
        }

        override fun cancelQueued() {
            try {
                WorkManager.getInstance(AppEnvironment.appContext).cancelUniqueWork(identifier)
            } catch (error: Exception) {
                logger.notice("Personal rebuild not cancelled: ${error.message}")
            }
        }
    }
}

/**
 * The rebuild run as WorkManager hands it back: [PersonalLayer.rebuild] on the main thread, stopping between poses
 * once WorkManager stops the work (the charger unplugged, the device in use). Stopped work WorkManager runs again
 * itself; a rebuild that stopped on its own (the device hot) has asked for another run through the layer's scheduler.
 */
class PersonalRebuildWorker(
    context: Context,
    parameters: WorkerParameters,
) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        val succeeded = PersonalRebuildTask.requests.run(isStopped = { isStopped }) {
            withContext(Dispatchers.Main) { PersonalLayer.shared.rebuild { isStopped } }
        }
        return if (succeeded) Result.success() else Result.failure()
    }
}

/**
 * The rebuild's requests by `BGTaskScheduler`'s rules, over a queue of unique work: at most one waiting; a request made
 * while the rebuild runs waits for the run to end rather than replacing it; and calling the requests off drops what is
 * waiting, never the run in progress, which finds its own way out. Plain logic over [RebuildQueue], so the decisions
 * are tested without WorkManager.
 */
class PersonalRebuildRequests(private val queue: RebuildQueue) {
    interface RebuildQueue {
        /**
         * Queues the rebuild, unless a request is already waiting; [afterCurrent] queues it behind the run now
         * going.
         */
        fun enqueue(afterCurrent: Boolean)

        /** Drops the waiting request. */
        fun cancelQueued()
    }

    private val lock = ReentrantLock()
    private var isRunning = false
    private var isRequestedAgain = false

    /** The layer has rebuild work outstanding. */
    fun schedule() {
        lock.withLock {
            if (isRunning) isRequestedAgain = true else queue.enqueue(afterCurrent = false)
        }
    }

    /** The layer has none: the rebuild finished, or the toggle went off. */
    fun cancel() {
        lock.withLock {
            if (isRunning) isRequestedAgain = false else queue.cancelQueued()
        }
    }

    /**
     * Runs [rebuild] as the run in progress, then queues another behind it when one was asked for meanwhile, unless
     * the system stopped this one ([isStopped]) and runs it again itself. Returns whether the run counts as a success:
     * it finished, or another run is queued behind it, which a failed run would take down with it.
     */
    suspend fun run(isStopped: () -> Boolean, rebuild: suspend () -> Boolean): Boolean {
        lock.withLock {
            isRunning = true
            isRequestedAgain = false
        }
        var finished = false
        var queuedAgain = false
        try {
            finished = rebuild()
        } finally {
            lock.withLock {
                isRunning = false
                queuedAgain = isRequestedAgain && !isStopped()
                isRequestedAgain = false
                if (queuedAgain) queue.enqueue(afterCurrent = true)
            }
        }
        return finished || queuedAgain
    }
}
