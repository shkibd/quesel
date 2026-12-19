package org.quesel.core.net

import org.junit.Assert.assertEquals
import org.junit.Test

class ReasoningModelsTest {
    @Test
    fun publishedReasoningNamesMatch() {
        for (m in listOf("o1", "o1-mini", "o1-preview", "o1-pro", "o3", "o3-mini", "o3-pro", "o4-mini",
            "gpt-5", "gpt-5-mini", "gpt-5-nano", "gpt-5-pro", "gpt-5-chat-latest", "gpt-5.1", "gpt-5.2-pro",
            "gpt-5.1-codex", "GPT-5", " o3 ")) {
            assertEquals(m, true, ReasoningModels.matches(m))
        }
    }

    @Test
    fun datedSnapshotsMatch() {
        for (m in listOf("o1-2024-12-17", "o3-mini-2025-01-31", "o4-mini-2025-04-16", "gpt-5-2025-08-07", "gpt-5-mini-2025-08-07")) {
            assertEquals(m, true, ReasoningModels.matches(m))
        }
    }

    @Test
    fun providerPrefixesAreIgnored() {
        assertEquals(true, ReasoningModels.matches("openai/o1"))
        assertEquals(true, ReasoningModels.matches("openrouter/openai/gpt-5"))
        assertEquals(false, ReasoningModels.matches("openrouter/google/gemini-2.5-pro"))
    }

    @Test
    fun chatModelsAndLookalikesDoNotMatch() {
        for (m in listOf("gpt-4o", "gpt-4o-mini", "gpt-4.1", "gpt-4-turbo", "o200k", "llama-3.1-70b", "claude-3-5-sonnet",
            "gpt-oss-120b", "o1-local", "o1custom", "o3x", "o4-mini-custom", "gpt-5-custom", "gpt-5.1-custom",
            "openrouter/openai/o1-custom", "o3-mini-2025-1-31", "")) {
            assertEquals(m, false, ReasoningModels.matches(m))
        }
    }
}
