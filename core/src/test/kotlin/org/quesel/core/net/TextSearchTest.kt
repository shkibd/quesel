package org.quesel.core.net

import org.junit.Assert.assertEquals
import org.junit.Test

class TextSearchTest {
    @Test
    fun searxngWithoutABaseFallsBackToDuckDuckGo() {
        val page = TextSearch.resolve("searxng", "", "", "a b&c")
        assertEquals(TextEngine.DUCKDUCKGO, page.provider)
        assertEquals("https://duckduckgo.com/?q=a+b%26c", page.url)
    }

    @Test
    fun aConfiguredSearxngIsTheProviderThatAnswers() {
        val page = TextSearch.resolve("searxng", "https://search.example", "", "q")
        assertEquals(TextEngine.SEARXNG, page.provider)
        assertEquals("https://search.example/search?q=q", page.url)
    }

    @Test
    fun aCustomTemplateWithoutAPlaceholderFallsBackToDuckDuckGo() {
        val page = TextSearch.resolve("custom", "", "https://example/search", "q")
        assertEquals(TextEngine.DUCKDUCKGO, page.provider)
        assertEquals("https://duckduckgo.com/?q=q", page.url)
    }

    @Test
    fun aCustomTemplateWithAPlaceholderIsTheProviderThatAnswers() {
        val page = TextSearch.resolve("custom", "", "https://example/find/%s", "q")
        assertEquals(TextEngine.CUSTOM, page.provider)
        assertEquals("https://example/find/q", page.url)
    }

    @Test
    fun anUnknownEngineSearchesWithDuckDuckGo() {
        val page = TextSearch.resolve("removed", "", "", "q")
        assertEquals(TextEngine.DUCKDUCKGO, page.provider)
        assertEquals("https://duckduckgo.com/?q=q", page.url)
    }

    @Test
    fun aBuiltInEngineKeepsItsTemplate() {
        val page = TextSearch.resolve("bing", "", "", "q")
        assertEquals(TextEngine.BING, page.provider)
        assertEquals("https://www.bing.com/search?q=q", page.url)
    }

    @Test
    fun everyPlaceholderIsReplaced() {
        val page = TextSearch.resolve("custom", "", "https://example/%s?q=%s", "a b")
        assertEquals("https://example/a+b?q=a+b", page.url)
    }
}
