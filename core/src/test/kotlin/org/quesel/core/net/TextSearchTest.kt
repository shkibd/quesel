package org.quesel.core.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TextSearchTest {
    @Test
    fun searxngWithoutABaseIsNotConfigured() {
        assertEquals(TextSearchPage.NotConfigured(TextEngine.SEARXNG), TextSearch.resolve("searxng", "", "", "a b&c"))
    }

    @Test
    fun aConfiguredSearxngIsTheProviderThatAnswers() {
        val page = TextSearch.resolve("searxng", "https://search.example", "", "q") as TextSearchPage.Page
        assertEquals(TextEngine.SEARXNG, page.provider)
        assertEquals("https://search.example/search?q=q", page.url)
    }

    @Test
    fun aCustomTemplateWithoutAPlaceholderIsNotConfigured() {
        assertEquals(TextSearchPage.NotConfigured(TextEngine.CUSTOM), TextSearch.resolve("custom", "", "https://example/search", "q"))
    }

    @Test
    fun aCustomTemplateWithAPlaceholderIsTheProviderThatAnswers() {
        val page = TextSearch.resolve("custom", "", "https://example/find/%s", "q") as TextSearchPage.Page
        assertEquals(TextEngine.CUSTOM, page.provider)
        assertEquals("https://example/find/q", page.url)
    }

    @Test
    fun anUnknownEngineSearchesWithDuckDuckGo() {
        val page = TextSearch.resolve("removed", "", "", "q") as TextSearchPage.Page
        assertEquals(TextEngine.DUCKDUCKGO, page.provider)
        assertEquals("https://duckduckgo.com/?q=q", page.url)
    }

    @Test
    fun aMissingEngineSearchesWithDuckDuckGo() {
        val page = TextSearch.resolve(null, "", "", "q") as TextSearchPage.Page
        assertEquals(TextEngine.DUCKDUCKGO, page.provider)
        assertEquals("https://duckduckgo.com/?q=q", page.url)
    }

    @Test
    fun aBuiltInEngineKeepsItsTemplate() {
        val page = TextSearch.resolve("bing", "", "", "q") as TextSearchPage.Page
        assertEquals(TextEngine.BING, page.provider)
        assertEquals("https://www.bing.com/search?q=q", page.url)
    }

    @Test
    fun everyPlaceholderIsReplaced() {
        val page = TextSearch.resolve("custom", "", "https://example/%s?q=%s", "a b") as TextSearchPage.Page
        assertEquals("https://example/a+b?q=a+b", page.url)
    }

    @Test
    fun notConfiguredIsNeverAPage() {
        assertTrue(TextSearch.resolve("searxng", "", "", "q") !is TextSearchPage.Page)
    }
}
