package org.quesel

import java.util.ArrayDeque

/**
 * Runs submitted tasks one at a time, in submission order, on [App.io]. There is no thread of its
 * own: the first submission schedules a drain task on the pool, and that task takes the next task
 * under the lock and runs it, so a cached pool cannot let a later task overtake an earlier one.
 */
class SerialQueue {
    private val lock = Any()
    private val tasks = ArrayDeque<() -> Unit>()
    private var draining = false

    fun submit(task: () -> Unit) {
        synchronized(lock) {
            tasks.addLast(task)
            if (draining) return
            draining = true
        }
        App.io.execute { drain() }
    }

    private fun drain() {
        while (true) {
            val task = synchronized(lock) {
                tasks.pollFirst() ?: run { draining = false; null }
            } ?: return
            // A task owns its failure handling (the callers report it); one bad task must not
            // leave the queue marked as draining with work that never runs.
            runCatching { task() }
        }
    }
}
