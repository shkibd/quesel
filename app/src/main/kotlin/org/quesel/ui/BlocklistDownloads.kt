package org.quesel.ui

import org.quesel.App
import org.quesel.Prefs
import org.quesel.runSafely

/**
 * What the Blocklists page shows about each list. It outlives the page, so a rotation or a look at
 * another page does not lose a running download. Main thread.
 */
internal object BlocklistDownloads {
    private val loading = HashSet<String>()
    private val failed = HashMap<String, String>()
    /** Lists picked while downloads were not allowed: fetched when the page is back and they are. */
    private val waiting = LinkedHashSet<String>()
    /** Hosts in every list that is stored; null until counted. */
    var hosts: Map<String, Int>? = null
        private set
    /** The page while it is shown. */
    var onChange: (() -> Unit)? = null

    fun isLoading(url: String) = url in loading
    fun failure(url: String): String? = failed[url]
    fun isWaiting(url: String) = url in waiting

    /** Reads what is stored, then fetches what was waiting. */
    fun open() = count {
        if (waiting.isNotEmpty() && DownloadBlock.now() == null) get(waiting.toList())
    }

    fun wait(urls: List<String>) { waiting += urls; onChange?.invoke() }

    /** Downloads [urls] one after the other, so one that fails does not hold up the rest; [done] gets how many failed. */
    fun get(urls: List<String>, done: (Int) -> Unit = {}) {
        val new = urls.filter { loading.add(it) }
        waiting -= new.toSet(); failed -= new.toSet()
        onChange?.invoke()
        if (new.isEmpty()) return
        App.io.execute {
            var failures = 0
            for (url in new) {
                // Switched off while it waited for the ones before it.
                val r = if (url in Prefs.blocklistUrls) runSafely { Blocklist.update(listOf(url)) } else null
                val stored = Blocklist.cached().associate { it.url to it.hosts }
                val why = r?.exceptionOrNull()?.let { it.message ?: it.javaClass.simpleName }
                if (why != null) failures++
                App.ui {
                    loading -= url; hosts = stored
                    if (why != null) failed[url] = why
                    onChange?.invoke()
                }
            }
            App.ui { done(failures) }
        }
    }

    /** [url] was switched off or removed. */
    fun forget(url: String) { failed -= url; waiting -= url }

    private fun count(then: () -> Unit) = App.io.execute {
        val stored = Blocklist.cached().associate { it.url to it.hosts }
        App.ui { hosts = stored; onChange?.invoke(); then() }
    }
}
