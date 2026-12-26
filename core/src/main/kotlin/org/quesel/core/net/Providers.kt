package org.quesel.core.net

/**
 * Provider ids are persisted settings values and cache-key parts, so each [id] is the string on
 * disk and no enum is named after its label. An unknown id parses to null and the caller uses
 * its own safe default, named where the setting is read.
 */

/**
 * A web search engine; [id] is the `text_engine` setting. SearXNG and Custom are what older
 * versions called the one server and the one site of the user; as services the user added
 * ([OwnSearch]) they keep these ids.
 */
enum class TextEngine(val id: String, val label: String) {
    DUCKDUCKGO("duckduckgo", "DuckDuckGo"),
    GOOGLE("google", "Google"),
    BING("bing", "Bing"),
    STARTPAGE("startpage", "Startpage"),
    BRAVE("brave", "Brave"),
    ECOSIA("ecosia", "Ecosia"),
    QWANT("qwant", "Qwant"),
    SEARXNG("searxng", "SearXNG"),
    CUSTOM("custom", "Custom"),
    ;

    companion object {
        fun of(id: String?): TextEngine? = entries.firstOrNull { it.id == id }
    }
}

/**
 * A reverse image search provider; [id] is the `image_engine` setting and an `image_order` entry.
 * [queryParam] is the provider's own query parameter for words added to the image, or null when
 * it has none.
 */
enum class ImageProvider(val id: String, val label: String) {
    GOOGLE("google", "Google Lens"),
    BING("bing", "Bing"),
    YANDEX("yandex", "Yandex"),
    TINEYE("tineye", "TinEye"),
    CUSTOM("custom", "Custom"),
    ;

    val queryParam: String? get() = when (this) {
        GOOGLE, BING -> "q"
        YANDEX -> "text"
        TINEYE, CUSTOM -> null
    }

    companion object {
        fun of(id: String?): ImageProvider? = entries.firstOrNull { it.id == id }
    }
}

/** A translation service; [id] is the `translate_engine` and `translate_fallback` setting. */
enum class Translator(val id: String, val label: String) {
    LOCAL("local", "On device"),
    DEEPL("deepl", "DeepL"),
    GOOGLE("google", "Google Cloud"),
    MICROSOFT("microsoft", "Microsoft"),
    LIBRETRANSLATE("libretranslate", "LibreTranslate"),
    AI("ai", "AI assistant"),
    ;

    companion object {
        fun of(id: String?): Translator? = entries.firstOrNull { it.id == id }
    }
}
