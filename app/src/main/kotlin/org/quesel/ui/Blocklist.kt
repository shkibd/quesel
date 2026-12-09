package org.quesel.ui

import android.net.Uri
import org.quesel.App
import org.quesel.Prefs
import org.quesel.R
import org.quesel.core.net.Feature
import org.quesel.net.Net

/**
 * Ad and tracker hosts not loaded by the in-app result pages: a short built-in list (the ad,
 * analytics and logging endpoints the search providers' pages call), the user's downloaded
 * blocklists (one app-private file per URL, fetched only on request) and free-text extra hosts.
 * All are merged into one lookup set; a host also blocks its subdomains, as before.
 */
object Blocklist {
    private val HOSTS = setOf(
        "doubleclick.net", "googlesyndication.com", "googleadservices.com", "google-analytics.com", "googletagmanager.com",
        "googletagservices.com", "adservice.google.com", "app-measurement.com", "adtrafficquality.google", "imasdk.googleapis.com",
        "bat.bing.com", "clarity.ms", "scorecardresearch.com", "mc.yandex.ru", "mc.yandex.com", "an.yandex.ru", "yandexadexchange.net",
        "adfox.ru", "ads.yahoo.com", "connect.facebook.net", "criteo.com", "criteo.net", "taboola.com", "outbrain.com",
        "amazon-adsystem.com", "adnxs.com", "rubiconproject.com", "pubmatic.com", "openx.net", "casalemedia.com", "moatads.com",
        "quantserve.com", "hotjar.com", "mouseflow.com", "segment.io", "mixpanel.com", "nr-data.net", "adsrvr.org", "sentry.io",
    )
    /** Logging endpoints on the providers' own hosts: host suffix to path prefixes. */
    private val PATHS = mapOf(
        "google.com" to listOf("/gen_204", "/client_204", "/log"),
        "play.google.com" to listOf("/log"), "bing.com" to listOf("/fd/ls/"),
        "yandex.com" to listOf("/clck/"), "yandex.ru" to listOf("/clck/"),
    )
    /** Hosts from the user's downloaded lists and the free-text list, merged; null until first loaded. */
    @Volatile private var own: Set<String>? = null
    private val dir get() = java.io.File(App.instance.filesDir, "blocklists")
    /** One downloaded user list and its host count. */
    data class ListInfo(val url: String, val hosts: Int)
    /**
     * Called on the WebView's request thread: the first request of a cold start waits for the
     * user's lists, so no page loads before they apply.
     */
    fun blocks(u: Uri): Boolean {
        val own = own ?: synchronized(loading) { own ?: load() }
        var h = u.host?.lowercase() ?: return false
        val path = u.path.orEmpty()
        while (true) {
            if (h in HOSTS || h in own) return true
            // "/x/" is a prefix, "/x" the exact path ("/log" must not catch "/logos/…").
            PATHS[h]?.let { ps -> if (ps.any { if (it.endsWith("/")) path.startsWith(it) else path == it }) return true }
            val dot = h.indexOf('.'); if (dot < 0 || h.indexOf('.', dot + 1) < 0) return false
            h = h.substring(dot + 1)
        }
    }
    /** Loads the cached lists from disk into the lookup set. */
    fun load(): Set<String> {
        val gen = generation
        val set = cachedHosts() + org.quesel.core.net.BlocklistParser.parse(Prefs.blocklistExtra)
        synchronized(state) { if (gen == generation) own = set }; return set
    }

    /** Held through a parse, so concurrent first requests parse once; [drop] never takes it. */
    private val loading = Any()
    /** Guards the swap of [own] against [drop], held only for the assignment. */
    private val state = Any()
    @Volatile private var generation = 0 // a load running across [drop] must not restore the set
    /** Forgets the parsed lists (the next [blocks] reads them again); never waits for a running parse. */
    fun drop() = synchronized(state) { generation++; own = null }

