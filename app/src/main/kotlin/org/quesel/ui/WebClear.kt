package org.quesel.ui

import android.webkit.CookieManager
import android.webkit.WebStorage
import android.webkit.WebView
import org.quesel.App
import org.quesel.runSafely

/**
 * Clearing the result pages' site data, and holding requests until it has finished: a request
 * made while Android is still removing cookies could carry the old ones.
 */
internal object WebClear {
    /** The cookie removal [clearData] started last; counted down when it has finished. */
    @Volatile private var clearing: java.util.concurrent.CountDownLatch? = null

    /** Page loads waiting for the removal; main thread only. */
    private val waiting = ArrayList<() -> Unit>()

    private const val WAIT_MS = 2_000L

    private fun finished() = (clearing?.count ?: 0L) == 0L

    /**
     * Cookies and site storage; with [view] also the HTTP cache (pages with the search in them).
     * Site storage includes [ChatSites]' "terms accepted here" flag: it goes with the chat site's
     * own record of the acceptance, so the user accepts on the site again either way.
     */
    fun clearData(view: WebView? = null) {
        view?.clearCache(true)
        // Removal is asynchronous: flushing before it finishes could write the old cookies back.
        val done = java.util.concurrent.CountDownLatch(1)
        CookieManager.getInstance().removeAllCookies {
            CookieManager.getInstance().flush(); done.countDown()
            // On the main thread. A newer removal still running keeps the loads waiting for it.
            if (finished()) waiting.toList().also { waiting.clear() }.forEach { it() }
        }
        clearing = done // after the call: if it threw, nothing waits for a removal that never started
        WebStorage.getInstance().deleteAllData()
    }

    /**
     * Runs [go] once the removal has finished (at once when none is running), or [timedOut] if it
     * has not reported back after [WAIT_MS]; exactly one of them runs. Main thread only.
     */
    fun whenCleared(go: () -> Unit, timedOut: () -> Unit) {
        if (finished()) { go(); return }
        var pending = true
        val run: () -> Unit = { if (pending) { pending = false; go() } }
        waiting += run
        App.main.postDelayed({ if (pending) { pending = false; waiting.remove(run); timedOut() } }, WAIT_MS)
    }

    /**
     * Waits (off the main thread only) until the last cookie removal has finished: false when it
     * has not after [WAIT_MS], or the wait was interrupted. The request is then refused, so old
     * cookies are never sent. The removal's callback normally comes within milliseconds.
     */
    fun await(): Boolean {
        val l = clearing ?: return true
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) return l.count == 0L
        val ok = runSafely { l.await(WAIT_MS, java.util.concurrent.TimeUnit.MILLISECONDS) }.getOrDefault(false)
        if (!ok && org.quesel.BuildConfig.DEBUG) android.util.Log.w("Quesel", "cookie removal did not report back")
        return ok
    }
}
