package org.quesel.ui

import android.webkit.CookieManager
import android.webkit.WebStorage
import android.webkit.WebView
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.quesel.App
import org.quesel.BuildConfig
import org.quesel.R
import org.quesel.runSafely

/** Site data could not be confirmed removed after the retry; the page load is refused with a retry. */
class SiteDataNotClearedException(message: String) : IOException(message)

/**
 * Clearing the result pages' site data, and holding requests until it has finished: a request
 * made while Android is still removing cookies could carry the old ones. A dropped removal
 * callback is retried once after the timeout; if that also fails, the state reports the error to
 * waiting loads and settings instead of blocking the process forever.
 */
internal object WebClear {
    private enum class State { IDLE, CLEARING, RETRYING, FAILED }

    @Volatile private var state = State.IDLE
    /** The latch of the attempt in flight; requested pages wait on it (or refuse after timeout). */
    @Volatile private var clearing: CountDownLatch? = null
    private var token = 0

    private class Waiting(val go: () -> Unit, val fail: (Throwable) -> Unit)
    /** Page loads waiting for the removal; main thread only. */
    private val waiting = ArrayList<Waiting>()
    /** One-shot results for clearData callers; main thread only. */
    private val doneCallbacks = ArrayList<(Boolean) -> Unit>()

    private const val WAIT_MS = 2_000L

    /** Guards [generation] against a cookie write from an upload; see [Web.storeCookies]. */
    val siteDataLock = Any()
    /**
     * Counts site-data clears. An upload notes it when it reads the cookies and may store the
     * answer's cookies only if no clear started since: a late answer cannot bring them back.
     */
    @Volatile var generation = 0
        private set

    /**
     * Cookies and site storage; with [view] also the HTTP cache (pages with the search in them).
     * Site storage includes [ChatSites]' "terms accepted here" flag: it goes with the chat site's
     * own record of the acceptance, so the user accepts on the site again either way. [done] runs
     * once on the main thread: true when Android reported the cookies removed (the first attempt
     * or its retry), false when both attempts stayed unanswered. Requests remain refused while
     * either attempt is in flight; after a failure the next page load retries the clear.
     */
    fun clearData(view: WebView? = null, done: ((Boolean) -> Unit)? = null) {
        synchronized(siteDataLock) { generation++ }
        view?.clearCache(true)
        if (done != null) doneCallbacks += done
        token++
        startAttempt(token, retry = false)
        WebStorage.getInstance().deleteAllData()
    }

    private fun startAttempt(myToken: Int, retry: Boolean) {
        if (myToken != token) return
        val latch = CountDownLatch(1)
        val before = clearing
        clearing = latch
        state = if (retry) State.RETRYING else State.CLEARING
        before?.countDown() // who waits for the attempt before goes on waiting for this one
        val issued = runSafely { CookieManager.getInstance().removeAllCookies { onRemoved(myToken, latch) } }
        if (issued.isFailure) {
            fail(myToken, issued.exceptionOrNull() ?: IllegalStateException())
            return
        }
        if (myToken == token && state != State.IDLE && state != State.FAILED) {
            App.main.postDelayed({
                if (myToken != token || state == State.IDLE || state == State.FAILED) return@postDelayed
                if (!retry) startAttempt(myToken, retry = true)
                else fail(myToken, SiteDataNotClearedException(App.instance.getString(R.string.net_clear_failed)))
            }, WAIT_MS)
        }
    }

    private fun onRemoved(myToken: Int, latch: CountDownLatch) {
        if (myToken != token || state == State.IDLE || state == State.FAILED) return
        state = State.IDLE
        latch.countDown()
        // A late callback from a timed-out attempt can arrive while the retry is waiting.
        clearing?.countDown()
        // Removal is asynchronous: a flush before it finishes could write the old cookies back.
        // After it, the flush is disk work, so it goes to the I/O pool.
        App.io.execute { runSafely { CookieManager.getInstance().flush() } }
        App.ui {
            if (myToken != token) return@ui
            waiting.toList().also { waiting.clear() }.forEach { it.go() }
            doneCallbacks.toList().also { doneCallbacks.clear() }.forEach { it(true) }
        }
    }

    private fun fail(myToken: Int, error: Throwable) {
        if (myToken != token) return
        state = State.FAILED
        clearing?.countDown()
        App.ui {
            if (myToken != token || state != State.FAILED) return@ui
            waiting.toList().also { waiting.clear() }.forEach { it.fail(error) }
            doneCallbacks.toList().also { doneCallbacks.clear() }.forEach { it(false) }
        }
    }

    /**
     * Runs [go] once the removal has finished (at once when none is running), or [timedOut] when
     * it failed after the retry; exactly one of them runs. A load after a failed clear starts the
     * clear again, so its retry works. Main thread only.
     */
    fun whenCleared(go: () -> Unit, timedOut: () -> Unit) {
        if (state == State.IDLE) { go(); return }
        waiting += Waiting(go, { timedOut() })
        if (state == State.FAILED) {
            synchronized(siteDataLock) { generation++ }
            token++
            runSafely { WebStorage.getInstance().deleteAllData() }
            startAttempt(token, retry = false)
        }
    }

    /**
     * Waits (off the main thread only) until the last cookie removal has finished: false when it
     * failed or has not finished after [WAIT_MS], or the wait was interrupted. The request is
     * then refused, so old cookies are never sent. The removal's callback normally comes within
     * milliseconds.
     */
    fun await(): Boolean {
        val main = android.os.Looper.myLooper() == android.os.Looper.getMainLooper()
        val end = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(WAIT_MS)
        while (state != State.IDLE && state != State.FAILED) {
            val l = clearing
            if (l == null || main || !runSafely { l.await(end - System.nanoTime(), TimeUnit.NANOSECONDS) }.getOrDefault(false)) {
                if (BuildConfig.DEBUG) android.util.Log.w("Quesel", "cookie removal did not report back")
                return false
            }
        }
        return state == State.IDLE
    }
}
