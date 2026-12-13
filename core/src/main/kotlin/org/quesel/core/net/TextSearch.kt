package org.quesel.core.net

import java.net.URLEncoder

/** A text search as it will really run: the provider that answers it and the URL to open. */
data class TextSearchPage(val provider: TextEngine, val url: String)

/**
 * Resolves a configured text search to the page it opens. A SearXNG base that is empty, or a
 * custom template without %s, falls back to DuckDuckGo: the returned provider is the one that
 * answers, not the one asked for.
 */
object TextSearch {
    /** The built-in providers' templates, keyed by the persisted engine id. */
    val TEMPLATES = mapOf(
        TextEngine.GOOGLE.id to "https://www.google.com/search?q=%s",
        TextEngine.BING.id to "https://www.bing.com/search?q=%s",
        TextEngine.DUCKDUCKGO.id to "https://duckduckgo.com/?q=%s",
        TextEngine.STARTPAGE.id to "https://www.startpage.com/do/search?q=%s",
        TextEngine.BRAVE.id to "https://search.brave.com/search?q=%s",
        TextEngine.ECOSIA.id to "https://www.ecosia.org/search?q=%s",
        TextEngine.QWANT.id to "https://www.qwant.com/?q=%s",
    )

    /** The page of a built-in provider ([TEMPLATES]) for [query], or null for any other engine: no fallback. */
    fun builtIn(engine: String, query: String): String? =
        TEMPLATES[engine]?.replace("%s", URLEncoder.encode(query, "UTF-8"))

    fun resolve(engine: String?, searxUrl: String, customUrl: String, query: String): TextSearchPage {
        val wanted = TextEngine.of(engine) ?: TextEngine.DUCKDUCKGO
        val resolved: Pair<TextEngine, String>? = when (wanted) {
            TextEngine.SEARXNG -> searxUrl.takeIf { it.isNotEmpty() }?.let { TextEngine.SEARXNG to "$it/search?q=%s" }
            TextEngine.CUSTOM -> customUrl.takeIf { "%s" in it }?.let { TextEngine.CUSTOM to it }
            else -> TEMPLATES[wanted.id]?.let { wanted to it }
        }
        val (provider, template) = resolved ?: (TextEngine.DUCKDUCKGO to TEMPLATES.getValue(TextEngine.DUCKDUCKGO.id))
        return TextSearchPage(provider, template.replace("%s", URLEncoder.encode(query, "UTF-8")))
    }
}
