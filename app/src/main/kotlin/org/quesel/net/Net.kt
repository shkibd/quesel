package org.quesel.net

import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import org.quesel.App
import org.quesel.Prefs
import org.quesel.runSafely
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicLong
import org.quesel.R
import org.quesel.core.net.Feature
import org.quesel.core.net.Policy
import org.quesel.core.net.TrafficTotals

class BlockedException(msg: String) : IOException(msg)
class HttpException(val code: Int, val body: ByteArray) : IOException(App.instance.getString(R.string.ml_http_status, code))

class Response(val code: Int, val headers: Map<String, List<String>>, val body: ByteArray, val url: String) {
    fun header(name: String) = headers.entries.firstOrNull { it.key.equals(name, true) }?.value?.firstOrNull()
    val text get() = String(body)
    /** The redirect target, resolved against the request; null when missing or not a URL. */
    val location get() = header("Location")?.let { runCatching { URL(URL(url), it).toString() }.getOrNull() }
}

/**
 * The only place the app talks to the network (model downloads included).
 * - Every request names a feature; per-feature policy (off / Wi-Fi only / any) and the global
 *   offline switch are enforced here, before any socket is opened.
 * - No cookies, no persistent connections beyond the JDK pool, no background requests.
 * - Identical requests in flight are deduplicated; results may be cached in RAM only.
 */
object Net {
    val sent = AtomicLong(); val received = AtomicLong()
    // Per thread as well: an action's notice counts the bytes its own thread sent, not those of
    // other requests running at the same time.
    private val threadSent = ThreadLocal.withInitial { longArrayOf(0L) }

    /** Bytes this thread has sent through [request]; a notice takes the difference around its work. */
    fun sentByThisThread(): Long = threadSent.get()?.get(0) ?: 0L

    /** Runs [block], putting into [sent] the bytes it sent on this thread (other requests at the same time do not count). */
    inline fun <T> countSent(sent: java.util.concurrent.atomic.AtomicLong, block: () -> T): T {
        val s0 = sentByThisThread()
        try { return block() } finally { sent.set(sentByThisThread() - s0) }
    }

    init {
        // Never let the JDK store cookies for us.
        java.net.CookieHandler.setDefault(null)
    }

    fun allowed(feature: Feature): Boolean {
        if (Prefs.offline) return false
        return when (Prefs.policy(feature)) {
            Policy.OFF -> false
            Policy.WIFI -> isUnmetered()
            Policy.ANY -> true
        }
    }

    fun check(feature: Feature) {
        if (!allowed(feature)) throw BlockedException(
            if (Prefs.offline) App.instance.getString(R.string.net_offline_on)
            else App.instance.getString(if (Prefs.policy(feature) == Policy.OFF) R.string.net_feature_disabled else R.string.net_feature_unmetered_only, feature.key)
        )
    }

    /**
     * Self-hosted services (SearXNG, LibreTranslate, Ollama...) on the LAN may use plain HTTP:
     * private IPv4 ranges, loopback, IPv6 loopback and unique local addresses (fc00::/7), and
     * local names. Not 100.64.0.0/10: that is the carrier's shared address space (CGNAT), where
     * plain HTTP crosses the provider's network.
     */
    fun isLocalHost(host: String): Boolean = org.quesel.core.net.LocalHosts.isLocal(host)

    fun isUnmetered(): Boolean {
        val cm = App.instance.getSystemService(ConnectivityManager::class.java) ?: return false
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    }

    /**
     * [url] parsed, or null when it holds a backslash or a control character: no valid address
     * does, and parsers (java.net.URL, android.net.Uri, the WebView) read them differently, so
     * the host checked here could differ from the one the WebView or a browser would contact.
     */
    private fun plainUrl(url: String): URL? =
        if (url.any { it == '\\' || it < ' ' || it == '\u007f' }) null else runSafely { URL(url) }.getOrNull()

    /** Whether [url] may be loaded: HTTPS, or plain HTTP to a local-network host. */
    fun isAllowedUrl(url: String): Boolean =
        plainUrl(url)?.let { u -> u.protocol == "https" || (u.protocol == "http" && isLocalHost(u.host)) } ?: false

