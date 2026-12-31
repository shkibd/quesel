package org.quesel.core.mt

import java.util.Locale

/**
 * Language choices implied by a catalogue of translation packs. The Firefox Translations
 * (Bergamot) packs translate to and from English, so the union of their source and target
 * codes is the set of languages the offline engine can handle for a fixed source or target.
 * Cloud engines publish no machine-readable list here; callers fall back to the platform's
 * language list for those.
 */
object MtLanguages {
    /** The source and target codes of one pack; either side may be null ("any"). */
    data class Pack(val src: String?, val tgt: String?)

    /** Every target a fixed source can be translated into (English is always possible). */
    fun targets(packs: Iterable<Pack>): List<String> =
        (packs.mapNotNull { it.tgt } + "en").filter { it.isNotBlank() }.distinct().sorted()

    /**
     * Every fixed source that can be translated from; English is always possible. The
     * auto-detect choice is `null` ("Auto") and is added by callers, not returned here.
     */
    fun sources(packs: Iterable<Pack>): List<String> =
        (packs.mapNotNull { it.src } + "en").filter { it.isNotBlank() && it != "*" }.distinct().sorted()

    /**
     * The catalogue's code for a locale's [language], [script] and [country]: old ISO codes take
     * their current names, Bokmål and Nynorsk are the Norwegian packs' "no", and Chinese needs its
     * script, because Traditional text has its own model and must not go to the Simplified one.
     */
    fun code(language: String, script: String = "", country: String = ""): String {
        val l = when (language) { "iw" -> "he"; "in" -> "id"; "nb", "nn" -> "no"; else -> language }
        if (l != "zh") return l
        val hant = script == "Hant" || (script.isEmpty() && country in setOf("TW", "HK", "MO"))
        return if (hant) "zh-Hant" else "zh"
    }

    /** Opus-MT mul-en, the model for many languages, never learned the first three and gets hardly a word of the last two right. */
    fun multilingual(language: String?): Boolean = language !in setOf("ko", "sk", "tl", "fa", "ug")

    /** "Auto → EN" for automatic detection, "DE → EN" for a fixed source. */
    fun pairLabel(source: String?, target: String): String =
        "${source?.uppercase(Locale.ROOT) ?: "Auto"} → ${target.uppercase(Locale.ROOT)}"
}
