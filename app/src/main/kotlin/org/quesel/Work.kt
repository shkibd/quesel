package org.quesel

import android.os.Handler
import org.quesel.core.work.CancelScope
import java.util.concurrent.Future

/**
 * A cancellable node of interface work: a child of [parent]'s scope plus the main-thread
 * callbacks it posted. Cancelling stops the whole subtree, removes every callback still queued
 * and cancels the futures it owns, so dismissing the overlay leaves nothing running behind it.
 * All Android binding is here; the tree itself is [CancelScope].
 */
class Work(parent: CancelScope? = null, private val handler: Handler = App.main) {
    /** The pure cancellation state; a child of [parent]'s when a parent was given. */
    val scope: CancelScope = parent?.child() ?: CancelScope()

    private val lock = Any()
    private val callbacks = ArrayList<Runnable>()
    /** The scope's single clean-up action, registered on the first post: one entry, not one per callback. */
    private var tracked = false

    val isCancelled: Boolean get() = scope.isCancelled

    fun child(): Work = Work(scope, handler)

    fun cancel() = scope.cancel()

    fun <T : Future<*>> own(future: T): T = scope.own(future)

    /** Posts [action] to the main thread; it does not run after [cancel]. */
    fun post(action: () -> Unit): Runnable = postDelayed(0, action)

    /**
     * Like [post], after [delayMs]. A timeout that may be cut short uses [remove]; a callback
     * that fired drops itself, so a scope that keeps posting (polling) keeps no dead entries.
     */
    fun postDelayed(delayMs: Long, action: () -> Unit): Runnable {
        lateinit var posted: Runnable
        posted = Runnable {
            remove(posted)
            if (!isCancelled) action()
        }
        synchronized(lock) {
            if (!tracked) {
                tracked = true
                scope.onCancel {
                    val queued = synchronized(lock) { ArrayList(callbacks).also { callbacks.clear() } }
                    queued.forEach { handler.removeCallbacks(it) }
                }
            }
            if (isCancelled) return posted
            callbacks += posted
            handler.postDelayed(posted, delayMs)
        }
        return posted
    }

    /** Removes [runnable] whether it is still queued or was already running. */
    fun remove(runnable: Runnable) {
        synchronized(lock) { callbacks -= runnable }
        handler.removeCallbacks(runnable)
    }
}

/**
 * The current generation of one interaction (a selection, a tap): [next] cancels the previous
 * generation's whole scope and returns a fresh child of [root]. Work that belongs to an
 * interaction hangs off the returned [Work], so no caller has to predict a generation number.
 */
class Generation(private val root: Work) {
    private val lock = Any()
    private var current: Work = root.child()

    fun current(): Work = synchronized(lock) { current }

    fun next(): Work {
        val (previous, fresh) = synchronized(lock) {
            val old = current
            val next = root.child()
            current = next
            old to next
        }
        previous.cancel()
        return fresh
    }
}
