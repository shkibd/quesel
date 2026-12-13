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

    /** Guards [generation] against a cookie write from an upload; see [Web.storeCookies]. */
    val siteDataLock = Any()
    /**
     * Counts site-data clears. An upload notes it when it reads the cookies and may store the
     * answer's cookies only if no clear started since: a late answer cannot bring them back.
     */
    @Volatile var generation = 0
        private set

    private fun finished() = (clearing?.count ?: 0L) == 0L

    /**
     * Cookies and site storage; with [view] also the HTTP cache (pages with the search in them).
     * Site storage includes [ChatSites]' "terms accepted here" flag: it goes with the chat site's
     * own record of the acceptance, so the user accepts on the site again either way. [done] runs
     * once on the main thread: true when Android reported the cookies removed, false when it has
     * not after [WAIT_MS] (requests stay refused until it does).
     */
    fun clearData(view: WebView? = null, done: ((Boolean) -> Unit)? = null) {
        synchronized(siteDataLock) { generation++ }
        view?.clearCache(true)
        val latch = java.util.concurrent.CountDownLatch(1)
        var reported = false
        val report = { ok: Boolean -> if (!reported) { reported = true; done?.invoke(ok) } }
        CookieManager.getInstance().removeAllCookies {
            latch.countDown()
            // Removal is asynchronous: a flush before it finishes could write the old cookies back.
            // After it, the flush is disk work, so it goes to the I/O pool.
            App.io.execute { runSafely { CookieManager.getInstance().flush() } }
            // On the main thread. A newer removal still running keeps the loads waiting for it.
            if (finished()) waiting.toList().also { waiting.clear() }.forEach { it() }
            report(true)
        }
        clearing = latch // after the call: if it threw, nothing waits for a removal that never started
        WebStorage.getInstance().deleteAllData()
        if (done != null) App.main.postDelayed({ report(false) }, WAIT_MS)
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
