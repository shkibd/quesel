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

    /** "Auto → EN" for automatic detection, "DE → EN" for a fixed source. */
    fun pairLabel(source: String?, target: String): String =
        "${source?.uppercase(Locale.ROOT) ?: "Auto"} → ${target.uppercase(Locale.ROOT)}"
}
