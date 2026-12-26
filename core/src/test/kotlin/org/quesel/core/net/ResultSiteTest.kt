package org.quesel.core.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ResultSiteTest {
    @Test
    fun findsTheSiteOfAResultPage() {
        val pages = mapOf(
            "https://www.google.com/search?q=boat" to ResultSite.GOOGLE,
            "https://www.google.co.uk/search?udm=44&vsrid=x" to ResultSite.GOOGLE,
            "https://www.bing.com/search?q=boat" to ResultSite.BING,
            "https://www.bing.com/images/search?view=detailv2&iss=sbi" to ResultSite.BING,
            "https://yandex.com/images/search?rpt=imageview" to ResultSite.YANDEX,
            "https://yandex.com.tr/images/touch/search?cbir_id=1" to ResultSite.YANDEX,
            "https://tineye.com/search/0123abcdef?sort=score" to ResultSite.TINEYE,
            "https://duckduckgo.com/?q=boat" to ResultSite.DUCKDUCKGO,
            "https://search.brave.com/search?q=boat" to ResultSite.BRAVE,
            "https://www.startpage.com/sp/search" to ResultSite.STARTPAGE,
            "https://www.ecosia.org/search?q=boat" to ResultSite.ECOSIA,
            "https://www.qwant.com/?q=boat&t=web" to ResultSite.QWANT,
        )
        for ((url, site) in pages) assertEquals(url, site, ResultSite.of(url))
    }

    @Test
    fun otherPagesOfASiteAreNotResults() {
        for (url in listOf("https://www.google.com/maps", "https://consent.google.com/search?q=boat", "https://yandex.com/showcaptcha",
            "https://tineye.com/about", "https://search.brave.com/go/v1?x=1", "https://www.bing.com/ck/a?u=x", "about:blank", ""))
            assertNull(url, ResultSite.of(url))
    }

    @Test
    fun lookAlikesAndPlainHttpAreNotResults() {
        for (url in listOf("http://www.google.com/search?q=boat", "https://google.com.evil.example/search?q=boat", "https://evilbing.com/search?q=boat",
            "https://www.bing.com@evil.example/search", "https://evil.example/www.bing.com/search", "https://search.brave.com.evil.example/search"))
            assertNull(url, ResultSite.of(url))
    }

    @Test
    fun picturesComeOnlyFromTheSitesOwnServers() {
        val own = mapOf(
            ResultSite.GOOGLE to "https://encrypted-tbn0.gstatic.com/images?q=tbn:x",
            ResultSite.BING to "https://tse1.mm.bing.net/th/id/OIP.x",
            ResultSite.YANDEX to "https://avatars.mds.yandex.net/i?id=x&n=13",
            ResultSite.TINEYE to "https://img.tineye.com/result/x?size=300",
            ResultSite.DUCKDUCKGO to "https://external-content.duckduckgo.com/ip3/example.org.ico",
            ResultSite.BRAVE to "https://imgs.search.brave.com/x",
            ResultSite.QWANT to "https://s1.qwant.com/fav/x.png",
        )
        for ((site, url) in own) for (other in ResultSite.entries) assertEquals("$other $url", other == site, other.isPicture(url))
        for (url in listOf("https://img.tineye.com.evil.example/x", "https://evil.example/img.tineye.com/x", "http://img.tineye.com/x"))
            assertFalse(url, ResultSite.TINEYE.isPicture(url))
        assertTrue(ResultSite.entries.none { it.isPicture("https://tracker.example/p.png") })
    }

    @Test
    fun knowsTheSitesOwnRedirects() {
        assertTrue(ResultSite.BRAVE.isRedirect("https://search.brave.com/go/v1#Ae3BpdpuQ1"))
        assertTrue(ResultSite.GOOGLE.isRedirect("https://www.google.com/goto?url=x"))
        for (url in listOf("https://search.brave.com/search?q=boat", "https://example.org/go/v1", "https://search.brave.com.evil.example/go/v1", "javascript:alert(1)"))
            assertFalse(url, ResultSite.BRAVE.isRedirect(url))
        assertFalse(ResultSite.BING.isRedirect("https://search.brave.com/go/v1#x"))
    }
}