    /**
     * Whether a result page may load [url]: HTTPS, or plain HTTP only to the origin of a
     * self-hosted page the user configured (SearXNG, a custom search template). A page can
     * then not reach other devices on the local network.
     */
    fun isAllowedPageUrl(url: String): Boolean = plainUrl(url)?.let { u ->
        u.protocol == "https" || (u.protocol == "http" && isLocalHost(u.host) && origin(u) in selfHostedPages())
    } ?: false

    private fun origin(u: URL) = u.host.lowercase() + ":" + (if (u.port >= 0) u.port else u.defaultPort)

    /** The origins worked out for one set of the three settings: one immutable snapshot. */
    private class SelfHosted(val from: List<String>, val origins: Set<String>)
    @Volatile private var selfHosted: SelfHosted? = null

    // Asked for every plain-HTTP request of a self-hosted page: parse the settings only when they change.
    private fun selfHostedPages(): Set<String> {
        val from = listOf(Prefs.searxUrl, Prefs.textCustomUrl, Prefs.imageCustomUrl)
        selfHosted?.takeIf { it.from == from }?.let { return it.origins }
        val origins = from.mapNotNullTo(HashSet()) { s -> runSafely { URL(s).takeIf { it.protocol == "http" }?.let(::origin) }.getOrNull() }
        selfHosted = SelfHosted(from, origins)
        return origins
    }

    /** A redirect target for downloads: HTTPS only (the pinned sources never need anything else). */
    fun requireHttpsRedirect(url: String) = url.takeIf { it.startsWith("https://", ignoreCase = true) } ?: throw IOException(App.instance.getString(R.string.net_redirect_not_https))

    fun open(feature: Feature, url: String, method: String = "GET", headers: Map<String, String> = emptyMap()): HttpURLConnection {
        check(feature)
        val u = plainUrl(url) ?: throw IOException(App.instance.getString(R.string.net_not_plain_url))
        require(u.protocol == "https" || (u.protocol == "http" && isLocalHost(u.host))) {
            App.instance.getString(R.string.net_only_https, u.host)
        }
        val target = if (u.protocol == "http") LocalPin.pinned(u) else u
        return (target.openConnection() as HttpURLConnection).apply {
            // The pinned connection goes to the address; the server still sees the name it was given.
            if (target !== u) setRequestProperty("Host", u.host + if (u.port >= 0 && u.port != u.defaultPort) ":${u.port}" else "")
            requestMethod = method
            connectTimeout = 10_000
            readTimeout = 30_000
            instanceFollowRedirects = false
            useCaches = false
            // Mozilla's model CDN answers 406 to user agents naming Chrome; downloads use the one
            // Firefox for Android sends for the same files.
            setRequestProperty("User-Agent", if (feature == Feature.MODELS) UA_FIREFOX else UA)
            setRequestProperty("Accept-Language", java.util.Locale.getDefault().toLanguageTag())
            headers.forEach { (k, v) ->
                // The pinned Host and the chosen User-Agent are this function's: a caller's value
                // would silently replace them.
                require(!k.equals("Host", ignoreCase = true) && !k.equals("User-Agent", ignoreCase = true)) { "header $k is set by Net" }
                setRequestProperty(k, v)
            }
        }
    }

    fun request(
        feature: Feature, url: String, method: String = "GET", headers: Map<String, String> = emptyMap(),
        body: ByteArray? = null, contentType: String? = null, maxBytes: Int = 4 shl 20,
    ): Response {
        val c = open(feature, url, method, headers)
        var read = false
        try {
            if (body != null) {
                c.doOutput = true
                contentType?.let { c.setRequestProperty("Content-Type", it) }
                c.setFixedLengthStreamingMode(body.size)
                c.outputStream.use { it.write(body) }
                sent.addAndGet(body.size.toLong())
                threadSent.get()?.let { it[0] += body.size.toLong() }
            }
            val code = c.responseCode
            val stream = if (code >= 400) c.errorStream else c.inputStream
            val bytes = stream?.use { readCapped(it, maxBytes) } ?: ByteArray(0)
            received.addAndGet(bytes.size.toLong())
            read = true
            return Response(code, c.headerFields.filterKeys { it != null }, bytes, url)
        } finally {
            // A response read to its end leaves the connection reusable (keep-alive: no new TLS
            // handshake for the next request to the same host); one cut short is closed.
            if (!read) c.disconnect()
        }
    }

