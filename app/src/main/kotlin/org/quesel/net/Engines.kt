package org.quesel.net

import org.json.JSONArray
import org.json.JSONObject
import org.quesel.AiEndpoint
import org.quesel.AiEndpoints
import org.quesel.App
import org.quesel.Prefs
import org.quesel.R
import org.quesel.core.net.Feature
import org.quesel.Vault
import org.quesel.core.net.ImageProvider
import org.quesel.core.net.ProviderOrder
import org.quesel.core.net.TextEngine
import org.quesel.core.net.Translator
import org.quesel.core.settings.SettingsSchema
import java.io.IOException
import java.net.URLEncoder

/** The provider wants the user to answer its consent page ([url]) before it shows results. */
class ConsentNeeded(val url: String) : IOException("Consent page")

class WebResult(val title: String, val url: String, val snippet: String)

/** The configured web search engine; an unknown stored value is DuckDuckGo. */
val Prefs.textEngineKind: TextEngine get() = TextEngine.of(textEngine) ?: TextEngine.DUCKDUCKGO
/** The configured translator; an unknown stored value is on-device translation. */
val Prefs.translatorKind: Translator get() = Translator.of(translateEngine) ?: Translator.LOCAL
/** The fallback translator; null for "none" or an unknown stored value (no fallback). */
val Prefs.translatorFallbackKind: Translator? get() = Translator.of(translateFallback)

/**
 * The provider facade: text search here, and dispatch to the per-family providers in this
 * package (reverse image, cloud translation, AI chat). The provider enums own the persisted
 * ids; adding a provider adds an enum entry and one object.
 */
object Engines {
    internal fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    // ---------------------------------------------------------------- text search
    val TEXT_TEMPLATES = mapOf(
        TextEngine.GOOGLE.id to "https://www.google.com/search?q=%s",
        TextEngine.BING.id to "https://www.bing.com/search?q=%s",
        TextEngine.DUCKDUCKGO.id to "https://duckduckgo.com/?q=%s",
        TextEngine.STARTPAGE.id to "https://www.startpage.com/do/search?q=%s",
        TextEngine.BRAVE.id to "https://search.brave.com/search?q=%s",
        TextEngine.ECOSIA.id to "https://www.ecosia.org/search?q=%s",
        TextEngine.QWANT.id to "https://www.qwant.com/?q=%s",
    )

    /** URL to open in the browser for a text query; an unknown engine searches with DuckDuckGo. */
    fun textSearchUrl(q: String, engine: String = Prefs.textEngineKind.id): String {
        val tpl = when (val e = TextEngine.of(engine) ?: TextEngine.DUCKDUCKGO) {
            TextEngine.SEARXNG -> Prefs.searxUrl.takeIf { it.isNotEmpty() }?.let { "$it/search?q=%s" }
            TextEngine.CUSTOM -> Prefs.textCustomUrl.takeIf { "%s" in it }
            else -> TEXT_TEMPLATES[e.id]
        } ?: TEXT_TEMPLATES.getValue(TextEngine.DUCKDUCKGO.id)
        return tpl.replace("%s", enc(q))
    }

