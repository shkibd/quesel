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
            try {
                task()
            } catch (e: Exception) {
                // A task owns its failure handling (the callers report it); one bad task must not
                // stop the tasks after it. Unexpected here, so debug builds say so.
                if (BuildConfig.DEBUG) android.util.Log.w("Quesel", "queued task failed", e)
            } catch (t: Throwable) {
                // An Error ends this drain: hand the rest to a new one, then let it crash.
                val more = synchronized(lock) { tasks.isNotEmpty().also { draining = it } }
                if (more) App.io.execute { drain() }
                throw t
            }
        }
    }
}
