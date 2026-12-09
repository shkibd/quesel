package org.quesel.core.ocr

/**
 * Combines the readings of several recognition models (one per script) over the same detected
 * boxes. Taking the most confident reading per box is wrong in practice: the Cyrillic model also
 * knows the plain Latin alphabet and reads Polish "małopolskie" as "matopolskie" with confidence
 * 1.0, and the Latin model reads Russian "об" as "06". So readings are scored by confidence plus
 * the script evidence:
 *  - a non-Latin model whose reading has no letter of its own script is only guessing Latin text:
 *    the Latin model's reading of that box is preferred;
 *  - a model that does not know a script returns mostly blanks for it, with high confidence (the
 *    Latin model reads "Наибольшая глубина" as two spaces at 0.99): readings are penalised for
 *    every letter fewer than the fullest reading of the same box;
 *  - readings written in the screen's dominant script get a bonus, so short ambiguous words
 *    follow the text around them.
 */
object ScriptMerge {
    fun scriptOf(c: Char): String? = when (Character.UnicodeScript.of(c.code)) {
        Character.UnicodeScript.LATIN -> "latin"
        Character.UnicodeScript.CYRILLIC -> "cyrillic"
        Character.UnicodeScript.GREEK -> "greek"
        Character.UnicodeScript.ARABIC -> "arabic"
        Character.UnicodeScript.DEVANAGARI -> "devanagari"
        Character.UnicodeScript.THAI -> "thai"
        Character.UnicodeScript.HANGUL -> "korean"
        Character.UnicodeScript.HAN, Character.UnicodeScript.HIRAGANA, Character.UnicodeScript.KATAKANA -> "cjk"
        else -> null
    }

    private val SCRIPTS = arrayOf("latin", "cyrillic", "greek", "arabic", "devanagari", "thai", "korean", "cjk")

    /** The script most letters of [text] belong to, or null when it has no letters; ties go to the first seen. */
    fun dominant(text: String): String? {
        val counts = IntArray(SCRIPTS.size); val order = IntArray(SCRIPTS.size); var seen = 0
        for (c in text) {
            if (!c.isLetter()) continue
            val i = scriptOf(c)?.let { SCRIPTS.indexOf(it) } ?: continue
            if (counts[i]++ == 0) order[seen++] = i
        }
        var best = 0
        for (k in 1 until seen) if (counts[order[k]] > counts[order[best]]) best = k
        return if (seen == 0) null else SCRIPTS[order[best]]
    }

    /**
     * [candidates]: model script id to that model's lines, all recognised from the same quads
     * (lines are matched by quad identity). Returns one line per quad, in the first list's order
     * followed by quads only other models kept.
     */
    fun merge(candidates: List<Pair<String, List<TextLine>>>): List<TextLine> {
        if (candidates.size == 1) return candidates[0].second
        val byQuad = LinkedHashMap<Quad, MutableList<Pair<String, TextLine>>>()
        for ((script, lines) in candidates) for (l in lines) byQuad.getOrPut(l.quad) { ArrayList() }.add(script to l)

        // Screen-wide script vote from each box's most confident reading, weighted by letters.
        val votes = HashMap<String, Double>()
        for (readings in byQuad.values) {
            val top = readings.maxByOrNull { it.second.confidence }?.second ?: readings.first().second
            for (c in top.text) if (c.isLetter()) scriptOf(c)?.let { votes[it] = (votes[it] ?: 0.0) + top.confidence }
        }
        val screen = votes.maxByOrNull { it.value }?.key
        val hasLatinModel = candidates.any { it.first == "latin" }

        return byQuad.values.map { readings ->
            val most = readings.maxOf { r -> r.second.text.count { it.isLetter() } }
            readings.maxByOrNull { (script, l) ->
                var s = l.confidence.toDouble()
                val own = dominant(l.text)
                if (script != "latin" && hasLatinModel && l.text.none { it.isLetter() && scriptOf(it) == script }) s -= 0.3
                if (own != null && own == screen) s += 0.25
                if (most > 0) s -= 0.6 * (1.0 - l.text.count { it.isLetter() }.toDouble() / most)
                s
            }?.second ?: readings.first().second
        }
    }
}
