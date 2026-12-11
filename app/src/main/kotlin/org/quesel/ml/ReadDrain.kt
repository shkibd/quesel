package org.quesel.ml

import java.util.concurrent.Future

/**
 * Waits for [futures] to end, ignoring interrupts: a worker inside a native read cannot be
 * aborted, and the caller closes the shared networks as soon as the read throws. The futures
 * must not be cancelled first: a cancelled future reports at once, before the native call ends,
 * and a task cancelled while still queued never runs its own clean-up.
 */
internal fun drainReaders(futures: List<Future<*>>) {
    for (f in futures) {
        while (!f.isDone) try { f.get() } catch (_: InterruptedException) { } catch (_: Exception) { break }
    }
    Thread.currentThread().interrupt()
}
