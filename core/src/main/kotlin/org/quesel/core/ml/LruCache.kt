package org.quesel.core.ml

/**
 * Small access-order LRU map with one lock. It replaces the hand-written caches in the app's LangId
 * and LocalMt: the eviction bound and the locking live in one place, and callers cannot
 * forget the `remove` on a stale entry.
 */
class LruCache<K, V>(private val maxEntries: Int) {
    private val map = object : LinkedHashMap<K, V>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<K, V>) = size > maxEntries
    }

    fun get(key: K): V? = synchronized(map) { map[key] }
    fun put(key: K, value: V) = synchronized(map) { map[key] = value }
    fun remove(key: K): V? = synchronized(map) { map.remove(key) }
    fun clear() = synchronized(map) { map.clear() }
    /** Drops every entry whose value matches [expired]; returns how many are left. */
    fun removeIf(expired: (V) -> Boolean): Int = synchronized(map) { map.values.removeAll(expired); map.size }
    /** The smallest [selector] value among the entries (the next expiry, say); null when empty. */
    fun minOfOrNull(selector: (V) -> Long): Long? = synchronized(map) { map.values.minOfOrNull(selector) }
}
