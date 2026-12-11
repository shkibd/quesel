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
        if (h == "localhost" || localSuffix(h, ".local") || localSuffix(h, ".lan") || localSuffix(h, ".home.arpa")) return true
        if (':' in h) return ipv6(h)?.let { it.all { g -> g == 0 }.not() && (isLoopback(it) || it[0] and 0xfe00 == 0xfc00) } == true
        // An IPv4 literal only: "10.0.0.1.example.com" is a public name, not a LAN address.
        val parts = h.split('.')
        if (parts.size != 4) return false
        val p = parts.map { it.toIntOrNull()?.takeIf { n -> n in 0..255 && it == n.toString() } ?: return false }
        return p[0] == 10 || p[0] == 127 || (p[0] == 192 && p[1] == 168) || (p[0] == 172 && p[1] in 16..31)
    }

    /** [h] ends in [suffix] with a non-empty label before it: bare `.local` and `x..local` are not names. */
    private fun localSuffix(h: String, suffix: String): Boolean =
        h.endsWith(suffix) && h.length > suffix.length && h[h.length - suffix.length - 1] != '.'

    /** Whether [host] is a name ([isLocal] by its suffix), not an address literal: only a name needs resolving. */
    fun isName(host: String): Boolean {
        val h = host.lowercase()
        return isLocal(h) && !h.startsWith("[") && ':' !in h && !h.all { it.isDigit() || it == '.' }
    }

    /**
     * Whether a resolved address is one [isLocal] accepts as a literal: IPv4 loopback and the
     * private ranges, IPv6 loopback and unique local addresses. A local name ([isName]) is only
     * trusted after it resolves to such an address: a hostile or misconfigured DNS server can
     * answer `nas.lan` with a public address, and plain HTTP would then leave the network.
     * [bytes] is the 4- or 16-byte form `InetAddress.address` gives; an IPv4-mapped IPv6 address
     * is not local, as for literals.
     */
    fun isLocalAddress(bytes: ByteArray): Boolean = when (bytes.size) {
        4 -> {
            val a = bytes[0].toInt() and 0xff
            val b = bytes[1].toInt() and 0xff
            a == 10 || a == 127 || (a == 192 && b == 168) || (a == 172 && b in 16..31)
        }
        16 -> {
            val g = IntArray(8) { ((bytes[2 * it].toInt() and 0xff) shl 8) or (bytes[2 * it + 1].toInt() and 0xff) }
            isLoopback(g) || g[0] and 0xfe00 == 0xfc00
        }
        else -> false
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
