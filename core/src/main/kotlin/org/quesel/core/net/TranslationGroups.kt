package org.quesel.core.net

/**
 * A mixed-language screen sent to one cloud translator: text already in the target language
 * is left as it is, and the rest is translated in at most two requests and put back at the
 * original indices.
 *
 * Short text is where the on-device language guess (CLD3) is least reliable: a short Polish
 * caption is regularly read as Czech or Slovak. Forcing such a guess on DeepL, Google or
 * Microsoft gives a worse translation than their own detection, which also sees the whole text
 * of every block. So only the screen's own language is sent as a fixed source; every other
 * foreign block goes in one request with an empty source and the provider detects each text.
 */
object TranslationGroups {
    /**
     * One request: [source] is the language sent to the provider (null asks it to detect the
     * language itself), [indices] are the blocks sent together, in the order of the screen.
     */
    data class Group(val source: String?, val indices: List<Int>)

    /**
     * The requests for [langs]: text in [target] is left out; text of the screen's [main]
     * language (and text without a language of its own, which goes with [main]) is one request
     * with [main] as its fixed source; every other foreign block is one request with a null
     * source so the provider detects it per text. With a null [main] the other blocks are the
     * only, null-source request. The two groups keep the order of their first block.
     */
    fun split(langs: List<String?>, main: String?, target: String): List<Group> {
        val sameAsPage = ArrayList<Int>()
        val foreign = ArrayList<Int>()
        for (index in langs.indices) {
            val source = langs[index] ?: main
            if (source == target) continue
            if (main != null && source == main) sameAsPage += index else foreign += index
        }
        // Without a page language there is nothing to force: one request, provider detection.
        if (main == null) return if (foreign.isEmpty()) emptyList() else listOf(Group(null, foreign))
        if (sameAsPage.isEmpty()) return if (foreign.isEmpty()) emptyList() else listOf(Group(null, foreign))
        if (foreign.isEmpty()) return listOf(Group(main, sameAsPage))
        return if (sameAsPage[0] < foreign[0]) listOf(Group(main, sameAsPage), Group(null, foreign))
        else listOf(Group(null, foreign), Group(main, sameAsPage))
    }

    /**
     * Translates [texts] one group at a time with [call] and writes every answer back at its
     * original index; [each] sees a block as soon as its group returns. A failed group is
     * rethrown: [out] is not returned, so the caller can start the next engine from [texts]
     * again; the blocks of the groups before it may already have been reported to [each].
     */
    fun translate(texts: List<String>, groups: List<Group>, each: ((Int, String) -> Unit)? = null,
                  call: (source: String?, texts: List<String>) -> List<String>): List<String> {
        val out = texts.toMutableList()
        for (group in groups) {
            val answer = call(group.source, group.indices.map { texts[it] })
            require(answer.size == group.indices.size) {
                "the translator answered ${answer.size} texts for ${group.indices.size}"
            }
            group.indices.forEachIndexed { position, index ->
                out[index] = answer[position]
                each?.invoke(index, answer[position])
            }
        }
        return out
    }
}
