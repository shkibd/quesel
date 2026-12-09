package org.quesel.net

import android.net.Uri
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import org.quesel.App
import org.quesel.AiEndpoint
import org.quesel.AiEndpoints
import org.quesel.Prefs
import org.quesel.Vault
import org.quesel.core.net.ProviderOrder
import java.io.IOException
import java.net.URLEncoder

/** The provider wants the user to answer its consent page ([url]) before it shows results. */
class ConsentNeeded(val url: String) : IOException("Consent page")

class WebResult(val title: String, val url: String, val snippet: String)

/**
 * Search, reverse-image, cloud translation and AI providers. Each is a few lines of request
 * building + response parsing over [Net]; adding one means adding a `when` branch.
 *
 * Reverse image search has no stable public result API at Google/Bing/Yandex/TinEye, so the app
 * uploads the (cropped, downscaled, re-encoded) selection itself and shows the provider's own
 * result page in the overlay's locked-down WebView (ui/Web.kt): no scraping, no HTML parsed.
 */
object Engines {
    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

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
        return Uri.parse(url).buildUpon().appendQueryParameter(key, q).build().toString()
    }

    /** Whether [engine] can refine an image search with words ([withQuery]). */
    fun takesQuery(engine: String) = engine in setOf("google", "bing", "yandex")

    /**
     * Uploads [jpeg] and returns the result-page URL to show. Throws on failure so the caller can
     * try another engine. [cookies] are the WebView's cookies for the provider (Google needs the
     * consent choice the user made there); cookies the provider sets come back via [setCookies].
     */
    fun reverseImage(engine: String, jpeg: ByteArray, cookies: (String) -> String? = { null },
                     setCookies: (String, List<String>?) -> Unit = { _, _ -> }): String = Net.cached("img:$engine:" + (if (engine == "custom") "${Prefs.imageCustomUrl}|${Prefs.imageCustomField}:" else "") + Net.sha256(jpeg)) {
        when (engine) {
            "bing" -> {
                val mp = Multipart().field("imgurl", "").field("cbir", "sbi")
                    .field("imageBin", Base64.encodeToString(jpeg, Base64.NO_WRAP))
                val r = Net.request(Net.IMAGE, "https://www.bing.com/images/search?view=detailv2&iss=sbiupload&FORM=SBIHMP",
                    "POST", body = mp.build(), contentType = mp.contentType, maxBytes = 256 shl 10)
                r.location?.takeIf { r.code in 300..399 && "insightsToken" in it } ?: throw IOException("Bing did not accept the image")
            }
            "yandex" -> {
                val mp = Multipart().file("upfile", "image.jpg", "image/jpeg", jpeg)
                val req = enc("""{"blocks":[{"block":"b-page_type_search-by-image__link"}]}""")
                val r = Net.request(Net.IMAGE, "https://yandex.com/images/search?rpt=imageview&format=json&request=$req",
                    "POST", body = mp.build(), contentType = mp.contentType, maxBytes = 256 shl 10)
                val id = runCatching {
                    JSONObject(r.text).getJSONArray("blocks").getJSONObject(0).getJSONObject("params").getString("cbirId")
                }.getOrNull() ?: throw IOException("Yandex did not accept the image (HTTP ${r.code})")
                "https://yandex.com/images/search?rpt=imageview&cbir_id=${enc(id)}"
            }
            "tineye" -> {
                val mp = Multipart().file("image", "image.jpg", "image/jpeg", jpeg)
                val r = Net.request(Net.IMAGE, "https://tineye.com/api/v1/result_json/?sort=score&order=desc",
                    "POST", body = mp.build(), contentType = mp.contentType, maxBytes = 1 shl 20)
                // TinEye answers 4xx with a JSON body when nothing matched; the hash still opens a result page.
                val hash = runCatching { JSONObject(r.text).getString("query_hash") }.getOrNull()
                    ?: throw IOException("TinEye did not accept the image (HTTP ${r.code})")
                "https://tineye.com/search/$hash"
            }
            "google" -> {
                val mp = Multipart().file("encoded_image", "image.jpg", "image/jpeg", jpeg)
                val url = "https://lens.google.com/v3/upload?hl=${java.util.Locale.getDefault().language}&re=df&ep=gsbubb&st=${System.currentTimeMillis()}"
                val r = Net.request(Net.IMAGE, url, "POST", headers = listOfNotNull(cookies("https://lens.google.com")?.let { "Cookie" to it }).toMap(),
                    body = mp.build(), contentType = mp.contentType, maxBytes = 256 shl 10)
                setCookies("https://lens.google.com", r.headers.entries.firstOrNull { it.key.equals("Set-Cookie", true) }?.value)
                val loc = r.location ?: throw IOException("Google Lens did not accept the image (HTTP ${r.code})")
                // Without a stored consent choice (EU) Google answers with its consent page. The user
                // answers it in the WebView once; the caller then uploads again with that choice.
                if (Uri.parse(loc).host?.startsWith("consent.") == true) throw ConsentNeeded(loc)
                loc
            }
            "custom" -> {
                val url = Prefs.imageCustomUrl.takeIf { it.isNotBlank() } ?: throw IOException("No custom endpoint configured")
                val mp = Multipart().file(Prefs.imageCustomField, "image.jpg", "image/jpeg", jpeg)
                val r = Net.request(Net.IMAGE, url, "POST", body = mp.build(), contentType = mp.contentType, maxBytes = 256 shl 10)
                r.location ?: throw IOException("Custom endpoint returned no redirect (HTTP ${r.code})")
            }
            else -> throw IOException("Unknown engine $engine")
        }
    }

    // ---------------------------------------------------------------- cloud translation
    val TRANSLATORS = listOf("local", "deepl", "google", "microsoft", "libretranslate", "ai")
    val TRANSLATOR_NAMES = mapOf("local" to "On device", "deepl" to "DeepL", "google" to "Google Cloud", "microsoft" to "Microsoft",
        "libretranslate" to "LibreTranslate", "ai" to "AI assistant")

    /** Whether [engine] has what it needs (key / URL) to be offered in the overlay. */
    fun translatorReady(engine: String): Boolean = when (engine) {
        "local" -> true
        "deepl" -> Vault.get(App.instance, "deepl_key") != null
        "google" -> Vault.get(App.instance, "google_key") != null
        "microsoft" -> Vault.get(App.instance, "ms_key") != null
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
        return Net.cached(key) {
            when (engine) {
                "libretranslate" -> texts.map { t ->
                    val base = Prefs.libreUrl.takeIf { it.isNotEmpty() } ?: throw IOException("No LibreTranslate URL configured")
                    val body = JSONObject().put("q", t).put("source", source ?: "auto").put("target", target).put("format", "text")
                    Vault.get(App.instance, "libre_key")?.takeIf { it.isNotBlank() }?.let {
                        // A key never travels unencrypted, whatever an imported settings file says.
                        if (!base.startsWith("https://", ignoreCase = true)) throw IOException("LibreTranslate uses plain HTTP: use HTTPS or remove its API key")
                        body.put("api_key", it)
                    }
                    val r = Net.request(Net.TRANSLATE, "$base/translate", "POST", body = body.toString().toByteArray(),
                        contentType = "application/json", maxBytes = 1 shl 20)
                    if (r.code != 200) throw HttpException(r.code, r.body)
                    JSONObject(r.text).getString("translatedText")
                }
                "deepl" -> {
                    val k = Vault.get(App.instance, "deepl_key") ?: throw IOException("No DeepL API key set")
                    val host = if (k.endsWith(":fx")) "api-free.deepl.com" else "api.deepl.com"
                    val body = JSONObject().put("text", JSONArray(texts)).put("target_lang", target.uppercase())
                    source?.let { body.put("source_lang", it.uppercase()) }
                    val r = Net.request(Net.TRANSLATE, "https://$host/v2/translate", "POST",
                        mapOf("Authorization" to "DeepL-Auth-Key $k"), body.toString().toByteArray(), "application/json", 1 shl 20)
                    if (r.code != 200) throw HttpException(r.code, r.body)
                    val arr = JSONObject(r.text).getJSONArray("translations")
                    (0 until arr.length()).map { arr.getJSONObject(it).getString("text") }
                }
                "google" -> {
                    val k = Vault.get(App.instance, "google_key") ?: throw IOException("No Google Cloud Translation API key set")
                    val body = JSONObject().put("q", JSONArray(texts)).put("target", target).put("format", "text")
                    source?.let { body.put("source", it) }
                    val r = Net.request(Net.TRANSLATE, "https://translation.googleapis.com/language/translate/v2", "POST",
                        mapOf("X-Goog-Api-Key" to k), body.toString().toByteArray(), "application/json", 1 shl 20)
                    if (r.code != 200) throw HttpException(r.code, r.body)
                    val arr = JSONObject(r.text).getJSONObject("data").getJSONArray("translations")
                    (0 until arr.length()).map { android.text.Html.fromHtml(arr.getJSONObject(it).getString("translatedText"), 0).toString() }
                }
                "microsoft" -> {
                    val k = Vault.get(App.instance, "ms_key") ?: throw IOException("No Microsoft Translator key set")
                    val body = JSONArray(texts.map { JSONObject().put("Text", it) })
                    val h = buildMap { put("Ocp-Apim-Subscription-Key", k); Prefs.msRegion.takeIf { it.isNotEmpty() }?.let { put("Ocp-Apim-Subscription-Region", it) } }
                    val r = Net.request(Net.TRANSLATE, "https://api.cognitive.microsofttranslator.com/translate?api-version=3.0&to=${enc(target)}" +
                        (source?.let { "&from=${enc(it)}" } ?: ""), "POST", h, body.toString().toByteArray(), "application/json", 1 shl 20)
                    if (r.code != 200) throw HttpException(r.code, r.body)
                    val arr = JSONArray(r.text)
                    (0 until arr.length()).map { arr.getJSONObject(it).getJSONArray("translations").getJSONObject(0).getString("text") }
                }
                "ai" -> {
                    val endpoint = AiEndpoints.firstInChatOrder() ?: throw IOException("No AI endpoint configured")
                    val numbered = texts.mapIndexed { i, t -> "[$i] $t" }.joinToString("\n")
                    val out = ask(
                        endpoint,
                        AiEndpoints.key(endpoint.id),
                        "Translate each numbered segment into language '$target'. Reply with the same [n] numbering, one segment per line, nothing else.\n\n$numbered",
                        emptyList(), feature = Net.TRANSLATE,
                    )
                    val map = Regex("""^\[(\d+)]\s?(.*)$""", RegexOption.MULTILINE).findAll(out)
                        .associate { it.groupValues[1].toInt() to it.groupValues[2] }
                    texts.indices.map { map[it] ?: texts[it] }
                }
                else -> throw IOException("Unknown translation engine $engine")
            }
        }
    }

    // ---------------------------------------------------------------- AI (OpenAI-compatible)
    /** Whether at least one endpoint is set up; the AI translation engine and the chat need one. */
    val aiConfigured get() = AiEndpoints.usable.isNotEmpty()

    /** One chat completion; [jpegs] are sent as separate image parts. Works with OpenAI, OpenRouter, Ollama, llama.cpp, vLLM... */
    fun ask(endpoint: AiEndpoint, key: String?, prompt: String, jpegs: List<ByteArray>, feature: String = Net.AI): String {
        if (endpoint.url.isEmpty() || endpoint.model.isEmpty()) throw IOException("No AI endpoint configured")
        val content = JSONArray().put(JSONObject().put("type", "text").put("text", prompt))
        for (jpeg in jpegs) content.put(JSONObject().put("type", "image_url").put("image_url",
            JSONObject().put("url", "data:image/jpeg;base64," + Base64.encodeToString(jpeg, Base64.NO_WRAP))))
        val body = JSONObject().put("model", endpoint.model).put("max_tokens", 2048).put("temperature", 0.2)
            .put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", content)))
        val bearer = key?.takeIf { it.isNotBlank() }
        // A key never travels unencrypted, whatever an imported settings file says.
        if (bearer != null && !endpoint.url.startsWith("https://", ignoreCase = true))
            throw IOException("This endpoint uses plain HTTP: use HTTPS or remove its API key")
        val headers = bearer?.let { mapOf("Authorization" to "Bearer $it") } ?: emptyMap()
        val cacheKey = "ai:${endpoint.url}:${endpoint.model}:$feature:" + Net.sha256(body.toString().toByteArray())
        return Net.cached(cacheKey) {
            val r = Net.request(feature, "${endpoint.url}/chat/completions", "POST", headers,
                body.toString().toByteArray(), "application/json", 2 shl 20)
            if (r.code != 200) throw IOException("AI endpoint: HTTP ${r.code} ${r.text.take(200)}")
            // Reasoning models spend part of the token budget thinking; say so when the answer was cut.
            val choice = JSONObject(r.text).getJSONArray("choices").getJSONObject(0)
            val message = choice.getJSONObject("message")
            // No content (a tool call, a refusal, an empty reply) is a failure, so nothing is cached.
            val text = (if (message.isNull("content")) "" else message.optString("content")).trim()
            if (text.isEmpty()) {
                val refusal = if (message.isNull("refusal")) "" else message.optString("refusal").take(200)
                throw IOException(refusal.ifBlank { "AI endpoint returned no answer (${choice.optString("finish_reason").ifBlank { "no reason" }})" })
            }
            if (choice.optString("finish_reason") == "length") "$text …\n\n(The answer was cut off at the length limit.)" else text
        }
    }
}
