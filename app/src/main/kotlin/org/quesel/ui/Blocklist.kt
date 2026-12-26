package org.quesel.ui

import android.net.Uri
import org.quesel.App
import org.quesel.Prefs
import org.quesel.R
import org.quesel.core.net.BlocklistParser
import org.quesel.core.io.syncDirectory
import org.quesel.core.net.Feature
import org.quesel.core.net.HostSet
import org.quesel.net.Net
import org.quesel.runSafely

/**
 * Ad and tracker hosts not loaded by the in-app result pages: a short built-in list (the ad,
 * analytics and logging endpoints the search providers' pages call), the user's downloaded
 * blocklists (one app-private file per URL, fetched only on request) and free-text extra hosts.
 * All are merged into compact host sets; a host also blocks its subdomains, as before.
 *
 * A 200k-host list used to become a HashSet of Strings; now it is one sorted byte array loaded
 * from a cache file written on update, so a cold page request does not parse the text lists.
 * Downloads are parsed as they arrive, straight into that compact form.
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
    private val BUILT_IN = HostSet.of(HOSTS)
    /** Logging endpoints on the providers' own hosts: host suffix to path prefixes. */
    private val PATHS = mapOf(
        "google.com" to listOf("/gen_204", "/client_204", "/log"),
        "play.google.com" to listOf("/log"), "bing.com" to listOf("/fd/ls/"),
        "yandex.com" to listOf("/clck/"), "yandex.ru" to listOf("/clck/"),
    )
    /** Country domains log to the same paths: google.de or google.co.uk count as google.com. */
    private val GOOGLE_CC = Regex("""google\.([a-z]{2}|com\.[a-z]{2}|co\.[a-z]{2})""")
    private val YANDEX_CC = Regex("""yandex\.([a-z]{2}|com\.[a-z]{2})""")
    // Asked for every host level of every page request: the prefix test spares the regex almost always.
    private fun pathKey(host: String) = when {
        host.startsWith("google.") && GOOGLE_CC.matches(host) -> "google.com"
        host.startsWith("yandex.") && YANDEX_CC.matches(host) -> "yandex.com"
        else -> host
    }
    /** The downloaded lists and the free-text hosts, as compact immutable sets. */
    private class Hosts(val lists: HostSet, val extra: HostSet) {
        fun blocks(host: String): Boolean = lists.matches(host) || extra.matches(host)
    }
    /** Loaded host sets; null until first loaded. */
    @Volatile private var own: Hosts? = null
    private val dir get() = java.io.File(App.instance.filesDir, "blocklists")
    /** The compiled lists, rebuilt from the text files whenever [stamp] changes. */
    private val compiledFile get() = java.io.File(dir, "hosts.bin")
    /** One downloaded user list and its host count. */
    data class ListInfo(val url: String, val hosts: Int)
    /**
     * Called on the WebView's request thread: the first request of a cold start waits for the
     * user's lists, so no page loads before they apply.
     */
    fun blocks(u: Uri): Boolean {
        val own = own ?: synchronized(loading) { own ?: loadHosts() }
        val h = u.host?.lowercase() ?: return false
        if (BUILT_IN.matches(h) || own.blocks(h)) return true
        val path = u.path.orEmpty()
        var level = h
        while (true) {
            // "/x/" is a prefix, "/x" the exact path ("/log" must not catch "/logos/…").
            PATHS[pathKey(level)]?.let { ps -> if (ps.any { if (it.endsWith("/")) path.startsWith(it) else path == it }) return true }
            val dot = level.indexOf('.'); if (dot < 0 || level.indexOf('.', dot + 1) < 0) return false
            level = level.substring(dot + 1)
        }
    }
    /** Loads the compiled list cache, or rebuilds it from the text files when it is stale. */
    private fun loadHosts(): Hosts {
        val gen = generation
        val lists = HostSet.read(compiledFile, stamp()) ?: buildCompiled()
        val extra = HostSet.builder().also { b -> BlocklistParser.parse(java.io.StringReader(Prefs.blocklistExtra), b::add) }.build()
        val hosts = Hosts(lists, extra)
        synchronized(state) { if (gen == generation) own = hosts }
        return hosts
    }
    /** Compiled text lists and whether every existing list file was read completely. */
    private class Lists(val hosts: HostSet, val complete: Boolean)
    /** Compiles the cached text lists once and stores the result for the next cold start. */
    private fun buildCompiled(): HostSet {
        val stamp = stamp()
        val lists = readLists()
        // A partially read list must not be persisted: its stamp would match the unchanged files
        // and hide the failure on every later load. This load still uses what it read.
        if (lists.complete) runSafely { storeCompiled(lists.hosts, stamp) }
        return lists.hosts
    }
    /** Streams every stored list into one compact set: no String per host is kept. */
    private fun readLists(): Lists {
        val hosts = HostSet.builder()
        var complete = true
        for (url in Prefs.blocklistUrls) {
            val f = fileFor(url)
            // A missing list counts as empty (the settings screen offers to download it again);
            // a read that starts and fails makes this result non-cacheable.
            if (f.exists()) {
                val read = runSafely { f.forEachLine { if (it.isNotBlank()) hosts.add(it) } } // stored lists are already normalized
                if (read.isFailure) complete = false
            }
        }
        return Lists(hosts.build(), complete)
    }
    /** Identifies the list files the compiled cache was built from; a change makes it stale. */
    private fun stamp(): String {
        val builder = StringBuilder()
        for (url in Prefs.blocklistUrls) {
            val f = fileFor(url)
            builder.append(f.name).append(':')
            if (f.isFile) builder.append(f.length()).append(':').append(f.lastModified()) else builder.append('-')
            builder.append(';')
        }
        return builder.toString()
    }
    private fun storeCompiled(set: HostSet, stamp: String) {
        dir.mkdirs()
        // A unique temp file: a cache rebuild on a request thread and an update on App.bg may
        // store at the same time without truncating each other's file.
        val tmp = java.io.File.createTempFile("hosts", ".tmp", dir)
        try {
            set.write(tmp, stamp)
            if (!tmp.renameTo(compiledFile)) {
                throw java.io.IOException(App.instance.getString(R.string.net_blocklist_store_failed, compiledFile.name))
            }
        } finally {
            tmp.delete() // after a successful rename the temp path no longer exists
        }
    }

    /** Held through a parse, so concurrent first requests parse once; [drop] never takes it. */
    private val loading = Any()
    /** Guards the swap of [own] against [drop], held only for the assignment. */
    private val state = Any()
    @Volatile private var generation = 0 // a load running across [drop] must not restore the set
    /** Forgets the parsed lists (the next [blocks] reads them again); never waits for a running parse. */
    fun drop() = synchronized(state) { generation++; own = null }

    /** Per-list host counts for the settings summary (no network). */
    fun cached(): List<ListInfo> = Prefs.blocklistUrls.mapNotNull { url ->
        val f = fileFor(url)
        if (!f.exists()) null else ListInfo(url, hostCount(url, f))
    }

    /** The count is stored when a list is written: counting a 5 MB list again on every settings resume was visible. */
    private fun hostCount(url: String, f: java.io.File): Int {
        val key = countKey(url)
        Prefs.sp.getInt(key, -1).takeIf { it >= 0 }?.let { return it }
        val n = runSafely { f.useLines { lines -> lines.count { it.isNotBlank() } } }.getOrDefault(0)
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
                if (hosts.size == 0) throw java.io.IOException(App.instance.getString(R.string.net_blocklist_no_hosts, url))
                val f = fileFor(url)
                staged += stage(f, hosts) to f
                out += ListInfo(url, hosts.size)
            }
            for ((tmp, f) in staged) if (!tmp.renameTo(f)) throw java.io.IOException(App.instance.getString(R.string.net_blocklist_store_failed, f.name))
            dir.syncDirectory() // the renames, like the lists' contents, survive a power cut
            out.forEach { Prefs.put(countKey(it.url), it.hosts) }
        } finally {
            staged.forEach { it.first.delete() }
        }
        prune()
        // A cache write cut off by a crash leaves its temp file; one older than any write could take is gone.
        val stale = System.currentTimeMillis() - 10 * 60_000L
        dir.listFiles()?.filter { it.isFile && it.name.startsWith("hosts") && it.name.endsWith(".tmp") && it.lastModified() < stale }?.forEach { it.delete() }
        // Refresh the compiled cache from the lists just stored; a failed or partial read is
        // harmless because the next load retries it from the text files.
        val cacheStamp = stamp()
        val lists = readLists()
        if (lists.complete) runSafely { storeCompiled(lists.hosts, cacheStamp) }
        drop() // the next page request reads the new files
        out
    }

    /**
     * Deletes the stored text files of lists the user switched off or removed. Only .txt files are
     * ours to delete, so a concurrent cache writer's unique temp file is left alone.
     */
    fun prune() = synchronized(updating) {
        val keep = Prefs.blocklistUrls.map { fileFor(it).name }.toSet()
        dir.listFiles()?.filter { it.isFile && it.name.endsWith(".txt") && it.name !in keep }?.forEach { it.delete() }
    }

    /** Held while lists download (not the lookup's lock, which a page load may wait on). */
    private val updating = Any()
    /**
     * Downloads one list and parses it while it arrives, into a compact set: neither the text
     * (up to 16 MB, twice that as a String) nor one String per host is held at once.
     */
    private fun fetch(url: String): HostSet {
        var current = url
        for (hop in 0..5) {
            val c = Net.open(Feature.MODELS, current)
            try {
                val code = c.responseCode
                if (code in 300..399) {
                    val location = c.getHeaderField("Location")
                        ?: throw java.io.IOException(App.instance.getString(R.string.net_redirect_no_location, code, current))
                    current = Net.requireHttpsRedirect(java.net.URL(java.net.URL(current), location).toString())
                    continue
                }
                if (code != 200) throw java.io.IOException(App.instance.getString(R.string.net_http_status_for, code, current))
                val hosts = HostSet.builder()
                Capped(c.inputStream, MAX_LIST).use { input ->
                    BlocklistParser.parse(input.reader(Charsets.UTF_8), hosts::add)
                    Net.received.addAndGet(input.count)
                }
                return hosts.build()
            } finally {
                c.disconnect()
            }
        }
        throw java.io.IOException(App.instance.getString(R.string.net_too_many_redirects, url))
    }

    private const val MAX_LIST = 16 shl 20

    /** Counts what is read and fails past [max] bytes, as Net.request's cap does. */
    private class Capped(input: java.io.InputStream, private val max: Int) : java.io.FilterInputStream(input) {
        var count = 0L
            private set
        override fun read(): Int = super.read().also { if (it >= 0) add(1) }
        override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, len).also { if (it > 0) add(it) }
        private fun add(n: Int) {
            count += n
            if (count > max) throw java.io.IOException(App.instance.getString(R.string.net_response_too_large, max shr 10))
        }
    }

    /**
     * Writes [hosts] next to [f] for [update] to move into place, flushed to the storage: a list
     * cut short by a power cut would block fewer hosts without any error. (The compiled cache
     * needs no flush: it carries a checksum, and a torn one is rebuilt from the lists.)
     */
    private fun stage(f: java.io.File, hosts: HostSet): java.io.File {
        dir.mkdirs()
        return java.io.File(f.path + ".part").also { tmp ->
            java.io.FileOutputStream(tmp).use { out ->
                out.bufferedWriter().let { w -> hosts.writeHosts(w); w.flush() }
                out.fd.sync()
            }
        }
    }

    private fun fileFor(url: String): java.io.File {
        return java.io.File(dir, org.quesel.Sha256.of(url.toByteArray()) + ".txt")
    }
}
