package org.quesel.core.net

/**
 * The shape of a web address another app may be asked to open. The overlay, the history and
 * scanned codes hand user-seen text to external apps, so a string is a link only when it is
 * unambiguously an absolute http(s) URL with a host: `https:///path` and `http:evil` name none.
 */
object WebLinks {
    /** Whether [url] is absolute http(s) in hierarchical form with a non-blank host. */
    fun isHttpUrl(url: String): Boolean {
        val colon = url.indexOf(':')
        if (colon <= 0) return false
        val scheme = url.substring(0, colon)
        if (!scheme.equals("http", ignoreCase = true) && !scheme.equals("https", ignoreCase = true)) return false
        // The hierarchical form has "//" after the scheme; "http:evil" is opaque and has no host.
        if (!url.startsWith("//", colon + 1)) return false
        val start = colon + 3
        var end = url.length
        for (i in start until url.length) {
            if (url[i] == '/' || url[i] == '?' || url[i] == '#') { end = i; break }
        }
        val authority = url.substring(start, end)
        if (authority.isEmpty()) return false
        // User info ends at the last '@'; a port follows the host, an IPv6 literal sits in brackets.
        val hostPort = authority.substring(authority.lastIndexOf('@') + 1)
        val host = when {
            hostPort.startsWith("[") -> hostPort.substringAfter('[', "").substringBefore(']', "")
            ':' in hostPort -> hostPort.substringBefore(':')
            else -> hostPort
        }
        return host.isNotBlank()
    }
}
