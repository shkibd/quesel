package org.quesel.net

import org.quesel.Prefs
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Future
import java.util.concurrent.FutureTask

/**
 * [Net]'s answers kept in RAM (never on disk) for the cache time the user chose, keyed by a hash
 * of the request including its payload, and identical requests in flight answered once.
 */
internal object AnswerCache {
    private class Entry(val at: Long, val value: Any, val bytes: Long)
    // Bounded by count and by size: a server sending near-limit answers cannot pin much memory.
    private var cachedBytes = 0L
    private val cache = object : LinkedHashMap<String, Entry>(32, 0.75f, true) {
        override fun removeEldestEntry(e: MutableMap.MutableEntry<String, Entry>) = false
    }
    /** Rough heap size of a cached answer; every type cached here is counted by its text. */
    private fun estimate(v: Any?): Long = when (v) {
        null -> 0L
        is String -> 40L + 2L * v.length; is ByteArray -> 16L + v.size; is Collection<*> -> 16L + v.sumOf { estimate(it) }
        is Pair<*, *> -> estimate(v.first) + estimate(v.second)
        is WebResult -> 32L + estimate(v.title) + estimate(v.url) + estimate(v.snippet)
        is org.quesel.core.ocr.TextLine -> 96L + estimate(v.text)
        else -> 64L + 2L * v.toString().length // an unknown type: at least its printed size
    }
    private fun put(key: String, e: Entry) {
        cache.remove(key)?.let { cachedBytes -= it.bytes }
        // An answer larger than the whole cache would evict everything else and then itself.
        if (e.bytes > CACHE_BYTES) return
        cache[key] = e; cachedBytes += e.bytes
        val it = cache.entries.iterator()
        while ((cache.size > 48 || cachedBytes > CACHE_BYTES) && it.hasNext()) { cachedBytes -= it.next().value.bytes; it.remove() }
    }
    private const val CACHE_BYTES = 16L shl 20
    private val inflight = ConcurrentHashMap<String, Future<Any>>()
    /** Bumped by [clear]: a request that started before a clear does not store its answer. */
    private var cacheGen = 0

    @Suppress("UNCHECKED_CAST")
    fun <T : Any> get(key: String, compute: () -> T): T {
        val ttl = Prefs.cacheMinutes * 60_000L
        val gen: Int
        synchronized(cache) {
            gen = cacheGen
            // Expired results (screen text, translations, AI answers) are dropped now, not only
            // when the same request comes again. Uptime, not the wall clock: a clock change must
            // neither expire everything nor keep an answer for hours.
            val now = android.os.SystemClock.elapsedRealtime()
            cache.values.removeAll { e -> (now - e.at >= ttl).also { if (it) cachedBytes -= e.bytes } }
            cache[key]?.let { return it.value as T }
        }
        val task = FutureTask(Callable<Any> { compute() })
        val existing = inflight.putIfAbsent(key, task as Future<Any>)
        try {
            // Run inside the try: the in-flight entry is removed whatever happens.
            val f = existing ?: task.also { it.run() }
            val v = f.get() as T
            // Only the caller that ran the request stores it: the waiters got the same answer.
            if (existing == null && ttl > 0) {
                val e = Entry(android.os.SystemClock.elapsedRealtime(), v, estimate(v))
                synchronized(cache) { if (gen == cacheGen) put(key, e) }
            }
            return v
        } catch (e: java.util.concurrent.ExecutionException) {
            throw e.cause ?: e
        } finally {
            if (existing == null) inflight.remove(key)
        }
    }

    fun clear() = synchronized(cache) { cache.clear(); cachedBytes = 0; cacheGen++ }
}
