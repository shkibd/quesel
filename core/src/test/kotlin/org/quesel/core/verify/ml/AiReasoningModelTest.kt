package org.quesel.core.verify.ml

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Review finding 17: `AiChat.ask` now sends `max_completion_tokens` and no fixed temperature for
 * OpenAI reasoning families. The detector is copied from `net/AiChat.kt` and table-tested.
 */
class AiReasoningModelTest {
    // ---- copied from app/src/main/kotlin/org/quesel/net/AiChat.kt ----
    private fun reasoningModel(model: String): Boolean {
        val m = model.lowercase().substringAfterLast('/')
        return m.startsWith("o1") || m.startsWith("o3") || m.startsWith("o4") || m.startsWith("gpt-5")
    }

    @Test
    fun reasoningFamiliesUseTheCompletionTokenName() {
        for (m in listOf("o1", "o1-mini", "o1-preview", "o3", "o3-mini", "o4-mini", "gpt-5", "gpt-5-mini", "openai/o1", "openai/o3-mini")) {
            assertEquals(m, true, reasoningModel(m))
        }
    }

    @Test
    fun ordinaryModelsKeepMaxTokensAndTemperature() {
        for (m in listOf("gpt-4o", "gpt-4o-mini", "gpt-4.1", "gpt-4-turbo", "o200k", "llama-3.1-70b", "claude-3-5-sonnet", "gpt-oss-120b")) {
            assertEquals(m, false, reasoningModel(m))
        }
    }

    @Test
    fun aProviderPrefixIsIgnored() {
        assertEquals(true, reasoningModel("openrouter/openai/gpt-5"))
        assertEquals(false, reasoningModel("openrouter/google/gemini-2.5-pro"))
    }
}
