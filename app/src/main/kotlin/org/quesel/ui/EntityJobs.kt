package org.quesel.ui

import android.os.SystemClock
import org.quesel.App
import org.quesel.runSafely
import org.quesel.core.text.ClassifierBackoff

/**
 * The optional platform-classifier lane behind [EntityFinder]. One call is in flight on [App.bg]
 * at a time and a newer selection replaces the one waiting, so stale text and callbacks are
 * dropped before the classifier starts. [ClassifierBackoff] stops the calls for a while after
 * repeated timeouts, and the local patterns answer meanwhile. The quick pass runs on [App.work]
 * and publishes by itself. State is process-local and cleared with the overlay.
 */
internal class EntityJobs(
    private val quickKey: (String) -> String,
    private val slowKey: (String) -> String,
    private val quick: (String) -> List<EntityFinder.Action>,
    private val slow: (String, Boolean) -> Pair<List<EntityFinder.Action>, Long>,
) {
    private val lock = Any()
    private val quickCache = LinkedHashMap<String, List<EntityFinder.Action>>()
    private val slowCache = LinkedHashMap<String, List<EntityFinder.Action>>()
    private var session = 0
    private var pending: Request? = null
    private var active: Request? = null
    private var running = false
    @Volatile private var classifier = ClassifierBackoff.State()

    /**
     * One waiting pass. [done] is nulled by [clear], so a classifier blocked on a dismissed
     * overlay does not keep its activity (or its listener) alive until the system timeout.
     */
    private class Request(val quick: String, val slow: String, val session: Int) {
        @Volatile var done: ((List<EntityFinder.Action>) -> Unit)? = null
    }

    fun cached(text: String): List<EntityFinder.Action> = cached(quickKey(text), slowKey(text))

    private fun cached(q: String, s: String): List<EntityFinder.Action> =
        synchronized(lock) { merge(quickCache[q].orEmpty(), slowCache[s].orEmpty()) }

    /** The quick pass now (on [App.work] when uncached) and the slow pass when it answers. */
    fun async(text: String, callback: (List<EntityFinder.Action>) -> Unit) {
        val q = quickKey(text)
        val s = slowKey(text)
        val my: Int
        var quickCached = false
        var slowCached = false
        synchronized(lock) {
            my = session
            quickCached = quickCache.containsKey(q)
            slowCached = slowCache.containsKey(s)
        }
        if (quickCached) App.ui { if (current(my)) callback(cached(q, s)) }
        else App.work.execute {
            if (!current(my)) return@execute
            val list = runSafely { quick(q) }.getOrDefault(emptyList())
            synchronized(lock) {
                if (my != session) return@synchronized
                quickCache[q] = list
                while (quickCache.size > CACHE) quickCache.remove(quickCache.keys.first())
            }
            App.ui { if (current(my)) callback(cached(q, s)) }
        }
        if (slowCached) return
        val start = synchronized(lock) {
            if (my != session || slowCache.containsKey(s)) false
            else {
                // The previous listener (waiting or still in a classifier call) is superseded: its
                // answer is either cached for the new request or dropped.
                active?.done = null
                pending = Request(q, s, my).apply { done = callback }
                if (!running) { running = true; true } else false
            }
        }
        if (start) App.bg.execute { slowLoop() }
    }

    /** Computes what [async] would add and calls [done] on the UI thread when it answers. */
    fun prefetch(text: String, done: () -> Unit) {
        val q = quickKey(text)
        val s = slowKey(text)
        if (synchronized(lock) { quickCache.containsKey(q) && slowCache.containsKey(s) }) return
        async(text) { done() }
    }

    /** Drops the caches, the pending request and a running request's listener; it publishes nothing. */
    fun clear() {
        synchronized(lock) {
            session++
            quickCache.clear()
            slowCache.clear()
            pending?.done = null
            pending = null
            active?.done = null
        }
    }

    /** The one slow-pass worker: runs the latest request, then whatever replaced it meanwhile. */
    private fun slowLoop() {
        while (true) {
            val req = synchronized(lock) {
                val next = pending
                pending = null
                if (next == null) { running = false; return }
                active = next
                next
            }
            if (!current(req.session)) { release(req); continue }
            val hit = synchronized(lock) { if (req.session == session) slowCache[req.slow] else null }
            if (hit == null) {
                val allowed = ClassifierBackoff.allowed(classifier, SystemClock.elapsedRealtime())
                val (actions, classifierMs) = runSafely { slow(req.slow, allowed) }.getOrDefault(emptyList<EntityFinder.Action>() to 0L)
                if (classifierMs > 0L)
                    classifier = ClassifierBackoff.afterCall(classifier, SystemClock.elapsedRealtime(), classifierMs)
                val latest = synchronized(lock) {
                    active = null
                    if (req.session != session) false
                    else {
                        slowCache[req.slow] = actions
                        while (slowCache.size > CACHE) slowCache.remove(slowCache.keys.first())
                        pending == null
                    }
                }
                if (!latest) continue
            } else release(req)
            val callback = req.done ?: continue
            App.ui { if (current(req.session)) callback(cached(req.quick, req.slow)) }
        }
    }

    private fun release(req: Request) { synchronized(lock) { if (active === req) active = null } }

    private fun current(my: Int): Boolean = synchronized(lock) { my == session }

    private fun merge(fast: List<EntityFinder.Action>, slow: List<EntityFinder.Action>) = (fast + slow).take(12)

    private companion object { const val CACHE = 24 }
}
