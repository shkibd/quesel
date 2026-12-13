package org.quesel.core.net

import java.io.InterruptedIOException
import java.net.SocketTimeoutException
import java.util.concurrent.Callable
import java.util.concurrent.CancellationException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask

/**
 * Identical requests in flight answered once. The caller that runs a request owns it; the others
 * wait for its answer. An owner that gives up (its own job was superseded, so its computation
 * throws [CancellationException] or is interrupted) is not a failure of the request: a waiter that
 * is still wanted then runs the request itself instead of inheriting the owner's cancellation.
 */
class SingleFlight<K : Any> {
    private val inflight = ConcurrentHashMap<K, FutureTask<Any>>()

    /**
     * The answer of [compute] for [key], computed once for concurrent callers. [onOwnResult] is
     * called only by the caller whose own [compute] produced the answer (the one that may store it).
     */
    @Suppress("UNCHECKED_CAST")
    fun <T : Any> run(key: K, compute: () -> T, onOwnResult: (T) -> Unit = {}): T {
        while (true) {
            val task = FutureTask(Callable<Any> { compute() })
            val existing = inflight.putIfAbsent(key, task)
            if (existing == null) {
                try {
                    task.run()
                    val v = unwrap(task) as T
                    onOwnResult(v)
                    return v
                } finally {
                    // Only this task's entry: a waiter may already have replaced an abandoned one.
                    inflight.remove(key, task)
                }
            }
            try {
                // The waiter's own interruption is not caught here: it propagates as it is.
                return existing.get() as T
            } catch (e: ExecutionException) {
                val cause = e.cause ?: e
                if (!ownerGaveUp(cause)) throw cause
                // The owner's job was superseded, not this one: drop its entry and run it again.
                // A waiter that is itself cancelled stops there, in its own compute.
                inflight.remove(key, existing)
            }
        }
    }

    private fun unwrap(task: FutureTask<Any>): Any = try {
        task.get()
    } catch (e: ExecutionException) {
        throw e.cause ?: e
    }

    /**
     * The owner's own job ended, not the request. A [SocketTimeoutException] is an
     * [InterruptedIOException] too, but it is the transport failing, possibly after the provider
     * already received the body: every waiter shares it instead of sending the request again.
     */
    private fun ownerGaveUp(t: Throwable) =
        t is CancellationException || t is InterruptedException ||
            (t is InterruptedIOException && t !is SocketTimeoutException)
}
