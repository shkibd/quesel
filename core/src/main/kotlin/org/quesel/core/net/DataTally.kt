package org.quesel.core.net

/**
 * What the app used since [start], from the system's count for the whole app. That count also grows
 * by itself: a connection that is kept open for reuse, or closed, exchanges a few bytes long after
 * its answer. So it is only taken over once the app asked for something since the last look; the
 * few bytes are then in it, as they belong to what was asked for.
 */
class DataTally(private val start: Traffic) {
    data class Traffic(val sent: Long, val received: Long)

    private var used = Traffic(0, 0)
    private var requests: Traffic? = null
    private var pageWasOpen = false

    /** The system's count is [now]; [own] is what the app's own requests moved so far, [page]: a web page is open. */
    @Synchronized
    fun look(now: Traffic, own: Traffic, page: Boolean): Traffic {
        if (page || pageWasOpen || own != (requests ?: own)) {
            used = Traffic((now.sent - start.sent).coerceAtLeast(used.sent), (now.received - start.received).coerceAtLeast(used.received))
        }
        requests = own
        pageWasOpen = page
        return used
    }
}
