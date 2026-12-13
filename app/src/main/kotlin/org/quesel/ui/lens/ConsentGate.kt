package org.quesel.ui.lens

import androidx.core.net.toUri
import org.quesel.core.net.ConsentTicket

/**
 * The one retry a provider's consent page earns. The ticket names the provider and the selection
 * the failed upload was made for; another search, page or selection drops it, so an old consent
 * page cannot upload that selection again after the user moved on.
 */
internal class ConsentGate {
    private val ticket = ConsentTicket()
    private var provider = ""
    private var retry: (() -> Unit)? = null

    fun clear() {
        ticket.clear()
        retry = null
    }

    /** The provider whose page the panel currently shows; a retry only matches this one. */
    fun provider(id: String) { provider = id }

    fun issue(provider: String, selection: Any?, retry: () -> Unit) {
        this.provider = provider
        ticket.issue(provider, selection)
        this.retry = retry
    }

    /**
     * The retry to run for the page the renderer started at [url], or null. Only the first page
     * after the consent page can take it, and only while it is still this provider's and
     * selection's.
     */
    fun pageStarted(url: String?, selection: Any?): (() -> Unit)? {
        val next = retry ?: return null
        val host = url?.toUri()?.host ?: return null
        if (host.startsWith("consent.")) return null
        retry = null
        return if (ticket.consume(provider, selection)) next else null
    }
}
