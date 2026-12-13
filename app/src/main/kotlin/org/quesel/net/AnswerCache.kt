package org.quesel.net

import org.quesel.Prefs
import org.quesel.core.net.SingleFlight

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
    /** Drops expired answers while the app is idle, not only on the next request. */
    val sweep = org.quesel.ExpirySweep(::dropExpired)

    /** Removes expired answers; returns when the next one expires, or null when none is left. */
    private fun dropExpired(): Long? {
        val ttl = Prefs.cacheMinutes * 60_000L
        return synchronized(cache) {
            val now = android.os.SystemClock.elapsedRealtime()
            cache.values.removeAll { e -> (now - e.at >= ttl).also { if (it) cachedBytes -= e.bytes } }
            cache.values.minOfOrNull { it.at }?.plus(ttl)
        }
    }

    /**
     * When the answer stored under [key] expires, if it is still [value] itself; null when it is
     * gone. Lets a result derived from it (a parsed Vision answer) end with it.
     */
    fun deadline(key: String, value: Any): Long? = synchronized(cache) {
        cache[key]?.takeIf { it.value === value }?.let { it.at + Prefs.cacheMinutes * 60_000L }
    }
    private val inflight = SingleFlight<String>()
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
        // The generation is part of the in-flight key: after a clear, nobody joins older work.
        return inflight.run("$gen\u0000$key", compute) { v ->
            if (ttl > 0) {
                val e = Entry(android.os.SystemClock.elapsedRealtime(), v, estimate(v))
                val stored = synchronized(cache) { (gen == cacheGen).also { if (it) put(key, e) } }
                if (stored) sweep.arm(e.at + ttl)
            }
        }
    }

    fun clear() = synchronized(cache) { cache.clear(); cachedBytes = 0; cacheGen++ }
}
