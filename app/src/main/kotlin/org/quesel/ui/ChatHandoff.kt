package org.quesel.ui

import android.os.SystemClock
import org.quesel.App
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse

/**
 * The files of a hand-over to a web page: the pictures for an AI chat ([ChatSites]) or the recording
 * for a sound search ([SoundPage]). They used to travel inside the script as
 * base64, which made a tall selection's script several MB and held it three times over in
 * memory. They are kept here instead, and the script fetches them from an address on the chat
 * site's own origin that only this app's WebView answers ([serve], called from [Web]'s request
 * interception), so the site's content policy allows the fetch and nothing reaches the network.
 * The address carries a random token.
 */
object ChatHandoff {
    /** Keeps [images] (or other files of type [mime]) for a hand-over on [host] and returns its token. */
    fun offer(host: String, images: List<ByteArray>, mime: String = "image/jpeg"): String {
        val token = java.util.UUID.randomUUID().toString()
        if (images.isNotEmpty()) synchronized(handoffs) {
            handoffs.entries.removeAll { it.value.expired() }
            // Only the newest hand-overs can still be read; an older page lost its pictures.
            while (handoffs.size >= MAX_HANDOFFS) handoffs.remove(handoffs.keys.first())
            val until = SystemClock.elapsedRealtime() + HANDOFF_TTL_MS
            handoffs[token] = Handoff(host, images, mime, until)
            // Expiry also frees the bytes: a hand-over nobody reads again must not stay in memory
            // until the next one happens to sweep it. (The handler's clock stops in deep sleep, so
            // this can run late; [serve] checks the expiry itself.)
            App.main.postDelayed({ release(token) }, EXPIRY, HANDOFF_TTL_MS + 1)
        }
        return token
    }

    /** The path the page fetches picture [index] of hand-over [token] from. */
    fun url(token: String, index: Int) = "$HANDOFF_PATH$token/$index"

    /** Forgets the pictures of a hand-over that finished, failed or was replaced. */
    fun release(token: String) { synchronized(handoffs) { handoffs.remove(token) } }

    /** Forgets every pending hand-over (the screen went off). */
    fun clear() {
        synchronized(handoffs) { handoffs.clear() }
        App.main.removeCallbacksAndMessages(EXPIRY)
    }

    private class Handoff(val host: String, val images: List<ByteArray>, val mime: String, val until: Long) {
        fun expired() = SystemClock.elapsedRealtime() > until
    }
    private const val HANDOFF_PATH = "/__quesel_handoff/"
    private const val HANDOFF_TTL_MS = 10 * 60_000L
    private const val MAX_HANDOFFS = 2
    /** The token of the posted expiries, so [clear] can drop them together. */
    private val EXPIRY = Any()
    /** Pending hand-overs by token, oldest first; read from WebView request threads. */
    private val handoffs = LinkedHashMap<String, Handoff>()

    /**
     * Called for every request of a result page (on a WebView thread): the picture of a pending
     * hand-over when [req] asks for one on that chat site over HTTPS, a 404 for any other
     * request under the hand-over path (it must not reach the site), and null for everything
     * else. A picture can be read again while the hand-over lasts: a page that reloads before
     * it has taken the pictures runs the script again.
     */
    fun serve(req: WebResourceRequest): WebResourceResponse? {
        val path = req.url.path ?: return null
        if (!path.startsWith(HANDOFF_PATH)) return null
        val parts = path.removePrefix(HANDOFF_PATH).split('/')
        val file = synchronized(handoffs) {
            val h = parts.takeIf { it.size == 2 }?.let { handoffs[it[0]] }
            // Where WebView passes the fetch metadata, a request another site started is refused too.
            val site = req.requestHeaders?.entries?.firstOrNull { it.key.equals("Sec-Fetch-Site", ignoreCase = true) }?.value
            if (h == null || h.expired() || req.method != "GET" || req.url.scheme != "https" || !req.url.host.equals(h.host, ignoreCase = true) ||
                (site != null && site != "same-origin")) null
            else parts[1].toIntOrNull()?.let { h.images.getOrNull(it) }?.let { it to h.mime }
        }
        val headers = mapOf("Cache-Control" to "no-store")
        return if (file == null) WebResourceResponse("text/plain", "utf-8", 404, "Not Found", headers, java.io.ByteArrayInputStream(ByteArray(0)))
        else WebResourceResponse(file.second, null, 200, "OK", headers, java.io.ByteArrayInputStream(file.first))
    }
}
