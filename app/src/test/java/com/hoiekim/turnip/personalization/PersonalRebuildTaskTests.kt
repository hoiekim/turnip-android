package com.hoiekim.turnip.personalization

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The rebuild's requests by `BGTaskScheduler`'s rules over WorkManager's unique work. No iOS counterpart: on iOS the
 * system keeps these rules itself, and Android keeps them in [PersonalRebuildRequests].
 */
class PersonalRebuildTaskTests {
    /** What the requests asked of the queue, in order. */
    private class RecordingQueue : PersonalRebuildRequests.RebuildQueue {
        val calls = mutableListOf<String>()

        override fun enqueue(afterCurrent: Boolean) {
            calls.add(if (afterCurrent) "enqueue after current" else "enqueue")
        }

        override fun cancelQueued() {
            calls.add("cancel")
        }
    }

    @Test
    fun testTheIdentifierIsTheIOSTasks() {
        assertEquals("com.hoiekim.turnip.personal-rebuild", PersonalRebuildTask.identifier)
    }

    @Test
    fun testWithNoRunGoingAScheduleQueuesARunAndACancelDropsIt() {
        val queue = RecordingQueue()
        val requests = PersonalRebuildRequests(queue)
        requests.schedule()
        requests.cancel()
        assertEquals(listOf("enqueue", "cancel"), queue.calls)
    }

    /** A rebuild that finishes asks for nothing more. */
    @Test
    fun testAFinishedRunQueuesNothing() = runTest {
        val queue = RecordingQueue()
        val requests = PersonalRebuildRequests(queue)
        val succeeded = requests.run(isStopped = { false }) { true }
        assertTrue(succeeded)
        assertEquals(emptyList<String>(), queue.calls)
    }

    /** A request made while the rebuild runs waits for the run to end, rather than replacing it. */
    @Test
    fun testAScheduleDuringARunQueuesTheNextBehindIt() = runTest {
        val queue = RecordingQueue()
        val requests = PersonalRebuildRequests(queue)
        val succeeded = requests.run(isStopped = { false }) {
            requests.schedule()
            assertEquals("nothing queued while it runs", emptyList<String>(), queue.calls)
            false
        }
        assertTrue("the run behind it would fail with it", succeeded)
        assertEquals(listOf("enqueue after current"), queue.calls)
    }

    /** Calling the requests off drops what was asked for during the run, never the run itself. */
    @Test
    fun testACancelDuringARunDropsTheRequestMadeDuringIt() = runTest {
        val queue = RecordingQueue()
        val requests = PersonalRebuildRequests(queue)
        val succeeded = requests.run(isStopped = { false }) {
            requests.schedule()
            requests.cancel()
            true
        }
        assertTrue(succeeded)
        assertEquals(emptyList<String>(), queue.calls)
    }

    /** Work the system stopped runs again by the system's own retry, so it queues nothing behind itself. */
    @Test
    fun testAStoppedRunLeavesTheRetryToTheSystem() = runTest {
        val queue = RecordingQueue()
        val requests = PersonalRebuildRequests(queue)
        val succeeded = requests.run(isStopped = { true }) {
            requests.schedule()
            false
        }
        assertFalse(succeeded)
        assertEquals(emptyList<String>(), queue.calls)
    }

    /** Once the run ends, a request queues a run of its own again. */
    @Test
    fun testAfterARunAScheduleQueuesAgain() = runTest {
        val queue = RecordingQueue()
        val requests = PersonalRebuildRequests(queue)
        val started = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Boolean>()
        val run = async {
            requests.run(isStopped = { false }) {
                started.complete(Unit)
                finish.await()
            }
        }
        started.await()
        requests.schedule()
        finish.complete(true)
        assertTrue(run.await())
        requests.schedule()
        assertEquals(listOf("enqueue after current", "enqueue"), queue.calls)
    }
}