    private fun cachedHosts(): Set<String> = HashSet<String>().apply {
        for (url in Prefs.blocklistUrls) {
            val f = fileFor(url)
            // An unreadable cached list counts as empty; the settings screen offers to download it again.
            if (f.exists()) runCatching { f.forEachLine { if (it.isNotBlank()) add(it) } }
        }
    }

    /** Per-list host counts for the settings summary (no network). */
    fun cached(): List<ListInfo> = Prefs.blocklistUrls.mapNotNull { url ->
        val f = fileFor(url)
        if (!f.exists()) null else ListInfo(url, hostCount(url, f))
    }

    /** The count is stored when a list is written: counting a 5 MB list again on every settings resume was visible. */
    private fun hostCount(url: String, f: java.io.File): Int {
        val key = countKey(url)
        Prefs.sp.getInt(key, -1).takeIf { it >= 0 }?.let { return it }
        val n = runCatching { f.useLines { lines -> lines.count { it.isNotBlank() } } }.getOrDefault(0)
        Prefs.put(key, n)
        return n
    }

    private fun countKey(url: String) = "blocklist_hosts_" + fileFor(url).name
    /**
     * Downloads [urls] (by default every configured list) and returns each list's host count.
     * One update at a time; every list is downloaded and staged before any cached list is
     * replaced, so a failed download leaves all of them as they were.
     */
    fun update(urls: List<String> = Prefs.blocklistUrls): List<ListInfo> = synchronized(updating) {
        val out = ArrayList<ListInfo>()
        val staged = ArrayList<Pair<java.io.File, java.io.File>>()
        try {
            for (url in urls) {
                val hosts = fetch(url)
                if (hosts.isEmpty()) throw java.io.IOException(App.instance.getString(R.string.net_blocklist_no_hosts, url))
                val f = fileFor(url)
                staged += stage(f, hosts) to f
                out += ListInfo(url, hosts.size)
            }
            for ((tmp, f) in staged) if (!tmp.renameTo(f)) throw java.io.IOException(App.instance.getString(R.string.net_blocklist_store_failed, f.name))
            out.forEach { Prefs.put(countKey(it.url), it.hosts) }
        } finally {
            staged.forEach { it.first.delete() }
        }
        // Drop caches of lists the user removed.
        val keep = Prefs.blocklistUrls.map { fileFor(it).name }.toSet()
        dir.listFiles()?.filter { it.isFile && it.name !in keep }?.forEach { it.delete() }
        drop() // the next page request reads the new files
        out
    }

    /** Held while lists download (not the lookup's lock, which a page load may wait on). */
    private val updating = Any()
    private fun fetch(url: String): Set<String> {
        var current = url
        for (hop in 0..5) {
            val r = Net.request(Feature.MODELS, current, maxBytes = 16 shl 20)
            if (r.code in 300..399) {
                current = Net.requireHttpsRedirect(r.location ?: throw java.io.IOException(App.instance.getString(R.string.net_redirect_no_location, r.code, current)))
                continue
            }
            if (r.code != 200) throw java.io.IOException(App.instance.getString(R.string.net_http_status_for, r.code, current))
            return org.quesel.core.net.BlocklistParser.parse(r.text)
        }
        throw java.io.IOException(App.instance.getString(R.string.net_too_many_redirects, url))
    }

    /** Writes [hosts] next to [f] for [update] to move into place. */
    private fun stage(f: java.io.File, hosts: Set<String>): java.io.File {
        dir.mkdirs()
        return java.io.File(f.path + ".part").also { tmp -> tmp.bufferedWriter().use { w -> hosts.sorted().forEach { w.write(it); w.write("\n") } } }
    }

    private fun fileFor(url: String): java.io.File {
        val digest = java.security.MessageDigest.getInstance("SHA-256").digest(url.toByteArray())
        return java.io.File(dir, digest.joinToString("") { "%02x".format(it) } + ".txt")
    }
}
