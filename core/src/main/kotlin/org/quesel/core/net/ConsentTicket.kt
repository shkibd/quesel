package org.quesel.core.net

/**
 * The one retry an image provider's consent page earns. A ticket is issued for the provider and
 * the selection the failed upload was made for; [consume] hands it out once and only while both
 * still match, so a consent page that moves on after the user picked another provider or changed
 * the selection cannot upload the old image again.
 */
class ConsentTicket {
    private var provider: String? = null
    private var selection: Any? = null

    /** Binds the next retry to [provider] and [selection]; replaces an older ticket. */
    fun issue(provider: String, selection: Any?) {
        this.provider = provider
        this.selection = selection
    }

    /** Drops the ticket: another search, page or selection replaced it. */
    fun clear() {
        provider = null
        selection = null
    }

    /**
     * Takes the ticket when it is still [provider]'s and [selection]'s. A mismatch consumes it
     * too: the retry it stood for is over, whatever started next.
     */
    fun consume(provider: String, selection: Any?): Boolean {
        val issued = this.provider ?: return false
        val same = issued == provider && this.selection == selection
        clear()
        return same
    }
}
