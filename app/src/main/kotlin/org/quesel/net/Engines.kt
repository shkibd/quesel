package org.quesel.net

import org.json.JSONArray
import org.json.JSONObject
import org.quesel.AiEndpoint
import org.quesel.AiEndpoints
import org.quesel.App
import org.quesel.OwnSearches
import org.quesel.Prefs
import org.quesel.R
import org.quesel.core.net.Feature
import org.quesel.Vault
import org.quesel.core.net.ImageProvider
import org.quesel.core.net.TextSearch
import org.quesel.core.net.TextSearchPage
import org.quesel.core.net.Translator
import java.io.IOException
import java.net.URLEncoder

/** The provider wants the user to answer its consent page ([url]) before it shows results. */
class ConsentNeeded(val url: String) : IOException("Consent page")

class WebResult(val title: String, val url: String, val snippet: String)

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
    /**
     * The page a text query really opens, or [TextSearchPage.NotConfigured] when the chosen
     * service of the user is gone. A null or unknown engine is DuckDuckGo.
     */
    fun textSearch(q: String, engine: String = Prefs.textEngine): TextSearchPage =
        TextSearch.resolve(engine, OwnSearches.all, q)

    /** Structured results fetched in-app from [base] (SearXNG JSON API only: small, documented, self-hostable). */
    fun searxResults(q: String, base: String): List<WebResult> {
        val url = "${base.trimEnd('/')}/search?q=${enc(q)}&format=json&safesearch=1"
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
        // An added server is read once: the cache key and the upload use the same address and field.
        OwnSearches.get(image = true, engine).let { own ->
            Net.cached("img:$engine:" + (if (own != null) "${own.url}|${own.field}:" else "") + Net.sha256(jpeg)) {
                if (own != null) ImageProviders.upload(own, jpeg)
                else ImageProviders.upload(ImageProvider.of(engine) ?: throw IOException(App.instance.getString(R.string.net_unknown_image_engine, engine)), jpeg, cookies, setCookies)
            }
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
        // The AI endpoint is resolved once: the cache key and the request use the same one.
        val ai = if (engine == Translator.AI) AiEndpoints.firstInChatOrder() else null
        // The server or region is read once too, for the same reason.
        val server = Translators.serverOf(engine)
        val keyed = when (engine) {
            // The id and key revision too: two accounts on one server and model answer apart.
            Translator.AI -> ai?.let { "${it.id}|${org.quesel.ApiKeys.revision()}|${it.url}|${it.model}" }.orEmpty()
            else -> server
        }
        val key = "tr:${engine.id}:$keyed:${source ?: "auto"}:$target:" +
            Net.sha256(texts.joinToString("") { "${it.length}:$it" }.toByteArray())
        return Net.cached(key) { Translators.translate(engine, texts, target, source, cancelled, ai, server) }
    }

    // ---------------------------------------------------------------- AI (OpenAI-compatible)
    /** Whether at least one endpoint is set up; the AI translation engine and the chat need one. */
    val aiConfigured get() = AiEndpoints.usable.isNotEmpty()

    /**
     * One chat completion; [jpegs] are sent as separate image parts. Works with OpenAI, OpenRouter,
     * Ollama, llama.cpp, vLLM... [key] is read only on a cache miss (see [AiChat.ask]), after the
     * cache key's key revision.
     */
    fun ask(endpoint: AiEndpoint, key: () -> String?, prompt: String, jpegs: List<ByteArray>,
            feature: Feature = Feature.AI, cancellation: Cancellation = Cancellation.NONE): String =
        AiChat.ask(endpoint, key, prompt, jpegs, feature, cancellation = cancellation)
}
