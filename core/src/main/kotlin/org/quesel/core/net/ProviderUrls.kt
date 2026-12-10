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
}
