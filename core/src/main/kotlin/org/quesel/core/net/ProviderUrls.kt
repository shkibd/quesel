package org.quesel.core.net

/** Server values that become part of a provider URL, checked before they are interpolated. */
object ProviderUrls {
    private val TINEYE_HASH = Regex("[0-9a-fA-F]{1,128}")

    /** TinEye's query hash: hex only, so a malformed answer cannot add a path or query to the URL. */
    fun tinEyeHash(value: String): String? = value.takeIf { TINEYE_HASH.matches(it) }

    /**
     * Google's consent hosts: consent.google.* and consent.youtube.* with a real domain shape
     * (com, a two- or three-letter ccTLD, com.<cc> or co.<cc>).
     */
    private val GOOGLE_CONSENT = Regex("""consent\.(google|youtube)\.(com|[a-z]{2,3}|com\.[a-z]{2}|co\.[a-z]{2})""")

    fun isGoogleConsent(host: String): Boolean = GOOGLE_CONSENT.matches(host.lowercase())

    private val GOOGLE = Regex("""(.+\.)?google\.(com|[a-z]{2}|com\.[a-z]{2}|co\.[a-z]{2})""")
    private val BING = Regex("""(.+\.)?bing\.com""")

    /** A Lens upload's redirect: HTTPS on a Google domain (lens.google.com, www.google.<cc>...). */
    fun isGoogleResult(url: String): Boolean = httpsHost(url)?.let(GOOGLE::matches) == true

    /** A Bing upload's redirect: HTTPS on bing.com. */
    fun isBingResult(url: String): Boolean = httpsHost(url)?.let(BING::matches) == true

    /**
     * The lower-case host of an absolute HTTPS URL without user info, else null. A redirect that
     * names a user ("https://bing.com@evil.example") or another scheme is never a provider page.
     */
    private fun httpsHost(url: String): String? {
        val u = try { java.net.URI(url) } catch (_: java.net.URISyntaxException) { return null } // malformed: no host
        if (!u.scheme.equals("https", ignoreCase = true) || u.rawUserInfo != null) return null
        return u.host?.lowercase()?.takeIf { it.isNotEmpty() }
    }
}
