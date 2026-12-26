package org.quesel.core.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TextSearchTest {
    private val searx = OwnSearch("searxng", OwnSearchKind.SEARXNG, "SearXNG", "https://search.example/")
    private val site = OwnSearch("own_1", OwnSearchKind.WEBSITE, "Example", "https://example.org/find/%s")
    private val upload = OwnSearch("custom", OwnSearchKind.UPLOAD, "Pictures", "https://pictures.example/up")
    private val own = listOf(searx, site, upload)

    private fun page(engine: String?, query: String = "q") = TextSearch.resolve(engine, own, query) as TextSearchPage.Page

    @Test
    fun anAddedServiceThatIsGoneIsNotSetUp() {
        for (id in listOf("searxng", "custom", "own_2"))
            assertEquals(TextSearchPage.NotConfigured(id), TextSearch.resolve(id, emptyList(), "a b&c"))
    }

    @Test
    fun aPictureServiceIsNoWebSearch() {
        assertEquals(TextSearchPage.NotConfigured("custom"), TextSearch.resolve("custom", own, "q"))
    }

    @Test
    fun addedServicesAnswerThemselves() {
        assertEquals(TextSearchPage.Page("searxng", "https://search.example/search?q=a+b%26c", searx), page("searxng", "a b&c"))
        assertEquals(TextSearchPage.Page("own_1", "https://example.org/find/a+b", site), page("own_1", "a b"))
    }

    @Test
    fun anUnknownOrMissingEngineSearchesWithDuckDuckGo() {
        for (engine in listOf("removed", "", null)) assertEquals(TextSearchPage.Page("duckduckgo", "https://duckduckgo.com/?q=q"), page(engine))
    }

    @Test
    fun aBuiltInEngineKeepsItsTemplate() {
        assertEquals("https://www.bing.com/search?q=q", page("bing").url)
        assertNull(page("bing").own)
    }
}
