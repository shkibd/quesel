package org.quesel.core.net

/**
 * Which hosts stay inside the app's result WebView. Off is the existing provider-domain rule
 * with its user-content exclusions; on keeps only explicit search/result hosts plus the user's
 * configured search servers, compared by full scheme, host and port.
 */
object WebHosts {
    private val PROVIDER = Regex("""(^|\.)(google\.(com|[a-z]{2}|com\.[a-z]{2}|co\.[a-z]{2})|gstatic\.com|""" +
        """bing\.com|microsoft\.com|msn\.com|yandex\.(com|[a-z]{2}|com\.[a-z]{2})|yastatic\.net|ya\.ru|tineye\.com|""" +
        """duckduckgo\.com|duck\.ai|startpage\.com|search\.brave\.com|ecosia\.org|qwant\.com)$""", RegexOption.IGNORE_CASE)

    private val USER_CONTENT = Regex("""(^|\.)((sites|docs|drive|script|groups|forms|colab|books|earth|jamboard|mail|myaccount)\.google\.|""" +
        """answers\.microsoft\.com$|(disk|mail)\.yandex\.)""", RegexOption.IGNORE_CASE)

    private const val GOOGLE_TLD = """(?:com|[a-z]{2,3}|com\.[a-z]{2}|co\.[a-z]{2})"""
    private const val YANDEX_TLD = """(?:com|[a-z]{2}|com\.[a-z]{2})"""

    private val STRICT = Regex(
        """^(?:(?:www|lens|translate|consent)\.google\.$GOOGLE_TLD|www\.bing\.com|""" +
            """(?:www\.)?yandex\.$YANDEX_TLD|(?:www\.)?ya\.ru|(?:www\.)?duckduckgo\.com|duck\.ai|""" +
            """search\.brave\.com|(?:www\.)?startpage\.com|(?:www\.)?ecosia\.org|(?:www\.)?qwant\.com|""" +
            """(?:www\.)?tineye\.com)$""",
        RegexOption.IGNORE_CASE,
    )

    /** Whether [url] is a provider page; [configured] are the SearXNG and custom endpoint addresses. */
    fun isProvider(url: String?, strict: Boolean, configured: List<String>): Boolean {
        if (url.isNullOrBlank()) return false
        val origin = UrlOrigin.parse(url)
        if (origin == null) {
            // A bare hostname (no scheme): the provider allowlist still decides, and configured
            // endpoints match only when they name the default HTTPS origin.
            val host = url.lowercase()
            if (host.any { it == '/' || it == ':' || it == '?' || it == '#' || it <= ' ' }) return false
            if (hostKnown(host, strict)) return true
            val implied = UrlOrigin.Origin("https", host, 443)
            return configured.any { setting -> setting.isNotBlank() && UrlOrigin.parse(setting) == implied }
        }
        if (hostKnown(origin.host, strict)) return true
        return configured.any { setting ->
            setting.isNotBlank() && UrlOrigin.parse(setting) == origin
        }
    }

    private fun hostKnown(host: String, strict: Boolean): Boolean =
        if (strict) STRICT.matches(host)
        else PROVIDER.containsMatchIn(host) && !USER_CONTENT.containsMatchIn(host)
}
