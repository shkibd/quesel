package org.quesel.core.verify.ml

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The app's new `ml/LruCache` (LruCache.kt), copied verbatim. It replaced the two hand-written
 * `LinkedHashMap` caches (LangId 300 entries, LocalMt 2000) whose locking and eviction differed.
 */
class LruCacheTest {
    // ---- copied from app/src/main/kotlin/org/quesel/ml/LruCache.kt ----
    private class LruCache<K, V>(private val maxEntries: Int) {
        private val map = object : LinkedHashMap<K, V>(64, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<K, V>) = size > maxEntries
        }

        fun get(key: K): V? = synchronized(map) { map[key] }
        fun put(key: K, value: V) = synchronized(map) { map[key] = value }
        fun remove(key: K): V? = synchronized(map) { map.remove(key) }
        fun clear() = synchronized(map) { map.clear() }
    }

    /** The old LangId cache: the same access-order map without the class wrapper. */
    private class OldCache<K, V>(private val maxEntries: Int) {
        private val map = object : LinkedHashMap<K, V>(64, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<K, V>) = size > maxEntries
        }
        fun get(key: K): V? = synchronized(map) { map[key] }
        fun put(key: K, value: V) = synchronized(map) { map[key] = value }
    }

    @Test
    fun getRefreshesTheAccessOrder() {
        val c = LruCache<Int, String>(2)
        c.put(1, "a"); c.put(2, "b")
        assertEquals("a", c.get(1))          // 1 becomes the most recent
        c.put(3, "c")                        // evicts 2, not 1
        assertNull(c.get(2))
        assertEquals("a", c.get(1))
        assertEquals("c", c.get(3))
    }

    @Test
    fun insertionOrderEvictsTheOldestWithoutAccess() {
        val c = LruCache<Int, String>(2)
        c.put(1, "a"); c.put(2, "b"); c.put(3, "c")
        assertNull(c.get(1))
        assertEquals("b", c.get(2))
        assertEquals("c", c.get(3))
    }

    @Test
    fun overwritingAKeyDoesNotEvict() {
        val c = LruCache<Int, String>(2)
        c.put(1, "a"); c.put(2, "b"); c.put(1, "A")
        assertEquals("A", c.get(1))
        assertEquals("b", c.get(2))
    }

    @Test
    fun removeAndClear() {
        val c = LruCache<Int, String>(3)
        c.put(1, "a"); c.put(2, "b")
        assertEquals("a", c.remove(1))
        assertNull(c.get(1))
        assertNull(c.remove(1))
        c.clear()
        assertNull(c.get(2))
    }

    @Test
    fun aSingleEntryCacheAlwaysKeepsTheNewest() {
        val c = LruCache<Int, Int>(1)
        c.put(1, 1); c.put(2, 2)
        assertNull(c.get(1))
        assertEquals(2, c.get(2))
    }

    @Test
    fun theNewWrapperBehavesExactlyLikeTheOldHandWrittenMap() {
        val n = LruCache<Int, String>(4)
        val o = OldCache<Int, String>(4)
        val ops = listOf(1 to 1, 2 to 2, 3 to 3, 1 to 0, 4 to 4, 5 to 5, 2 to 0, 6 to 6, 6 to 7)
        for ((op, key) in ops) {
            if (op % 2 == 0) {
                assertEquals(o.get(key), n.get(key))
            } else {
                o.put(key, "v$key"); n.put(key, "v$key")
            }
            // Probe every key after each step: an eviction must be the same on both.
            for (k in 0..7) assertEquals("key $k after $op/$key", o.get(k), n.get(k))
        }
    }
}
