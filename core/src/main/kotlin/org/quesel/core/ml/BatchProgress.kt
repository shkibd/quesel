package org.quesel.core.ml

/**
 * The progress of several downloads shown as one bar. A finished download keeps its share, so
 * the total stays what it was when the batch began. Not thread-safe: used on the main thread.
 */
class BatchProgress {
    private class Item(var done: Long, var total: Long, var running: Boolean)
    private val items = LinkedHashMap<String, Item>()

    val running: Set<String> get() = items.filterValues { it.running }.keys
    val total: Long get() = items.values.sumOf { it.total }
    val done: Long get() = items.values.sumOf { it.done.coerceAtMost(it.total) }

    /** [id] is being downloaded and has [bytes] to go. The first of a new batch forgets the last one. */
    fun start(id: String, bytes: Long) {
        if (items.values.none { it.running }) items.clear()
        items[id] = Item(0, bytes, true)
    }

    /** What the download itself says about its size counts from then on. */
    fun progress(id: String, done: Long, total: Long) {
        val item = items[id] ?: return
        item.done = done
        if (total > 0) item.total = total
    }

    fun finished(id: String) { items[id]?.let { it.done = it.total; it.running = false } }

    /** A download that failed or was cancelled is no part of the batch any more. */
    fun dropped(id: String) { items.remove(id) }

    operator fun contains(id: String): Boolean = items[id]?.running == true
}
