package org.quesel.net

import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import org.quesel.App
import org.quesel.Prefs
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Future
import java.util.concurrent.FutureTask
import java.util.concurrent.atomic.AtomicLong
import org.quesel.R
import org.quesel.core.net.Feature
import org.quesel.core.net.Policy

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

    /** Whether [url] may be loaded: HTTPS, or plain HTTP to a local-network host. */
    fun isAllowedUrl(url: String): Boolean = runCatching {
        val u = URL(url)
        u.protocol == "https" || (u.protocol == "http" && isLocalHost(u.host))
    }.getOrDefault(false)

    /**
     * Whether a result page may load [url]: HTTPS, or plain HTTP only to the origin of a
     * self-hosted page the user configured (SearXNG, a custom search template). A page can
     * then not reach other devices on the local network.
     */
    fun isAllowedPageUrl(url: String): Boolean = runCatching {
        val u = URL(url)
        u.protocol == "https" || (u.protocol == "http" && isLocalHost(u.host) && origin(u) in selfHostedPages())
    }.getOrDefault(false)

    private fun origin(u: URL) = u.host.lowercase() + ":" + (if (u.port >= 0) u.port else u.defaultPort)
    private fun selfHostedPages(): Set<String> = listOf(Prefs.searxUrl, Prefs.textCustomUrl, Prefs.imageCustomUrl)
        .mapNotNullTo(HashSet()) { s -> runCatching { URL(s).takeIf { it.protocol == "http" }?.let(::origin) }.getOrNull() }

    /** A redirect target for downloads: HTTPS only (the pinned sources never need anything else). */
    fun requireHttpsRedirect(url: String) = url.takeIf { it.startsWith("https://", ignoreCase = true) } ?: throw IOException(App.instance.getString(R.string.net_redirect_not_https))

    fun open(feature: Feature, url: String, method: String = "GET", headers: Map<String, String> = emptyMap()): HttpURLConnection {
        check(feature)
        val u = URL(url)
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
            headers.forEach { (k, v) -> setRequestProperty(k, v) }
        }
    }

    fun request(
        feature: Feature, url: String, method: String = "GET", headers: Map<String, String> = emptyMap(),
        body: ByteArray? = null, contentType: String? = null, maxBytes: Int = 4 shl 20,
    ): Response {
        val c = open(feature, url, method, headers)
        try {
            if (body != null) {
                c.doOutput = true
                contentType?.let { c.setRequestProperty("Content-Type", it) }
                c.setFixedLengthStreamingMode(body.size)
                c.outputStream.use { it.write(body) }
                sent.addAndGet(body.size.toLong())
            }
            val code = c.responseCode
            val stream = if (code >= 400) c.errorStream else c.inputStream
            val bytes = stream?.use { readCapped(it, maxBytes) } ?: ByteArray(0)
            received.addAndGet(bytes.size.toLong())
            return Response(code, c.headerFields.filterKeys { it != null }, bytes, url)
        } finally {
            c.disconnect()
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

    // ---- RAM cache + in-flight deduplication (keyed by a hash of the request incl. payload) ----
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
        cache[key] = e; cachedBytes += e.bytes
        val it = cache.entries.iterator()
        while ((cache.size > 48 || cachedBytes > CACHE_BYTES) && it.hasNext()) { cachedBytes -= it.next().value.bytes; it.remove() }
    }
    private const val CACHE_BYTES = 16L shl 20
    private val inflight = ConcurrentHashMap<String, Future<Any>>()
    /** Bumped by [clearCache]: a request that started before a clear does not store its answer. */
    private var cacheGen = 0

    @Suppress("UNCHECKED_CAST")
    fun <T : Any> cached(key: String, compute: () -> T): T {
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

    fun clearCache() = synchronized(cache) { cache.clear(); cachedBytes = 0; cacheGen++ }

    /** One lock for the read-add-write of the stored totals: two callers must not lose a sum. */
    @Synchronized fun persistCounters() {
        val s = sent.getAndSet(0); val r = received.getAndSet(0)
        if (s == 0L && r == 0L) return
        Prefs.sp.edit()
            .putLong("stat_sent", Prefs.sp.getLong("stat_sent", 0) + s)
            .putLong("stat_received", Prefs.sp.getLong("stat_received", 0) + r)
            .apply()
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
