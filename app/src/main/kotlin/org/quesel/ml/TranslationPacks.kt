package org.quesel.ml

import org.quesel.core.ml.PackKind
import org.quesel.core.mt.MtLanguages

/** Index only the catalogue. Downloads, deletions and the result of the native probe can change. */
internal class TranslationPacks(
    packs: List<Pack>,
    private val installed: (String) -> Boolean,
    private val bergamotAvailable: () -> Boolean,
) {
    // Preserve catalogue order within a source, including alternative engines for the same pair.
    private val bySource = packs.filter { it.kindType == PackKind.MT }.groupBy { it.src }
    private fun usable(p: Pack) = !p.bergamot || bergamotAvailable()

    private fun find(src: String?, tgt: String, local: Boolean): String? =
        bySource[src]?.firstOrNull { it.tgt == tgt && usable(it) && (!local || installed(it.id)) }?.id

    private fun local(src: String, tgt: String): String? =
        find(src, tgt, true) ?: if (src == "zh-Hant") find("zh", tgt, true) else null

    /** The model for many languages, where it knows [src]. */
    private fun many(src: String?, local: Boolean) = if (MtLanguages.multilingual(src)) find("*", "en", local) else null

    /** Prefer a direct pair. Only a missing first leg can use the multilingual English pack. */
    fun route(src: String?, tgt: String): List<String>? {
        if (src != null) local(src, tgt)?.let { return listOf(it) }
        if (src == "en") return null
        val toEnglish = if (src == null || tgt == "en") null else local(src, "en")
        val first = toEnglish ?: many(src, true) ?: return null
        if (tgt == "en") return listOf(first)
        return listOf(first, local("en", tgt) ?: return null)
    }

    fun sources(tgt: String): Set<String> {
        val result = HashSet<String>()
        for ((src, packs) in bySource) {
            if (src == null || src == "*" || src == tgt) continue
            if (packs.any { usable(it) && installed(it.id) } && route(src, tgt) != null) result.add(src)
        }
        return result
    }

    /** Offer the preferred direct pair, or the missing legs of a pivot through English. */
    fun suggest(src: String?, tgt: String): List<String> {
        find(src, tgt, false)?.let { return listOf(it) }
        val toEnglish = if (src == "en") null else find(src, "en", false) ?: many(src, false)
        val fromEnglish = if (tgt == "en") null else find("en", tgt, false)
        return listOfNotNull(toEnglish, fromEnglish).filterNot(installed)
    }

    /**
     * The other choice beside [suggest]: the model for many languages instead of the one for
     * [src], and the leg from English. Empty where there is no such choice.
     */
    fun suggestMany(src: String?, tgt: String): List<String> {
        if (src == null || src == "en") return emptyList()
        val many = many(src, false)?.takeIf { it !in suggest(src, tgt) } ?: return emptyList()
        val fromEnglish = if (tgt == "en") null else find("en", tgt, false) ?: return emptyList()
        return listOfNotNull(many, fromEnglish).filterNot(installed)
    }
}
