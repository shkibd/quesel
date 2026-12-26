package org.quesel.core.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PageResultsTest {
    private val thumb = "https://encrypted-tbn0.gstatic.com/images?q=tbn:abc"

    private fun item(kind: String = "image", url: String = "https://example.org/a", image: String = thumb, title: String = "A horse") =
        """{"kind":"$kind","url":"$url","image":"$image","w":600,"h":900,"site":"Example","title":"$title","extra":"","icon":"data:image/png;base64,iVBORw0="}"""

    private fun page(items: String = "", tabs: String = "", overview: String = "null", site: ResultSite = ResultSite.GOOGLE) =
        PageResults.parse("""{"ready":true,"page":true,"tabs":[$tabs],"items":[$items],"overview":$overview}""", site) ?: error("not read")

    @Test
    fun readsPicturesAndLinksInPageOrder() {
        val p = page(item() + "," + item(kind = "link", url = "http://example.org/b", title = "A page"))
        assertTrue(p.ready && p.isResults)
        assertEquals(listOf(
            PictureResult("https://example.org/a", "Example", "A horse", "", "data:image/png;base64,iVBORw0=", thumb, 600, 900),
            LinkResult("http://example.org/b", "Example", "A page", "", "data:image/png;base64,iVBORw0="),
        ), p.results)
    }

    @Test
    fun onlyWebAddressesAreKept() {
        for (url in listOf("javascript:alert(1)", "intent://x#Intent;end", "file:///sdcard/a", "content://a/b", ""))
            assertEquals(url, emptyList<PageResult>(), page(item(url = url)).results)
    }

    /** The page cannot make the app fetch a picture from anywhere but itself and Google's servers. */
    @Test
    fun picturesComeOnlyFromThePageOrGoogle() {
        for (image in listOf("https://tracker.example/p.png", "http://encrypted-tbn0.gstatic.com/a", "https://gstatic.com.evil.example/a",
            "https://evil.example/x.gstatic.com/a", "https://user@evil.example/.gstatic.com/", "data:image/svg+xml;base64,PHN2Zz4=", "data:text/html;base64,PGI+", ""))
            assertEquals(image, emptyList<PageResult>(), page(item(image = image)).results)
        assertEquals(1, page(item(image = "data:image/webp;base64,UklGRg==")).results.size)
    }

    @Test
    fun picturesWithoutAThumbnailYetAreCounted() {
        val p = page(item(image = "") + "," + item() + "," + item(image = "https://tracker.example/p.png", title = "B"))
        assertEquals(1, p.pending)
        assertEquals(1, p.results.size)
    }

    @Test
    fun readsAConversation() {
        val p = PageResults.parse("""{"ready":true,"page":true,"chat":true,"tabs":[],"items":[],"overview":null,"answers":[
            {"title":"Reply","text":"A **tower**","note":"","sources":[{"site":"Wiki","title":"Tower","url":"https://example.org/t","icon":""},
            {"site":"Bad","title":"Bad","url":"intent://x","icon":""}]},{"title":"","text":"","note":"","sources":[]}]}""", ResultSite.GOOGLE) ?: error("not read")
        assertTrue(p.isChat)
        assertEquals(listOf("A **tower**", ""), p.answers.map { it.text }) // a turn without its answer keeps its place
        assertEquals(listOf("https://example.org/t"), p.answers[0].sources.map { it.url })
        assertFalse(page().isChat)
    }

    @Test
    fun repeatedResultsAreShownOnce() = assertEquals(1, page(item() + "," + item()).results.size)

    @Test
    fun tabsLeadOnlyToGoogle() {
        val p = page(tabs = """{"label":"All","url":"","current":true},{"label":"Visual matches","url":"https://www.google.com/search?udm=44","current":false},
            {"label":"Bad","url":"https://google.com.evil.example/search?udm=44","current":false}""")
        assertEquals(listOf(PageTab("All", "", true), PageTab("Visual matches", "https://www.google.com/search?udm=44", false)), p.tabs)
    }

    @Test
    fun readsTheOverviewAndItsSources() {
        val o = page(overview = """{"title":"AI Overview","text":"It is a **tower**.","note":"May include mistakes.","sources":[
            {"site":"Wikipedia","title":"Tower","url":"https://www.google.com/goto?url=x","icon":""},{"site":"Bad","title":"","url":"https://a.example"}]}""").overview
        assertEquals("It is a **tower**.", o?.text)
        assertEquals(listOf(LinkResult("https://www.google.com/goto?url=x", "Wikipedia", "Tower", "", "")), o?.sources)
        assertNull(page(overview = """{"title":"AI Overview","text":" "}""").overview)
    }

    @Test
    fun otherPagesAndBrokenAnswersAreNotResults() {
        assertFalse(PageResults.parse("""{"ready":true,"page":false,"tabs":[],"items":[],"overview":null}""", ResultSite.GOOGLE)?.isResults ?: true)
        for (json in listOf("null", "", "[1]", "{\"ready\":")) assertNull(json, PageResults.parse(json, ResultSite.GOOGLE))
        assertEquals(emptyList<PageResult>(), PageResults.parse("""{"items":"x","tabs":3,"overview":[]}""", ResultSite.GOOGLE)?.results)
    }

    /** Every site has its own picture servers and result pages: another site's do not count. */
    @Test
    fun eachSiteHasItsOwnPicturesAndTabs() {
        val bing = "https://www.bing.com/th/id/OIP.abc?w=400"
        assertEquals(1, page(item(image = bing), site = ResultSite.BING).results.size)
        assertEquals(0, page(item(image = bing)).results.size)
        assertEquals(0, page(item(), site = ResultSite.BING).results.size)
        val tab = """{"label":"Pages","url":"https://www.bing.com/images/search?q=imgurl:x&vsa=2","current":false}"""
        assertEquals(1, page(tabs = tab, site = ResultSite.BING).tabs.size)
        assertEquals(0, page(tabs = tab, site = ResultSite.YANDEX).tabs.size)
    }

    private fun following(next: String, site: ResultSite) =
        PageResults.parse("""{"ready":true,"page":true,"tabs":[],"items":[],"overview":null,"next":"$next"}""", site)?.next

    @Test
    fun theNextPageIsOneOfTheSameSite() {
        val next = "https://www.google.com/search?q=boat&start=10"
        assertEquals(next, following(next, ResultSite.GOOGLE))
        assertEquals("", following(next, ResultSite.BRAVE))
        assertEquals("", following("https://www.google.com/url?q=https://example.org", ResultSite.GOOGLE))
        assertEquals("", following("", ResultSite.GOOGLE))
    }

    @Test
    fun aFurtherPageIsAddedAtTheEnd() {
        val first = page(item() + "," + item(title = "B"), tabs = """{"label":"All","url":"","current":true}""",
            overview = """{"title":"","text":"Boats","note":"","sources":[]}""").copy(next = "https://www.google.com/search?start=10")
        val both = first + page(item(title = "B") + "," + item(title = "C"))
        assertEquals(listOf("A horse", "B", "C"), both.results.map { it.title })
        assertEquals(first.tabs, both.tabs)
        assertEquals(first.overview, both.overview)
        assertEquals("", both.next) // the last page names no further one
    }

    @Test
    fun aSiteCanSayThatItFoundNothing() {
        assertFalse(page().nothing)
        assertTrue(PageResults.parse("""{"ready":true,"page":true,"tabs":[],"items":[],"nothing":true}""", ResultSite.TINEYE)?.nothing ?: false)
    }

    @Test
    fun aSiteTestingTheBrowserIsNoResultPage() {
        val p = PageResults.parse("""{"ready":true,"page":false,"checking":true,"tabs":[],"items":[]}""", ResultSite.STARTPAGE) ?: error("not read")
        assertTrue(p.checking && !p.isResults)
        assertFalse(page().checking)
    }
}
