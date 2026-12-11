package org.quesel.net

import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import org.quesel.core.net.Feature
import org.quesel.App
import org.quesel.R
import org.quesel.Vault
import org.quesel.core.ocr.Quad
import org.quesel.core.ocr.TextLine
import java.io.IOException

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

    /** [scale] maps image pixels back to frame pixels; [dx]/[dy] offset a cropped region. */
    fun run(jpeg: ByteArray, scale: Float, dx: Float = 0f, dy: Float = 0f): List<TextLine> {
        // The key is the image alone, so it is built before the Keystore read and the multi-MB
        // Base64 body: a repeated search answers from Net's cache without either.
        val json = Net.cached("ocr:" + Net.sha256(jpeg)) {
            val key = Vault.get(App.instance, "google_key") ?: throw IOException(App.instance.getString(R.string.net_cloud_ocr_key))
            val body = JSONObject().put("requests", JSONArray().put(JSONObject()
                .put("image", JSONObject().put("content", Base64.encodeToString(jpeg, Base64.NO_WRAP)))
                .put("features", JSONArray().put(JSONObject().put("type", "TEXT_DETECTION")))))
            val r = Net.request(Feature.OCR, "https://vision.googleapis.com/v1/images:annotate", "POST",
                mapOf("X-Goog-Api-Key" to key), body.toString().toByteArray(), "application/json", 8 shl 20)
            if (r.code != 200) throw HttpException(r.code, r.body)
            r.text
        }
        val resp = JSONObject(json).getJSONArray("responses").getJSONObject(0)
        resp.optJSONObject("error")?.let { throw IOException(App.instance.getString(R.string.net_cloud_vision_error, it.optString("message"))) }
        val pages = resp.optJSONObject("fullTextAnnotation")?.optJSONArray("pages") ?: return emptyList()
        val out = ArrayList<TextLine>()
        for (p in pages.objects()) for (b in p.optJSONArray("blocks").objects()) for (para in b.optJSONArray("paragraphs").objects()) {
            var words = ArrayList<Word>()
            for (w in para.optJSONArray("words").objects()) {
                val syms = w.optJSONArray("symbols").objects()
                val text = syms.joinToString("") { it.optString("text") }
                val box = box(w.optJSONObject("boundingBox"), scale, dx, dy) ?: continue
                words += Word(text, box)
                val br = syms.lastOrNull()?.optJSONObject("property")?.optJSONObject("detectedBreak")?.optString("type")
                if (br == "EOL_SURE_SPACE" || br == "LINE_BREAK" || br == "HYPHEN") { line(words, br == "HYPHEN")?.let(out::add); words = ArrayList() }
            }
            line(words, false)?.let(out::add)
        }
        return out
    }

    private class Word(val text: String, val xs: FloatArray, val ys: FloatArray)

    private fun Word(text: String, q: Pair<FloatArray, FloatArray>) = Word(text, q.first, q.second)

    /** Words of one visual line: quad from the first word's left edge to the last word's right edge. */
    private fun line(words: List<Word>, hyphen: Boolean): TextLine? {
        if (words.isEmpty()) return null
        val f = words.first(); val l = words.last()
        val xs = floatArrayOf(f.xs[0], l.xs[1], l.xs[2], f.xs[3]); val ys = floatArrayOf(f.ys[0], l.ys[1], l.ys[2], f.ys[3])
        val x0 = xs.min(); val x1 = xs.max(); val w = (x1 - x0).coerceAtLeast(1f)
        val sb = StringBuilder(); val pos = ArrayList<Float>()
        for ((i, wd) in words.withIndex()) {
            val a = (wd.xs.min() - x0) / w; val b = (wd.xs.max() - x0) / w
            if (i > 0) { sb.append(' '); pos += ((words[i - 1].xs.max() - x0) / w + a) / 2 }
            for (k in wd.text.indices) { sb.append(wd.text[k]); pos += a + (b - a) * (k + 0.5f) / wd.text.length }
        }
        if (hyphen) { sb.append('-'); pos += 1f }
        return TextLine(sb.toString(), Quad(xs, ys), 1f, pos.toFloatArray())
    }

    private fun box(o: JSONObject?, scale: Float, dx: Float, dy: Float): Pair<FloatArray, FloatArray>? {
        val v = o?.optJSONArray("vertices") ?: return null
        if (v.length() != 4) return null
        val xs = FloatArray(4) { dx + v.getJSONObject(it).optDouble("x", 0.0).toFloat() * scale }
        val ys = FloatArray(4) { dy + v.getJSONObject(it).optDouble("y", 0.0).toFloat() * scale }
        return xs to ys
    }

    private fun JSONArray?.objects(): List<JSONObject> = if (this == null) emptyList() else (0 until length()).map { getJSONObject(it) }
}