    /** Structured results fetched in-app (SearXNG JSON API only: small, documented, self-hostable). */
    fun searxResults(q: String): List<WebResult> {
        val base = Prefs.searxUrl
        if (base.isEmpty()) throw IOException(App.instance.getString(R.string.net_no_searxng))
        val url = "$base/search?q=${enc(q)}&format=json&safesearch=1"
        return Net.cached("searx:$url") {
            val r = Net.request(Feature.SEARCH, url, headers = mapOf("Accept" to "application/json"), maxBytes = 1 shl 20)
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
    val IMAGE_ENGINES = ImageProvider.entries.map { it.id }
    val IMAGE_NAMES = ImageProvider.entries.associate { it.id to it.label }

    /** The providers in the user's order (Settings → Search), with any new provider appended. */
    val imageOrder: List<String> get() = ProviderOrder.resolve(Prefs.imageOrder, IMAGE_ENGINES)

    /**
     * The result page of an image search refined with words ("this, but red"): the providers'
     * own query parameter on their result URL. TinEye and custom endpoints have none (unchanged).
     */
    fun withQuery(engine: String, url: String, q: String): String {
        if (q.isBlank()) return url
        val key = ImageProvider.of(engine)?.queryParam ?: return url
        return android.net.Uri.parse(url).buildUpon().appendQueryParameter(key, q).build().toString()
    }

    /** Whether [engine] can refine an image search with words ([withQuery]). */
    fun takesQuery(engine: String) = ImageProvider.of(engine)?.queryParam != null

    /**
     * Uploads [jpeg] and returns the result-page URL to show. Throws on failure so the caller can
     * try another engine. [cookies] are the WebView's cookies for the provider (Google needs the
     * consent choice the user made there); cookies the provider sets come back via [setCookies].
     */
    fun reverseImage(engine: String, jpeg: ByteArray, cookies: (String) -> String? = { null },
                     setCookies: (String, List<String>?) -> Unit = { _, _ -> }): String =
        Net.cached("img:$engine:" + (if (ImageProvider.of(engine) == ImageProvider.CUSTOM)
            "${Prefs.imageCustomUrl}|${SettingsSchema.formFieldName(Prefs.imageCustomField)}:" else "") + Net.sha256(jpeg)) {
            ImageProviders.upload(ImageProvider.of(engine) ?: throw IOException(App.instance.getString(R.string.net_unknown_image_engine, engine)), jpeg, cookies, setCookies)
        }

    // ---------------------------------------------------------------- cloud translation
    val TRANSLATORS = Translator.entries.map { it.id }
    val TRANSLATOR_NAMES = Translator.entries.associate { it.id to it.label }

    /** Whether [engine] has what it needs (key / URL) to be offered in the overlay. Keys are checked by presence only: decrypting one is Keystore work for a worker. */
    fun translatorReady(engine: String): Boolean = when (Translator.of(engine)) {
        Translator.LOCAL -> true
        Translator.DEEPL -> Vault.has(App.instance, "deepl_key")
        Translator.GOOGLE -> Vault.has(App.instance, "google_key")
        Translator.MICROSOFT -> Vault.has(App.instance, "ms_key")
        Translator.LIBRETRANSLATE -> Prefs.libreUrl.isNotEmpty()
        Translator.AI -> aiConfigured
        null -> false
    }

    /** Google Translate's own web page for [text] (no key; shown in the overlay's WebView). */
    fun translateWebUrl(text: String, target: String) =
        "https://translate.google.com/?sl=auto&tl=${enc(target)}&op=translate&text=${enc(text.take(4000))}"

    /** Translates a batch of texts. [source] may be null (auto); [cancelled] stops a per-text fallback. */
    fun translateCloud(engine: Translator, texts: List<String>, target: String, source: String?, cancelled: () -> Boolean = { false }): List<String> {
        // Everything that changes the answer is in the key: engine, its server, both languages.
        val server = when (engine) {
            Translator.LIBRETRANSLATE -> Prefs.libreUrl
            Translator.AI -> AiEndpoints.firstInChatOrder()?.let { "${it.url}|${it.model}" }.orEmpty()
            Translator.MICROSOFT -> Prefs.msRegion
            else -> ""
        }
        val key = "tr:${engine.id}:$server:${source ?: "auto"}:$target:" + Net.sha256(texts.joinToString("\u0000").toByteArray())
        return Net.cached(key) { Translators.translate(engine, texts, target, source, cancelled) }
    }

    // ---------------------------------------------------------------- AI (OpenAI-compatible)
    /** Whether at least one endpoint is set up; the AI translation engine and the chat need one. */
    val aiConfigured get() = AiEndpoints.usable.isNotEmpty()

    /** One chat completion; [jpegs] are sent as separate image parts. Works with OpenAI, OpenRouter, Ollama, llama.cpp, vLLM... */
    fun ask(endpoint: AiEndpoint, key: String?, prompt: String, jpegs: List<ByteArray>, feature: Feature = Feature.AI): String =
        AiChat.ask(endpoint, key, prompt, jpegs, feature)
}
