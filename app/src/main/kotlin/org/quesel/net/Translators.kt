package org.quesel.net

import android.text.Html
import org.json.JSONArray
import org.json.JSONObject
import org.quesel.AiEndpoints
import org.quesel.App
import org.quesel.Prefs
import org.quesel.R
import org.quesel.core.net.Translator
import org.quesel.core.net.Feature
import org.quesel.Vault
import java.io.IOException

/** One cloud translator: request building and response parsing. Keys are read here, on a worker. */
private interface CloudTranslator {
    fun translate(texts: List<String>, target: String, source: String?): List<String>
}

/** Cloud translators, one object per provider, keyed by the typed translator the settings name. */
object Translators {
    private val providers = mapOf(
        Translator.DEEPL to DeepL, Translator.GOOGLE to GoogleCloud, Translator.MICROSOFT to Microsoft,
        Translator.LIBRETRANSLATE to LibreTranslate, Translator.AI to AiTranslator,
    )

    fun translate(engine: Translator, texts: List<String>, target: String, source: String?): List<String> =
        (providers[engine] ?: throw IOException(App.instance.getString(R.string.net_unknown_translation_engine, engine.id))).translate(texts, target, source)
}

private object DeepL : CloudTranslator {
    override fun translate(texts: List<String>, target: String, source: String?): List<String> {
        val k = Vault.get(App.instance, "deepl_key") ?: throw IOException(App.instance.getString(R.string.net_no_deepl_key))
        val host = if (k.endsWith(":fx")) "api-free.deepl.com" else "api.deepl.com"
        val body = JSONObject().put("text", JSONArray(texts)).put("target_lang", target.uppercase())
        source?.let { body.put("source_lang", it.uppercase()) }
        val r = Net.request(Feature.TRANSLATE, "https://$host/v2/translate", "POST",
            mapOf("Authorization" to "DeepL-Auth-Key $k"), body.toString().toByteArray(), "application/json", 1 shl 20)
        if (r.code != 200) throw HttpException(r.code, r.body)
        val arr = JSONObject(r.text).getJSONArray("translations")
        return (0 until arr.length()).map { arr.getJSONObject(it).getString("text") }
    }
}

private object GoogleCloud : CloudTranslator {
    override fun translate(texts: List<String>, target: String, source: String?): List<String> {
        val k = Vault.get(App.instance, "google_key") ?: throw IOException(App.instance.getString(R.string.net_no_google_key))
        val body = JSONObject().put("q", JSONArray(texts)).put("target", target).put("format", "text")
        source?.let { body.put("source", it) }
        val r = Net.request(Feature.TRANSLATE, "https://translation.googleapis.com/language/translate/v2", "POST",
            mapOf("X-Goog-Api-Key" to k), body.toString().toByteArray(), "application/json", 1 shl 20)
        if (r.code != 200) throw HttpException(r.code, r.body)
        val arr = JSONObject(r.text).getJSONObject("data").getJSONArray("translations")
        // Cloud Translation HTML-escapes its text; legacy mode keeps line breaks.
        return (0 until arr.length()).map { Html.fromHtml(arr.getJSONObject(it).getString("translatedText"), Html.FROM_HTML_MODE_LEGACY).toString() }
    }
}

private object Microsoft : CloudTranslator {
    override fun translate(texts: List<String>, target: String, source: String?): List<String> {
        val k = Vault.get(App.instance, "ms_key") ?: throw IOException(App.instance.getString(R.string.net_no_ms_key))
        val body = JSONArray(texts.map { JSONObject().put("Text", it) })
        val h = buildMap { put("Ocp-Apim-Subscription-Key", k); Prefs.msRegion.takeIf { it.isNotEmpty() }?.let { put("Ocp-Apim-Subscription-Region", it) } }
        val r = Net.request(Feature.TRANSLATE, "https://api.cognitive.microsofttranslator.com/translate?api-version=3.0&to=${Engines.enc(target)}" +
            (source?.let { "&from=${Engines.enc(it)}" } ?: ""), "POST", h, body.toString().toByteArray(), "application/json", 1 shl 20)
        if (r.code != 200) throw HttpException(r.code, r.body)
        val arr = JSONArray(r.text)
        return (0 until arr.length()).map { arr.getJSONObject(it).getJSONArray("translations").getJSONObject(0).getString("text") }
    }
}

/**
 * LibreTranslate: one decrypted key per call and one request for the whole batch (a dense screen
 * has dozens of lines). Older servers only accept a string and one text at a time; those get a
 * per-text fallback with the key already decrypted.
 */
private object LibreTranslate : CloudTranslator {
    override fun translate(texts: List<String>, target: String, source: String?): List<String> {
        val base = Prefs.libreUrl.takeIf { it.isNotEmpty() } ?: throw IOException(App.instance.getString(R.string.net_no_libre_url))
        val key = Vault.get(App.instance, "libre_key")?.takeIf { it.isNotBlank() }
        // A key never travels unencrypted, whatever an imported settings file says.
        if (key != null && !base.startsWith("https://", ignoreCase = true))
            throw IOException(App.instance.getString(R.string.net_libre_plain_http))
        fun request(q: Any) = Net.request(Feature.TRANSLATE, "$base/translate", "POST",
            body = JSONObject().put("q", q).put("source", source ?: "auto").put("target", target).put("format", "text")
                .apply { if (key != null) put("api_key", key) }.toString().toByteArray(),
            contentType = "application/json", maxBytes = 1 shl 20)

        fun one(t: String): String {
            val r = request(t)
            if (r.code != 200) throw HttpException(r.code, r.body)
            return parse(r.text, 1)?.singleOrNull() ?: throw IOException(App.instance.getString(R.string.net_libre_no_text))
        }
        // One text: the plain string request every server version takes, without a batch try first.
        if (texts.size == 1) return listOf(one(texts[0]))
        val batch = request(JSONArray(texts))
        if (batch.code == 200) parse(batch.text, texts.size)?.let { return it }
        // A 200 in another shape, or 400/404/422, means this server does not take an array;
        // anything else is a real failure. The per-text loop is the old string request.
        if (batch.code != 200 && batch.code !in setOf(400, 404, 422)) throw HttpException(batch.code, batch.body)
        return texts.map(::one)
    }

    private fun parse(json: String, count: Int): List<String>? = when (val t = JSONObject(json).opt("translatedText")) {
        is JSONArray -> if (t.length() == count) (0 until count).map { t.getString(it) } else null
        is String -> if (count == 1) listOf(t) else null
        else -> null
    }
}

private object AiTranslator : CloudTranslator {
    override fun translate(texts: List<String>, target: String, source: String?): List<String> {
        val endpoint = AiEndpoints.firstInChatOrder() ?: throw IOException(App.instance.getString(R.string.net_no_ai_endpoint))
        val numbered = texts.mapIndexed { i, t -> "[$i] $t" }.joinToString("\n")
        val out = AiChat.ask(
            endpoint, AiEndpoints.key(endpoint.id),
            "Translate each numbered segment into language '$target'. Reply with the same [n] numbering, one segment per line, nothing else.\n\n$numbered",
            emptyList(), feature = Feature.TRANSLATE,
        )
        val map = Regex("""^\[(\d+)]\s?(.*)$""", RegexOption.MULTILINE).findAll(out)
            .associate { it.groupValues[1].toInt() to it.groupValues[2] }
        return texts.indices.map { map[it] ?: texts[it] }
    }
}
