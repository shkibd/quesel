package org.quesel.core.ui

/**
 * The drawings the app has for a provider: logos first, then plain symbols. A logo has the name it
 * stands for as its [label], and [names] are what an endpoint of that service is likely called.
 */
enum class IconDrawing(val id: String, val label: String? = null, private val names: List<String> = emptyList()) {
    GOOGLE("google", "Google"),
    GOOGLE_LENS("google_lens", "Google Lens"),
    GOOGLE_TRANSLATE("google_translate", "Google Translate"),
    GOOGLE_CLOUD("google_cloud", "Google Cloud"),
    GEMINI("gemini", "Gemini", listOf("gemini", "gemma")),
    BING("bing", "Bing"),
    MICROSOFT("microsoft", "Microsoft", listOf("azure", "microsoft")),
    DUCKDUCKGO("duckduckgo", "DuckDuckGo"),
    BRAVE("brave", "Brave"),
    STARTPAGE("startpage", "Startpage"),
    ECOSIA("ecosia", "Ecosia"),
    QWANT("qwant", "Qwant"),
    SEARXNG("searxng", "SearXNG"),
    DEEPL("deepl", "DeepL"),
    LIBRETRANSLATE("libretranslate", "LibreTranslate"),
    SHAZAM("shazam", "Shazam"),
    OPENAI("openai", "OpenAI", listOf("openai", "chatgpt", "gpt")),
    CLAUDE("claude", "Claude", listOf("claude", "anthropic")),
    MISTRAL("mistral", "Mistral", listOf("mistral")),
    OLLAMA("ollama", "Ollama", listOf("ollama")),
    DEEPSEEK("deepseek", "DeepSeek", listOf("deepseek")),
    QWEN("qwen", "Qwen", listOf("qwen")),
    PERPLEXITY("perplexity", "Perplexity", listOf("perplexity")),
    OPENROUTER("openrouter", "OpenRouter", listOf("openrouter")),
    HUGGINGFACE("huggingface", "Hugging Face", listOf("huggingface", "hugging face")),
    SEARCH("search"),
    IMAGE_SEARCH("image_search"),
    WEB("web"),
    TRANSLATE("translate"),
    CHAT("chat"),
    AI("ai"),
    ROBOT("robot"),
    MUSIC("music"),
    DEVICE("device"),
    CLOUD("cloud"),
    STAR("star"),
    HEART("heart"),
    LIGHTBULB("lightbulb"),
    BOLT("bolt"),
    ROCKET("rocket"),
    SCHOOL("school"),
    SHOPPING("shopping"),
    PETS("pets");

    companion object {
        fun of(id: String): IconDrawing? = entries.firstOrNull { it.id == id }

        /** The logo of the service an endpoint is named after; the first name in it wins ("Claude on OpenRouter"). */
        fun named(name: String): IconDrawing? = entries
            .mapNotNull { d -> d.names.map { name.indexOf(it, ignoreCase = true) }.filter { it >= 0 }.minOrNull()?.let { d to it } }
            .minByOrNull { it.second }?.first
    }
}

/** What stands beside a provider's name. */
sealed class ProviderIcon {
    /** The first letter of the name. */
    data object Letter : ProviderIcon()
    data class Drawing(val drawing: IconDrawing) : ProviderIcon()
    /** A picture the user picked, by the name of the app's own copy. */
    data class Picture(val file: String) : ProviderIcon()

    private val wire get() = when (this) {
        Letter -> LETTER
        is Drawing -> DRAWING + drawing.id
        is Picture -> PICTURE + file
    }

    companion object {
        private const val LETTER = "letter"
        private const val DRAWING = "icon:"
        private const val PICTURE = "picture:"
        /** Nothing that could lead out of the folder of the pictures. */
        private val FILE = Regex("[a-z0-9]{1,40}")

        private fun of(wire: String): ProviderIcon? = when {
            wire == LETTER -> Letter
            wire.startsWith(DRAWING) -> IconDrawing.of(wire.removePrefix(DRAWING))?.let(::Drawing)
            wire.startsWith(PICTURE) -> wire.removePrefix(PICTURE).takeIf(FILE::matches)?.let(::Picture)
            else -> null
        }

        /** The user's choices by provider, from the one setting they are stored in; what is not understood is left out. */
        fun parse(stored: String): Map<String, ProviderIcon> = stored.lineSequence().mapNotNull { line ->
            val key = line.substringBefore('=', "")
            if (key.isEmpty()) null else of(line.substringAfter('='))?.let { key to it }
        }.toMap()

        fun store(choices: Map<String, ProviderIcon>): String =
            choices.filterKeys { '=' !in it && '\n' !in it }.entries.joinToString("\n") { (key, icon) -> "$key=${icon.wire}" }
    }
}
