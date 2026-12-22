package org.quesel

import android.os.Process
import java.util.concurrent.ExecutorService
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * [runCatching] for failures that are expected and handled: it catches exceptions only, so an
 * Error (OutOfMemoryError, a missing native symbol) still crashes and gets seen instead of
 * leaving the process in a broken state. Use it in place of runCatching in new code.
 */
inline fun <T> runSafely(block: () -> T): Result<T> =
    try { Result.success(block()) } catch (e: Exception) { Result.failure(e) }

/**
 * A pool of up to [threads] daemon threads that all exit after [idleSeconds] without work, so the
 * always-running accessibility service keeps no idle threads (and their stacks) between uses.
 * Tasks beyond [threads] wait in the queue. [background] lowers every thread to
 * THREAD_PRIORITY_BACKGROUND: use it only for work nobody is waiting for ([App.bg]); work the
 * user waits for goes to [App.work] at default priority. [priority] sets another one.
 */
fun idlePool(name: String, threads: Int, idleSeconds: Long = 30, background: Boolean = false,
             priority: Int? = if (background) Process.THREAD_PRIORITY_BACKGROUND else null): ExecutorService =
    ThreadPoolExecutor(threads, threads, idleSeconds, TimeUnit.SECONDS, LinkedBlockingQueue()) { r ->
        Thread({
            if (priority != null) Process.setThreadPriority(priority)
            r.run()
        }, name).apply { isDaemon = true }
    }.apply { allowCoreThreadTimeOut(true) }
