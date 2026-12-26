package org.quesel.ui.lens

import org.quesel.App
import org.quesel.core.net.Feature
import org.quesel.net.Net
import org.quesel.ui.Web

/**
 * Loads the browser engine once an area is selected: most selections are searched, and the first
 * search after the app started would otherwise wait for it. It opens no page and sends nothing.
 */
internal object WebWarm {
    /** Once is enough for the process; main thread only. */
    private var done = false

    fun start() {
        if (done || !(Net.allowed(Feature.IMAGE) || Net.allowed(Feature.SEARCH))) return
        done = true
        App.io.execute { Web.warmCookies("https://www.google.com") }
    }
}
