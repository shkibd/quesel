package org.quesel.core.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ProviderIconTest {
    @Test
    fun choicesSurviveBeingStored() {
        val choices = mapOf(
            "text/google" to ProviderIcon.Letter,
            "chat/ai:a1b2" to ProviderIcon.Drawing(IconDrawing.OLLAMA),
            "image/custom" to ProviderIcon.Picture("0f3a"),
        )
        assertEquals(choices, ProviderIcon.parse(ProviderIcon.store(choices)))
        assertEquals(emptyMap<String, ProviderIcon>(), ProviderIcon.parse(""))
    }

    @Test
    fun whatIsNotUnderstoodIsLeftOut() {
        val stored = "text/bing=icon:no_such\nnonsense\n=letter\nimage/bing=picture:../../shared_prefs\ntext/qwant=letter"
        assertEquals(mapOf("text/qwant" to ProviderIcon.Letter), ProviderIcon.parse(stored))
    }

    @Test
    fun aKeyThatWouldBreakTheFormatIsNotStored() {
        assertEquals("", ProviderIcon.store(mapOf("a=b" to ProviderIcon.Letter, "a\nb" to ProviderIcon.Letter)))
    }

    @Test
    fun everyDrawingHasItsOwnId() {
        assertEquals(IconDrawing.entries.size, IconDrawing.entries.map { it.id }.toSet().size)
        for (d in IconDrawing.entries) assertEquals(d, IconDrawing.of(d.id))
    }

    @Test
    fun anEndpointGetsTheLogoItIsNamedAfter() {
        assertEquals(IconDrawing.OPENAI, IconDrawing.named("My GPT-6"))
        assertEquals(IconDrawing.OLLAMA, IconDrawing.named("Ollama at home"))
        assertEquals(IconDrawing.CLAUDE, IconDrawing.named("Claude on OpenRouter"))
        assertEquals(IconDrawing.OPENROUTER, IconDrawing.named("OpenRouter: Claude"))
        assertNull(IconDrawing.named("AMR"))
    }
}