    private fun readCapped(input: java.io.InputStream, max: Int): ByteArray {
        val out = ByteArrayOutputStream(16 shl 10)
        val buf = ByteArray(16 shl 10)
        while (true) {
            val n = input.read(buf); if (n < 0) break
            if (out.size() + n > max) throw IOException(App.instance.getString(R.string.net_response_too_large, max shr 10))
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    /** The answer for [key] from the RAM cache, or [compute]d once however many callers ask at the same time ([AnswerCache]). */
    fun <T : Any> cached(key: String, compute: () -> T): T = AnswerCache.get(key, compute)

    fun clearCache() = AnswerCache.clear()
    /** See [AnswerCache.deadline]. */
    fun cacheDeadline(key: String, value: Any): Long? = AnswerCache.deadline(key, value)
    /** Drops expired answers now: the cache time was shortened. */
    fun sweepCache() = AnswerCache.sweep.now()

    /**
     * Data used: everything this app sent and received, from Android's per-app counters, so the
     * result pages (WebView), their service workers and the downloads count with the app's own
     * requests ([sent]/[received] only see the latter; notices use [countSent]). Those
     * counters restart at boot: the stored totals add what they grew since the last reading, in
     * this boot. One lock for the read-add-write: two callers must not lose a sum.
     */
    @Synchronized fun persistCounters() {
        val uid = android.os.Process.myUid()
        val tx = android.net.TrafficStats.getUidTxBytes(uid); val rx = android.net.TrafficStats.getUidRxBytes(uid)
        if (tx < 0 || rx < 0) return // not supported on this device: the totals stay as they are
        val boot = android.provider.Settings.Global.getInt(App.instance.contentResolver, android.provider.Settings.Global.BOOT_COUNT, 0)
        val sp = Prefs.sp
        val sameBoot = sp.getInt("stat_boot", -1) == boot
        // A first reading (or one after a reset) only sets the base: App takes one at start, before
        // any request, so nothing is lost. A new boot counts from zero.
        fun grown(now: Long, key: String) = TrafficTotals.grown(now, if (sp.contains(key)) sp.getLong(key, now) else null, sameBoot)
        sp.edit()
            .putLong("stat_sent", sp.getLong("stat_sent", 0) + grown(tx, "stat_base_tx"))
            .putLong("stat_received", sp.getLong("stat_received", 0) + grown(rx, "stat_base_rx"))
            .putLong("stat_base_tx", tx).putLong("stat_base_rx", rx).putInt("stat_boot", boot)
            .apply()
    }

    /** Zeroes the totals and counts from now on, under the same lock as [persistCounters]. */
    @Synchronized fun resetCounters() {
        Prefs.sp.edit().remove("stat_sent").remove("stat_received").remove("stat_base_tx").remove("stat_base_rx").apply()
        persistCounters()
    }

    /** Generic UA: the app never sends a unique or app-identifying User-Agent. */
    const val UA = "Mozilla/5.0 (Linux; Android 15; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/140.0.0.0 Mobile Safari/537.36"
    const val UA_FIREFOX = "Mozilla/5.0 (Android 15; Mobile; rv:140.0) Gecko/140.0 Firefox/140.0"

    fun sha256(vararg parts: ByteArray): String = org.quesel.Sha256.of(*parts)
}

/** Minimal multipart/form-data body builder. */
class Multipart {
    // Shaped like Chrome's own boundary, so uploads do not stand out from the browser they claim to be.
    val boundary = "----WebKitFormBoundary" + java.security.SecureRandom().let { r ->
        val a = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789"; String(CharArray(16) { a[r.nextInt(a.length)] }) }
    private val out = ByteArrayOutputStream()
    val contentType get() = "multipart/form-data; boundary=$boundary"
    fun field(name: String, value: String) = apply {
        out.write("--$boundary\r\nContent-Disposition: form-data; name=\"${org.quesel.core.net.FormFields.param(name)}\"\r\n\r\n".toByteArray())
        out.write(value.toByteArray()); out.write("\r\n".toByteArray())
    }
    fun file(name: String, filename: String, mime: String, data: ByteArray) = apply {
        val f = org.quesel.core.net.FormFields
        out.write("--$boundary\r\nContent-Disposition: form-data; name=\"${f.param(name)}\"; filename=\"${f.param(filename)}\"\r\nContent-Type: ${f.mime(mime)}\r\n\r\n".toByteArray())
        out.write(data); out.write("\r\n".toByteArray())
    }
    fun build(): ByteArray { out.write("--$boundary--\r\n".toByteArray()); return out.toByteArray() }
}
