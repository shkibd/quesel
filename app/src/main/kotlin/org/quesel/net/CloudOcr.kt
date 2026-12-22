package org.quesel.net

import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import org.quesel.App
import org.quesel.Prefs
import org.quesel.R
import org.quesel.Vault
import org.quesel.core.net.Feature
import org.quesel.core.ocr.TextLine
import java.io.IOException
import java.util.concurrent.CancellationException

/**
 * Online text recognition with Google Cloud Vision (official API, `TEXT_DETECTION`), for when
 * the on-device models miss text or a script is not installed. One request per screen or
 * selection: the JPEG goes up, word boxes come back and are mapped onto the same [TextLine]
 * structure the on-device OCR produces, so overlays and word selection work unchanged.
 * Uses the same Google Cloud API key as Cloud Translation (enable both APIs on the key).
 */
object CloudOcr {
    // Presence only: decrypting the key is Keystore work and belongs in the request on a worker.
    val ready get() = Vault.has(App.instance, "google_key")

    // The parsed lines of Net's cached answer; see [CloudOcrCache].
    private val parsed = CloudOcrCache()

    /** Drops the cached parsed answer; called on a memory trim and on lock. */
    fun clearCache() = parsed.clear()

    /** Drops an expired parsed answer now: after the cache time was shortened. */
    fun sweepCache() = parsed.sweepNow()

    /**
     * [scale] maps image pixels back to frame pixels; [dx]/[dy] offset a cropped region.
     * [cancelled] is checked through the last steps before transport: superseded work sends nothing.
     */
    fun run(jpeg: ByteArray, scale: Float, dx: Float = 0f, dy: Float = 0f, cancelled: () -> Boolean = { false }): List<TextLine> {
        val lines = if (Prefs.cacheMinutes <= 0) {
            // Caching was turned off since the last answer: its parsed screen goes now.
            parsed.clear()
            // No answer cache: this still deduplicates identical requests in flight, and the
            // answer is decoded and parsed once for them. A distinct key: this path caches a
            // line set, while the cached path keeps the answer text under its own key.
            Net.cached("ocr-uncached:" + Net.sha256(jpeg)) { CloudVisionParser.read(fetch(jpeg, cancelled)) }
        } else {
            // The key is the image alone, so it is built before the Keystore read and the multi-MB
            // Base64 body: a repeated search answers from Net's cache without either.
            val generation = parsed.generation()
            val key = "ocr:" + Net.sha256(jpeg)
            val json = Net.cached(key) {
                // One decode, one MiniJson walk: the parser validates and keeps the image-space
                // lines, so another crop of this image only transforms them.
                val text = fetch(jpeg, cancelled)
                val lines = CloudVisionParser.read(text)
                parsed.putPending(key, text, lines, generation)
                text
            }
            // The raw answer is committed (or came from its cache): schedule and read its parse; a clear between the two caches reparses.
            parsed.commit(key, json)
            parsed.get(key, json) ?: CloudVisionParser.read(json).also { parsed.putReparsed(key, json, it, generation) }
        }
        return CloudVisionParser.toFrame(lines, scale, dx, dy)
    }

    /** The answer text of one request. Decoded once, after the status check. */
    private fun fetch(jpeg: ByteArray, cancelled: () -> Boolean): String {
        // Only on a cache miss: the work that encoded the picture may have been superseded
        // while the cache was checked, and the request would send it after all.
        if (cancelled()) throw CancellationException("cloud OCR superseded")
        val key = Vault.get(App.instance, "google_key")
            ?: throw IOException(App.instance.getString(R.string.net_cloud_ocr_key))
        // The key read happens after the first check: the work may have been superseded since.
        if (cancelled()) throw CancellationException("cloud OCR superseded")
        val body = JSONObject().put("requests", JSONArray().put(JSONObject()
            .put("image", JSONObject().put("content", Base64.encodeToString(jpeg, Base64.NO_WRAP)))
            .put("features", JSONArray().put(JSONObject().put("type", "TEXT_DETECTION")))))
        // The JSON string and its bytes are the last costly steps before transport: a superseded
        // request must not pay for them, nor leave after them.
        val json = body.toString()
        if (cancelled()) throw CancellationException("cloud OCR superseded")
        val bytes = json.toByteArray()
        if (cancelled()) throw CancellationException("cloud OCR superseded")
        val r = Net.request(Feature.OCR, "https://vision.googleapis.com/v1/images:annotate", "POST",
            mapOf("X-Goog-Api-Key" to key), bytes, "application/json", 8 shl 20)
        if (r.code != 200) throw HttpException(r.code, r.body)
        return r.text
    }
}
