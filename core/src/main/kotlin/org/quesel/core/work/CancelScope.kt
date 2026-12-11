package org.quesel.core.work

import java.util.concurrent.CompletionStage
import java.util.concurrent.Future

/**
 * One node in a tree of cancellable work. Cancelling a node cancels its children, including
 * children created after it was cancelled, and runs the clean-up actions registered with
 * [onCancel] (a future to cancel, a posted callback to remove). A node holds no thread; every
 * method is safe from any thread. Cancelling is idempotent and a child's cancellation never
 * reaches its parent.
 */
class CancelScope {
    private val lock = Any()
    /** Written under [lock]; read without it so a polling decode loop pays nothing. */
    @Volatile private var cancelled = false
    /** The scope this one was created from; cleared when this scope is cancelled. */
    @Volatile private var parent: CancelScope? = null
    private val children = ArrayList<CancelScope>()
    private val actions = ArrayList<Entry>()

    val isCancelled: Boolean get() = cancelled

    /**
     * A node that is cancelled with this one. A child created after this scope was cancelled is
     * born cancelled, so work started late cannot outlive the interaction it belongs to. A child
     * that is cancelled unlinks itself, so a long-lived scope keeps only live children.
     */
    fun child(): CancelScope {
        val child = CancelScope()
        val parentCancelled = synchronized(lock) {
            if (cancelled) true else { child.parent = this; children += child; false }
        }
        if (parentCancelled) child.cancel()
        return child
    }

    /**
     * Runs [action] once when this scope (or an ancestor) is cancelled, or at once when it
     * already was. The returned handle removes the action while it is still registered; a
     * callback that has fired uses it so a long-lived scope keeps no dead entries.
     */
    fun onCancel(action: () -> Unit): () -> Unit {
        val entry = Entry(action)
        val alreadyCancelled = synchronized(lock) {
            if (cancelled) true else { actions += entry; false }
        }
        if (!alreadyCancelled) return { synchronized(lock) { actions -= entry } }
        runAction(entry)
        return {}
    }

    /** Registers [future] so that cancelling this scope cancels it (and interrupts it, when it runs). */
    fun <T : Future<*>> own(future: T): T {
        if (future.isDone) return future
        val remove = onCancel { if (!future.isDone) future.cancel(true) }
        // CompletionStage can tell us the moment the future ends (normally, exceptionally or by
        // cancellation), so a long-lived scope drops the entry instead of holding it until it is
        // cancelled itself.
        if (future is CompletionStage<*>) future.whenComplete { _, _ -> remove() }
        return future
    }

    /** Cancels this scope and every child, then runs the clean-up actions; later calls do nothing. */
    fun cancel() {
        val kids: List<CancelScope>
        val pending: List<Entry>
        val from: CancelScope?
        synchronized(lock) {
            if (cancelled) return
            cancelled = true
            from = parent
            parent = null
            kids = ArrayList(children)
            children.clear()
            pending = ArrayList(actions)
            actions.clear()
        }
        // A cancelled child must not stay in a long-lived parent: one overlay session creates a
        // new generation for every interaction. Called outside the lock, so no lock is held while
        // another scope's code runs.
        from?.unlink(this)
        for (child in kids) child.cancel()
        for (entry in pending) runAction(entry)
    }

    /** Drops a child that cancelled itself; the parent's list is the only place it could be retained. */
    private fun unlink(child: CancelScope) {
        synchronized(lock) { children -= child }
    }

    private fun runAction(entry: Entry) {
        try {
            entry.action()
        } catch (e: Exception) {
            // A clean-up that fails (a custom Future's cancel) must not leave the others queued.
            // The action can only stop work, so there is no result to report it with.
        }
    }

    private class Entry(val action: () -> Unit)
}
