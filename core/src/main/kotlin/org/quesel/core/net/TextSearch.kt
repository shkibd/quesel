package org.quesel.core.net

import java.net.URLEncoder

/** A text search as it will really run: a page to open, or the provider that is not set up. */
sealed interface TextSearchPage {
    /** The page the search opens and the provider that answers it. */
    data class Page(val provider: TextEngine, val url: String) : TextSearchPage

    /** [engine] was chosen but has no address or no %s placeholder: the search must not run. */
    data class NotConfigured(val engine: TextEngine) : TextSearchPage
}

/**
 * Resolves a configured text search to the page it opens. A SearXNG base that is empty, or a
 * custom template without %s, is not set up: the caller tells the user instead of silently
 * searching with another provider. A null or unknown engine is the default one, DuckDuckGo.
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
        val (provider, template) = resolved ?: return TextSearchPage.NotConfigured(wanted)
        return TextSearchPage.Page(provider, template.replace("%s", URLEncoder.encode(query, "UTF-8")))
    }
}
