package org.quesel.core.net

/**
 * A search site whose result pages the app can read and show in its own layout. [host] and [paths]
 * say which addresses are its result pages, [pictures] where the thumbnails on them come from: the
 * list fetches no picture from anywhere else.
 */
enum class ResultSite(host: String, private val paths: Set<String>, pictures: String?) {
    GOOGLE("""(.+\.)?google\.${ProviderUrls.GOOGLE_TLD}""", setOf("/search"), """[a-z0-9-]+(\.[a-z0-9-]+)*\.(gstatic|googleusercontent)\.com"""),
    BING("""(www\.|cn\.)?bing\.com""", setOf("/search", "/images/search"), """(www|th|ts\d|tse\d+(-mm|\.mm|\.explicit)?)\.bing\.(com|net)"""),
    YANDEX("""(www\.)?yandex\.(com|ru|by|kz|uz|com\.tr|com\.ge|com\.am|eu)""", setOf("/images/search", "/images/touch/search"), """avatars\.mds\.yandex\.net"""),
    TINEYE("""(www\.)?tineye\.com""", setOf("/search"), """img\.tineye\.com"""),
    DUCKDUCKGO("""(www\.)?duckduckgo\.com""", setOf("/"), """(external-content\.)?duckduckgo\.com"""),
    BRAVE("""search\.brave\.com""", setOf("/search"), """imgs\.search\.brave\.com"""),
    STARTPAGE("""(www\.)?startpage\.com""", setOf("/do/search", "/sp/search"), null),
    ECOSIA("""www\.ecosia\.org""", setOf("/search"), null),
    QWANT("""(www\.)?qwant\.com""", setOf("/"), """s\d?\.qwant\.com"""),
    ;

    private val host = Regex(host)
    private val pictures = pictures?.let { Regex("https://$it/\\S*") }

    /** Whether [url] is one of this site's result pages. */
    fun isResults(url: String): Boolean {
        val name = ProviderUrls.httpsHost(url) ?: return false
        if (!host.matches(name) || ProviderUrls.isGoogleConsent(name)) return false
        val path = java.net.URI(url).path.orEmpty().trimEnd('/').ifEmpty { "/" }
        // TinEye puts the search's id into the path.
        return path in paths || (this == TINEYE && path.startsWith("/search/"))
    }

    fun isPicture(url: String): Boolean = pictures?.matches(url) == true

    /** Whether [url] leads to a result through the site itself, which is only sure to work from its own page. */
    fun isRedirect(url: String): Boolean = when (this) {
        GOOGLE -> ProviderUrls.isGoogleResult(url)
        BRAVE -> ProviderUrls.httpsHost(url)?.let(host::matches) == true && java.net.URI(url).path.orEmpty().startsWith("/go/")
        else -> false
    }

    companion object {
        /** The site [url] is a result page of, null for any other page. */
        fun of(url: String): ResultSite? = entries.firstOrNull { it.isResults(url) }
    }
}
