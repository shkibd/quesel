package org.quesel.core.net

/**
 * OpenAI reasoning models take `max_completion_tokens` and reject a fixed temperature. Only the
 * published names count (with an optional dated snapshot suffix such as `-2025-01-31`, and the
 * `gpt-5.x` releases); a self-hosted model that merely starts with "o1" or "gpt-5" is not one.
 * OpenRouter-style prefixes ("openai/o1") are ignored.
 */
object ReasoningModels {
    private val NAME = Regex(
        """(o1(-mini|-preview|-pro)?|o3(-mini|-pro)?|o4-mini|gpt-5(\.\d+)?(-mini|-nano|-pro|-codex)?|gpt-5-chat-latest)""" +
            """(-\d{4}-\d{2}-\d{2})?""",
    )

    fun matches(model: String): Boolean = NAME.matches(model.trim().lowercase().substringAfterLast('/'))
}
