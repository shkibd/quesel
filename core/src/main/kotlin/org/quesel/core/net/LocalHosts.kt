package org.quesel.core.net

/**
 * Which hosts count as the user's own network, where self-hosted services (SearXNG,
 * LibreTranslate, Ollama...) may be reached over plain HTTP.
 *
 * Local: `localhost`, `.local`, `.lan`, `.home.arpa` names; IPv4 loopback and the private ranges
 * 10/8, 172.16/12, 192.168/16; IPv6 loopback `::1` and unique local addresses fc00::/7, bracketed
 * or not. Not 100.64.0.0/10: that is the carrier's shared address space (CGNAT), so plain HTTP
 * there crosses the provider's network.
 */
object LocalHosts {
    fun isLocal(host: String): Boolean {
        val h = host.lowercase().let { if (it.startsWith("[") && it.endsWith("]")) it.substring(1, it.length - 1) else it }
        if (h == "localhost" || h.endsWith(".local") || h.endsWith(".lan") || h.endsWith(".home.arpa")) return true
        if (':' in h) return ipv6(h)?.let { it.all { g -> g == 0 }.not() && (isLoopback(it) || it[0] and 0xfe00 == 0xfc00) } == true
        // An IPv4 literal only: "10.0.0.1.example.com" is a public name, not a LAN address.
        val parts = h.split('.')
        if (parts.size != 4) return false
        val p = parts.map { it.toIntOrNull()?.takeIf { n -> n in 0..255 && it == n.toString() } ?: return false }
        return p[0] == 10 || p[0] == 127 || (p[0] == 192 && p[1] == 168) || (p[0] == 172 && p[1] in 16..31)
    }

    private fun isLoopback(g: IntArray) = (0 until 7).all { g[it] == 0 } && g[7] == 1

    /** The eight 16-bit groups of a plain IPv6 literal (`::` allowed; no zone id, no dotted IPv4), or null. */
    private fun ipv6(s: String): IntArray? {
        if (s.isEmpty() || s.any { !(it.isDigit() || it in 'a'..'f' || it == ':') }) return null
        val halves = s.split("::")
        if (halves.size > 2) return null
        fun groups(part: String): List<Int>? = if (part.isEmpty()) emptyList() else part.split(':').map { g ->
            if (g.isEmpty() || g.length > 4) return null
            g.toInt(16)
        }
        val head = groups(halves[0]) ?: return null
        val tail = if (halves.size == 2) groups(halves[1]) ?: return null else emptyList()
        val n = head.size + tail.size
        if (halves.size == 1 && n != 8 || halves.size == 2 && n > 7) return null
        return IntArray(8).also { out ->
            head.forEachIndexed { i, v -> out[i] = v }
            tail.forEachIndexed { i, v -> out[8 - tail.size + i] = v }
        }
    }
}
