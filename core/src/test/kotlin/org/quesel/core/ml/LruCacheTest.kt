package org.quesel.core.ml

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The real LRU the app's LangId and LocalMt caches use (tested directly, not through a copy). */
class LruCacheTest {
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
    fun removeIfDropsMatchingValuesAndCountsTheRest() {
        val c = LruCache<Int, Int>(5)
        for (i in 1..5) c.put(i, i)
        assertEquals(2, c.removeIf { it % 2 == 1 })
        assertNull(c.get(1))
        assertEquals(2, c.get(2))
        assertEquals(4, c.get(4))
    }

    @Test
    fun minOfOrNullFindsTheNextExpiry() {
        val c = LruCache<Int, Long>(4)
        assertNull(c.minOfOrNull { it })
        c.put(1, 30L); c.put(2, 10L); c.put(3, 20L)
        assertEquals(10L, c.minOfOrNull { it })
        c.removeIf { it < 15L }
        assertEquals(20L, c.minOfOrNull { it })
    }
}
