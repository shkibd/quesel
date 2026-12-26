package org.quesel.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.quesel.Prefs
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WebIsProviderTest {
    @Before
    fun setUp() {
        RuntimeEnvironment.getApplication()
        Prefs.sp.edit().clear().commit()
    }

    private fun provider(url: String): Boolean = Web.isProvider(url)

    @Test
    fun defaultModeKeepsProviderDomainsAndUserContentAsBefore() {
        Prefs.put("strict_web_hosts", false)
        for (url in listOf(
            "https://colab.research.google.com/drive/1",
            "https://research.google.com/",
            "https://photos.google.com/",
            "https://keep.google.com/",
            "https://support.google.com/",
            "https://techcommunity.microsoft.com/",
            "https://a.b.microsoft.com/",
            "https://docs.yandex.ru/",
        )) assertTrue("expected default mode keeps $url", provider(url))
        assertFalse(provider("https://example.com/"))
    }

    @Test
    fun strictModeKeepsOnlyExplicitSearchAndResultHosts() {
        Prefs.put("strict_web_hosts", true)
        for (url in listOf(
            "https://colab.research.google.com/drive/1",
            "https://research.google.com/",
            "https://photos.google.com/",
            "https://keep.google.com/",
            "https://support.google.com/",
            "https://techcommunity.microsoft.com/",
            "https://a.b.microsoft.com/",
            "https://docs.yandex.ru/",
            "https://google.com/search?q=x",
            "https://maps.google.com/",
            "https://example.com/",
        )) assertFalse("expected strict mode sends $url to the browser", provider(url))
    }

    @Test
    fun normalSearchHostsStayInBothModes() {
        val hosts = listOf(
            "https://www.google.com/search?q=x",
            "https://www.google.co.uk/search?q=x",
            "https://lens.google.com/search?p=x",
            "https://translate.google.com/?sl=auto&tl=en&text=x",
            "https://consent.google.com/m?continue=x",
            "https://www.bing.com/search?q=x",
            "https://yandex.com/images/search?rpt=imageview",
            "https://yandex.ru/search/?text=x",
            "https://duckduckgo.com/?q=x",
            "https://duck.ai/",
            "https://search.brave.com/search?q=x",
            "https://www.startpage.com/do/search?q=x",
            "https://www.ecosia.org/search?q=x",
            "https://www.qwant.com/?q=x",
            "https://tineye.com/search/abc",
        )
        for (strict in listOf(false, true)) {
            Prefs.put("strict_web_hosts", strict)
            for (url in hosts) assertTrue("expected $url in strict=$strict", provider(url))
        }
    }

    @Test
    fun aBareHostStillUsesTheProviderAllowlist() {
        for (strict in listOf(false, true)) {
            Prefs.put("strict_web_hosts", strict)
            assertTrue(provider("www.google.com"))
            assertTrue(provider("lens.google.com"))
            assertTrue(provider("www.bing.com"))
            assertEquals("colab.research.google.com", !strict, provider("colab.research.google.com"))
            assertFalse(provider("example.com"))
        }
    }

    @Test
    fun configuredSearchServersAreComparedByFullOriginInBothModes() {
        Prefs.put("searx_url", "https://search.example:8443")
        Prefs.put("text_custom_url", "https://custom.example/find?q=%s")
        Prefs.put("image_custom_url", "http://my_nas.lan:8080/image")
        Prefs.migrate()
        for (strict in listOf(false, true)) {
            Prefs.put("strict_web_hosts", strict)
            assertTrue(provider("https://search.example:8443/search?q=x"))
            assertTrue(provider("https://custom.example/find?q=x"))
            assertTrue(provider("http://my_nas.lan:8080/result"))
            assertFalse(provider("http://search.example:8443/search?q=x"))
            assertFalse(provider("https://search.example/search?q=x"))
            assertFalse(provider("https://search.example:4443/search?q=x"))
            assertFalse(provider("https://search.example:8443.evil.example/"))
            assertFalse(provider("https://my_nas.lan:8080/image"))
        }
    }
}
