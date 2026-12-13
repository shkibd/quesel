package org.quesel.ui

import android.view.ViewGroup
import android.webkit.WebView
import org.quesel.Prefs
import org.quesel.runSafely

/**
 * Destroys a result page's WebView in the order its two owners (the overlay panel and the history
 * screen) both need: drop the feature and the blocklists, stop loading, detach it, drop the HTTP
 * cache unless cookies are kept, then destroy it. The session data goes last, as before.
 */
fun releaseWeb(view: WebView?) {
    if (view != null) {
        Web.release(view)
        view.stopLoading()
        (view.parent as? ViewGroup)?.removeView(view)
        if (!Prefs.webKeepCookies) view.clearCache(true)
        view.destroy()
    }
    if (Prefs.webKeepCookies) return
    // Best effort at teardown: a failed clear leaves only the WebView's own cache, never the frame.
    runSafely { WebClear.clearData() }
}
