package org.quesel.ui

import android.os.Looper
import android.webkit.CookieManager
import android.webkit.ValueCallback
import android.webkit.WebView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.quesel.App
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import java.time.Duration
import java.util.concurrent.Callable
import java.util.concurrent.TimeUnit

/** A request held back while cookies are removed learns the outcome when it is known, also when the first attempt got lost. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], shadows = [WebClearTest.Cookies::class])
class WebClearTest {
    /** Leaves the removals unanswered until the test answers. */
    class Held : CookieManager() {
        val asked = ArrayList<ValueCallback<Boolean>?>()
        override fun removeAllCookies(callback: ValueCallback<Boolean>?) { asked += callback }
        override fun setAcceptCookie(accept: Boolean) = Unit
        override fun acceptCookie() = true
        override fun setAcceptThirdPartyCookies(webview: WebView?, accept: Boolean) = Unit
        override fun acceptThirdPartyCookies(webview: WebView?) = false
        override fun setCookie(url: String?, value: String?) = Unit
        override fun setCookie(url: String?, value: String?, callback: ValueCallback<Boolean>?) = Unit
        override fun getCookie(url: String?): String? = null
        override fun removeSessionCookies(callback: ValueCallback<Boolean>?) = Unit
        override fun hasCookies() = false
        override fun flush() = Unit
        @Deprecated("Deprecated in Java") override fun removeSessionCookie() = Unit
        @Deprecated("Deprecated in Java") override fun removeAllCookie() = Unit
        @Deprecated("Deprecated in Java") override fun removeExpiredCookie() = Unit
    }

    @Implements(CookieManager::class)
    class Cookies {
        companion object {
            var held = Held()
            @JvmStatic @Implementation fun getInstance(): CookieManager = held
        }
    }

    private val looper = shadowOf(Looper.getMainLooper())

    @Before fun setUp() { Cookies.held = Held() }

    /** A clear that is not answered, and a request waiting for it. */
    private fun waiting(told: (Boolean) -> Unit) = run {
        WebClear.clearData(done = told)
        val request = App.io.submit(Callable { val from = System.nanoTime(); WebClear.await() to System.nanoTime() - from })
        Thread.sleep(100) // it waits now
        looper.idleFor(Duration.ofSeconds(2))
        assertEquals(2, Cookies.held.asked.size)
        request
    }

    @Test fun theRetryLetsTheRequestGo() {
        val told = ArrayList<Boolean>()
        val request = waiting { told += it }
        Cookies.held.asked[1]?.onReceiveValue(true)
        val (cleared, took) = request.get(5, TimeUnit.SECONDS)
        looper.idle()
        assertTrue(cleared)
        assertTrue("waited $took ns", took < 1_500_000_000)
        assertEquals(listOf(true), told)
    }

    @Test fun aFailureRefusesTheRequestAtOnce() {
        val told = ArrayList<Boolean>()
        val request = waiting { told += it }
        looper.idleFor(Duration.ofSeconds(2))
        val (cleared, took) = request.get(5, TimeUnit.SECONDS)
        looper.idle()
        assertEquals(false, cleared)
        assertTrue("waited $took ns", took < 1_500_000_000)
        assertEquals(listOf(false), told)
    }
}
