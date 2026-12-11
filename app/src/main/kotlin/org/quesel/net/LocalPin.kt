package org.quesel.net

import org.quesel.App
import org.quesel.R
import org.quesel.core.net.LocalHosts
import java.io.IOException
import java.net.InetAddress
import java.net.URL
import java.net.UnknownHostException

/** Plain HTTP to a local name reaches only the local network (see [Net.open] and the result WebView). */
object LocalPin {
    /**
     * A plain-HTTP [u] whose host is a local name (`nas.lan`, `pi.local`) goes to an address the
     * name resolved to, and only if that address is on the local network: a hostile or
     * misconfigured DNS server can answer a `.lan` name with a public address, and the request
     * (keys included) would then leave the network in cleartext. Connecting to the checked
     * address, not the name, also keeps a second lookup from answering differently. Address
     * literals are already checked by [Net.isLocalHost].
     */
    fun pinned(u: URL): URL {
        if (!LocalHosts.isName(u.host)) return u
        val addresses = try { InetAddress.getAllByName(u.host) } catch (e: UnknownHostException) {
            throw IOException(App.instance.getString(R.string.net_local_name_unresolved, u.host), e)
        }
        val local = addresses.firstOrNull { LocalHosts.isLocalAddress(it.address) }
            ?: throw IOException(App.instance.getString(R.string.net_local_name_not_local, u.host))
        // An IPv6 address goes in brackets; a zone id ("%wlan0") cannot occur on the accepted ranges.
        val literal = local.hostAddress.orEmpty().substringBefore('%').let { if (':' in it) "[$it]" else it }
        return URL(u.protocol, literal, u.port, u.file)
    }

    /**
     * For a WebView request (on its own thread, never the UI thread): false when plain-HTTP
     * [host] is a local name that does not resolve to a local-network address. The WebView
     * resolves the name again itself, so this catches a DNS server that answers with a public
     * address, not one that changes its answer between the two lookups.
     */
    fun resolvesLocally(host: String): Boolean {
        if (!LocalHosts.isName(host)) return true
        val addresses = try { InetAddress.getAllByName(host) } catch (e: UnknownHostException) {
            return false // the page cannot load it either
        }
        return addresses.isNotEmpty() && addresses.all { LocalHosts.isLocalAddress(it.address) }
    }
}
