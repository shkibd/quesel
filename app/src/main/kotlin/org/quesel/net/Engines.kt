package org.quesel.net

import org.json.JSONArray
import org.json.JSONObject
import org.quesel.AiEndpoint
import org.quesel.AiEndpoints
import org.quesel.App
import org.quesel.Prefs
import org.quesel.Vault
import org.quesel.core.net.ProviderOrder
import java.io.IOException
import java.net.URLEncoder

/** The provider wants the user to answer its consent page ([url]) before it shows results. */
class ConsentNeeded(val url: String) : IOException("Consent page")

class WebResult(val title: String, val url: String, val snippet: String)

/**
 * The provider facade: text search here, and dispatch to the per-family providers in this
 * package (reverse image, cloud translation, AI chat). Provider ids are persisted settings
 * values, so they stay stable strings; adding a provider adds an object and one map entry.
 */
object Engines {
    internal fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    // ---------------------------------------------------------------- text search
    val TEXT_TEMPLATES = mapOf(
        "google" to "https://www.google.com/search?q=%s",
        "bing" to "https://www.bing.com/search?q=%s",
        "duckduckgo" to "https://duckduckgo.com/?q=%s",
        "startpage" to "https://www.startpage.com/do/search?q=%s",
        "brave" to "https://search.brave.com/search?q=%s",
        "ecosia" to "https://www.ecosia.org/search?q=%s",
        "qwant" to "https://www.qwant.com/?q=%s",
    )

    /** URL to open in the browser for a text query. */
    fun textSearchUrl(q: String, engine: String = Prefs.textEngine): String {
        val tpl = when (engine) {
            "searxng" -> Prefs.searxUrl.takeIf { it.isNotEmpty() }?.let { "$it/search?q=%s" }
            "custom" -> Prefs.textCustomUrl.takeIf { "%s" in it }
            else -> TEXT_TEMPLATES[engine]
        } ?: TEXT_TEMPLATES.getValue("duckduckgo")
        return tpl.replace("%s", enc(q))
    }

    /** Structured results fetched in-app (SearXNG JSON API only: small, documented, self-hostable). */
    fun searxResults(q: String): List<WebResult> {
        val base = Prefs.searxUrl
        if (base.isEmpty()) throw IOException("No SearXNG instance configured")
        val url = "$base/search?q=${enc(q)}&format=json&safesearch=1"
        return Net.cached("searx:$url") {
            val r = Net.request(Net.SEARCH, url, headers = mapOf("Accept" to "application/json"), maxBytes = 1 shl 20)
            if (r.code != 200) throw HttpException(r.code, r.body)
            val arr = JSONObject(r.text).optJSONArray("results") ?: JSONArray()
            (0 until minOf(arr.length(), 15)).map {
                val o = arr.getJSONObject(it)
                WebResult(o.optString("title"), o.optString("url"), o.optString("content"))
            }
        }
    }

    // ---------------------------------------------------------------- reverse image search
    /** Every provider, in the default order. */
    val IMAGE_ENGINES = listOf("google", "bing", "yandex", "tineye", "custom")
    val IMAGE_NAMES = mapOf("google" to "Google Lens", "bing" to "Bing", "yandex" to "Yandex", "tineye" to "TinEye", "custom" to "Custom")

    /** The providers in the user's order (Settings → Search), with any new provider appended. */
    val imageOrder: List<String> get() = ProviderOrder.resolve(Prefs.imageOrder, IMAGE_ENGINES)

    /**
     * The result page of an image search refined with words ("this, but red"): the providers'
     * own query parameter on their result URL. TinEye and custom endpoints have none (unchanged).
     */
    fun withQuery(engine: String, url: String, q: String): String {
        if (q.isBlank()) return url
        val key = when (engine) { "google", "bing" -> "q"; "yandex" -> "text"; else -> return url }
        return android.net.Uri.parse(url).buildUpon().appendQueryParameter(key, q).build().toString()
    }

    /** Whether [engine] can refine an image search with words ([withQuery]). */
    fun takesQuery(engine: String) = engine in setOf("google", "bing", "yandex")

    /**
     * Uploads [jpeg] and returns the result-page URL to show. Throws on failure so the caller can
     * try another engine. [cookies] are the WebView's cookies for the provider (Google needs the
     * consent choice the user made there); cookies the provider sets come back via [setCookies].
     */
    fun reverseImage(engine: String, jpeg: ByteArray, cookies: (String) -> String? = { null },
                     setCookies: (String, List<String>?) -> Unit = { _, _ -> }): String =
        Net.cached("img:$engine:" + (if (engine == "custom") "${Prefs.imageCustomUrl}|${Prefs.imageCustomField}:" else "") + Net.sha256(jpeg)) {
            ImageProviders.upload(engine, jpeg, cookies, setCookies)
        }

    // ---------------------------------------------------------------- cloud translation
    val TRANSLATORS = listOf("local", "deepl", "google", "microsoft", "libretranslate", "ai")
    val TRANSLATOR_NAMES = mapOf("local" to "On device", "deepl" to "DeepL", "google" to "Google Cloud", "microsoft" to "Microsoft",
        "libretranslate" to "LibreTranslate", "ai" to "AI assistant")

    /** Whether [engine] has what it needs (key / URL) to be offered in the overlay. Keys are checked by presence only: decrypting one is Keystore work for a worker. */
    fun translatorReady(engine: String): Boolean = when (engine) {
        "local" -> true
        "deepl" -> Vault.has(App.instance, "deepl_key")
        "google" -> Vault.has(App.instance, "google_key")
        "microsoft" -> Vault.has(App.instance, "ms_key")
        "libretranslate" -> Prefs.libreUrl.isNotEmpty()
        "ai" -> aiConfigured
        else -> false
    }

    /** Google Translate's own web page for [text] (no key; shown in the overlay's WebView). */
    fun translateWebUrl(text: String, target: String) =
        "https://translate.google.com/?sl=auto&tl=${enc(target)}&op=translate&text=${enc(text.take(4000))}"

    /** Translates a batch of texts. [source] may be null (auto). */
    fun translateCloud(engine: String, texts: List<String>, target: String, source: String?): List<String> {
        // Everything that changes the answer is in the key: engine, its server, both languages.
        val server = when (engine) {
            "libretranslate" -> Prefs.libreUrl
            "ai" -> AiEndpoints.firstInChatOrder()?.let { "${it.url}|${it.model}" }.orEmpty()
            "microsoft" -> Prefs.msRegion
            else -> ""
        }
        val key = "tr:$engine:$server:${source ?: "auto"}:$target:" + Net.sha256(texts.joinToString("\u0000").toByteArray())
        return Net.cached(key) { Translators.translate(engine, texts, target, source) }
    }

    // ---------------------------------------------------------------- AI (OpenAI-compatible)
    /** Whether at least one endpoint is set up; the AI translation engine and the chat need one. */
    val aiConfigured get() = AiEndpoints.usable.isNotEmpty()

    /** One chat completion; [jpegs] are sent as separate image parts. Works with OpenAI, OpenRouter, Ollama, llama.cpp, vLLM... */
    fun ask(endpoint: AiEndpoint, key: String?, prompt: String, jpegs: List<ByteArray>, feature: String = Net.AI): String =
        AiChat.ask(endpoint, key, prompt, jpegs, feature)
}
