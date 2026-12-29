package org.quesel.core.live

import java.util.concurrent.Executor

/**
 * Jobs that run one after the other on [pool] while the thread that hands them out goes on with
 * something else. [finish] runs what the pool did not get to yet itself, so it never waits for a
 * free thread, only for a job that is running.
 */
class Alongside(private val pool: Executor) {
    private val lock = Object()
    private val jobs = ArrayDeque<() -> Unit>()
    private var running = false
    private var failure: Exception? = null

    /** [job] runs after those added before it, unless one of them failed. */
    fun add(job: () -> Unit) {
        synchronized(lock) { jobs += job }
        pool.execute { while (step()) Unit }
    }

    /** Returns when every job has run; throws what the first failed one threw. */
    fun finish() {
        while (true) {
            if (step()) continue
            synchronized(lock) {
                if (!running && jobs.isEmpty()) { failure?.let { throw it }; return }
                if (running) lock.wait()
            }
        }
    }

    /** Runs the next job; false when there is none, or another thread is at one and goes on with the rest. */
    private fun step(): Boolean {
        val job = synchronized(lock) {
            if (running || jobs.isEmpty()) return false
            running = true
            jobs.removeFirst()
        }
        var failed: Exception? = null
        try { job() } catch (e: Exception) { failed = e } finally {
            synchronized(lock) {
                if (failed != null) { failure = failed; jobs.clear() }
                running = false
                lock.notifyAll()
            }
        }
        return true
    }
}
