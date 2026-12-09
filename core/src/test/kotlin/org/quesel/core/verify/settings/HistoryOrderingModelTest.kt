package org.quesel.core.verify.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.ArrayDeque
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Independent verification of the ordering guarantee the fixed history store gets from its serial
 * queue: tasks run one at a time in submission order even though `App.io` is a cached pool.
 *
 * The first version of this test modelled a bare lock over the cached pool and failed, which was
 * the evidence for the defect. It now models the fixed mechanism (a lock-guarded deque plus a
 * drain task, [org.quesel.SerialQueue] in the app) and asserts the promised order.
 */
class HistoryOrderingModelTest {
    /** The same sequential-executor pattern as `org.quesel.SerialQueue`, with an injected pool. */
    private class SerialQueue(private val pool: Executor) {
        private val lock = Any()
        private val tasks = ArrayDeque<() -> Unit>()
        private var draining = false

        fun submit(task: () -> Unit) {
            synchronized(lock) {
                tasks.addLast(task)
                if (draining) return
                draining = true
            }
            pool.execute { drain() }
        }

        private fun drain() {
            while (true) {
                val task = synchronized(lock) {
                    tasks.pollFirst() ?: run { draining = false; null }
                } ?: return
                task()
            }
        }
    }

    @Test
    fun serialQueueKeepsSubmissionOrder() {
        val pool = Executors.newCachedThreadPool()
        val queue = SerialQueue(pool)
        val order = Collections.synchronizedList(ArrayList<String>())
        val firstStarted = CountDownLatch(1)
        val releaseFirst = CountDownLatch(1)
        val done = CountDownLatch(2)

        // Submitted first, then made to wait before it records: a later task must still not run.
        queue.submit {
            firstStarted.countDown()
            releaseFirst.await()
            order += "record"
            done.countDown()
        }
        firstStarted.await()
        queue.submit {
            order += "clear"
            done.countDown()
        }
        assertEquals("the queue holds the later task behind the running one", listOf<String>(), order.toList())

        releaseFirst.countDown()
        assertTrue("both tasks ran", done.await(5, TimeUnit.SECONDS))
        pool.shutdown()

        // What HistoryStore promises its callers, and what a serialised queue gives.
        assertEquals(listOf("record", "clear"), order.toList())
    }
}
