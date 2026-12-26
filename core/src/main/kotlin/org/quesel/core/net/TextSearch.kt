package org.quesel.core.net

import java.net.URLEncoder

/** A text search as it will really run: a page to open, or the service that is not set up. */
sealed interface TextSearchPage {
    /** The page the search opens and the service that answers it; [own] when the user added it. */
    data class Page(val provider: String, val url: String, val own: OwnSearch? = null) : TextSearchPage

    /** [engine] was chosen but is not there any more, or has no address: the search must not run. */
    data class NotConfigured(val engine: String) : TextSearchPage
}

/**
 * Resolves a configured text search to the page it opens. An added service that is gone is not
 * set up: the caller tells the user instead of silently searching with another one. A null or
 * unknown engine is the default one, DuckDuckGo.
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

    /** [own] are the web search services the user added. */
    fun resolve(engine: String?, own: List<OwnSearch>, query: String): TextSearchPage {
        val added = own.firstOrNull { it.id == engine && !it.image }
        if (added == null && engine != null && OwnSearch.isOwn(engine)) return TextSearchPage.NotConfigured(engine)
        val template = when (added?.kind) {
            null -> null
            OwnSearchKind.SEARXNG -> added.url.trimEnd('/') + "/search?q=%s"
            else -> added.url
        }
        val id = added?.id ?: TextEngine.of(engine)?.id ?: TextEngine.DUCKDUCKGO.id
        return TextSearchPage.Page(id, (template ?: TEMPLATES.getValue(id)).replace("%s", URLEncoder.encode(query, "UTF-8")), added)
    }
}
