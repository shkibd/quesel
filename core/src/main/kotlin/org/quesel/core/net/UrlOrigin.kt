package org.quesel.core.net

/**
 * Parses the scheme, host and port of an http(s) or template URL without [java.net.URI] rejecting
 * hostnames with underscores (common on LAN NAS names) or search templates holding `%s`.
 */
object UrlOrigin {
    data class Origin(val scheme: String, val host: String, val port: Int)

    private val SCHEME = Regex("[a-z][a-z0-9+.-]*")

    fun parse(url: String): Origin? {
        val s = url.trim()
        if (s.isEmpty() || s.any { it <= ' ' || it == '\\' || it == '\u007f' }) return null
        val colon = s.indexOf(':')
        if (colon <= 0) return null
        val scheme = s.substring(0, colon).lowercase()
        if (!SCHEME.matches(scheme) || !s.startsWith("//", colon + 1)) return null
        val start = colon + 3
        var end = s.length
        for (i in start until s.length) {
            val c = s[i]
            if (c == '/' || c == '?' || c == '#') { end = i; break }
        }
        val authority = s.substring(start, end)
        if (authority.isEmpty()) return null
        val hostPort = authority.substring(authority.lastIndexOf('@') + 1)
        if (hostPort.isEmpty()) return null
        val host: String
        val portText: String?
        if (hostPort.startsWith("[")) {
            val close = hostPort.indexOf(']')
            if (close < 1) return null
            host = hostPort.substring(0, close + 1).lowercase()
            val rest = hostPort.substring(close + 1)
            when {
                rest.isEmpty() -> portText = null
                rest.startsWith(":") -> portText = rest.substring(1)
                else -> return null
            }
        } else {
            val cut = hostPort.indexOf(':')
            if (cut >= 0) {
                if (hostPort.indexOf(':', cut + 1) >= 0) return null
                host = hostPort.substring(0, cut).lowercase()
                portText = hostPort.substring(cut + 1)
            } else {
                host = hostPort.lowercase()
                portText = null
            }
        }
        if (host.isEmpty() || host.any { it == '/' || it == '?' || it == '#' || it == '@' }) return null
        val port = if (portText == null) {
            if (scheme == "http") 80 else 443
        } else {
            if (portText.isEmpty() || portText.any { !it.isDigit() }) return null
            val n = portText.toIntOrNull() ?: return null
            if (n !in 0..65535) return null
            n
        }
        return Origin(scheme, host, port)
    }
}
