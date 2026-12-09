package org.quesel.core.ocr

/**
 * Combines the readings of several recognition models (one per script) over the same detected
 * boxes. Taking the most confident reading per box is wrong in practice: the Cyrillic model also
 * knows the plain Latin alphabet and reads Polish "małopolskie" as "matopolskie" with confidence
 * 1.0, and the Latin model reads Russian "об" as "06". So readings are scored by confidence plus
 * the script evidence:
 *  - a non-Latin model whose reading has no letter of its own script is only guessing Latin text:
 *    on a Latin screen with a Latin model it does not compete, and a box only it read is junk;
 *    on other screens the Latin model's reading of that box is preferred;
 *  - a model that does not know a script returns mostly blanks for it, with high confidence (the
 *    Latin model reads "Наибольшая глубина" as two spaces at 0.99): readings are penalised for
 *    every letter fewer than the fullest reading of the same box;
 *  - readings written in the screen's dominant script get a bonus, so short ambiguous words
 *    follow the text around them.
 */
object ScriptMerge {
    fun scriptOf(c: Char): Script? = when (Character.UnicodeScript.of(c.code)) {
        Character.UnicodeScript.LATIN -> Script.LATIN
        Character.UnicodeScript.CYRILLIC -> Script.CYRILLIC
        Character.UnicodeScript.GREEK -> Script.GREEK
        Character.UnicodeScript.ARABIC -> Script.ARABIC
        Character.UnicodeScript.DEVANAGARI -> Script.DEVANAGARI
        Character.UnicodeScript.THAI -> Script.THAI
        Character.UnicodeScript.HANGUL -> Script.KOREAN
        Character.UnicodeScript.HAN, Character.UnicodeScript.HIRAGANA, Character.UnicodeScript.KATAKANA -> Script.CJK
        else -> null
    }

    private val SCRIPTS = Script.entries

    /** The script most letters of [text] belong to, or null when it has no letters; ties go to the first seen. */
    fun dominant(text: String): Script? {
        val counts = IntArray(SCRIPTS.size); val order = IntArray(SCRIPTS.size); var seen = 0
        for (c in text) {
            if (!c.isLetter()) continue
            val i = scriptOf(c)?.ordinal ?: continue
            if (counts[i]++ == 0) order[seen++] = i
        }
        var best = 0
        for (k in 1 until seen) if (counts[order[k]] > counts[order[best]]) best = k
        return if (seen == 0) null else SCRIPTS[order[best]]
    }

    /**
     * The screen's script: the highest vote; an exact tie goes to the first script in [SCRIPTS]
     * order, so the result does not depend on a hash map's iteration order.
     */
    internal fun screenScript(votes: Map<Script, Double>): Script? {
        val max = votes.values.maxOrNull() ?: return null
        return SCRIPTS.firstOrNull { votes[it] == max }
    }

    /**
     * [candidates]: model script id to that model's lines, all recognised from the same quads
     * (lines are matched by quad identity). Returns one line per quad, in the first list's order
     * followed by quads only other models kept.
     */
    fun merge(candidates: List<Pair<Script, List<TextLine>>>): List<TextLine> {
        if (candidates.size == 1) return candidates[0].second
        val byQuad = LinkedHashMap<Quad, MutableList<Pair<Script, TextLine>>>()
        for ((script, lines) in candidates) for (l in lines) byQuad.getOrPut(l.quad) { ArrayList() }.add(script to l)

        // Screen-wide script vote from each box's most confident reading, weighted by letters.
        val votes = HashMap<Script, Double>()
        for (readings in byQuad.values) {
            val top = readings.maxByOrNull { it.second.confidence }?.second ?: readings.first().second
            for (c in top.text) if (c.isLetter()) scriptOf(c)?.let { votes[it] = (votes[it] ?: 0.0) + top.confidence }
        }
        val screen = screenScript(votes)
        val hasLatinModel = candidates.any { it.first == Script.LATIN }

        return byQuad.values.mapNotNull { readings ->
            // Latin letters from a non-Latin model are guesses on a Latin screen; its own-script
            // readings still compete, and digits/punctuation alone ("12:30") are no guess.
            val usable = if (screen == Script.LATIN && hasLatinModel) readings.filter { (script, line) ->
                script == Script.LATIN || line.text.none { it.isLetter() } || line.text.any { c -> c.isLetter() && scriptOf(c) == script }
            } else readings
            if (usable.isEmpty()) return@mapNotNull null
            val most = usable.maxOf { r -> r.second.text.count { it.isLetter() } }
            usable.maxByOrNull { (script, l) ->
                var s = l.confidence.toDouble()
                val own = dominant(l.text)
                if (script != Script.LATIN && hasLatinModel && l.text.none { it.isLetter() && scriptOf(it) == script }) s -= 0.3
                if (own != null && own == screen) s += 0.25
                if (most > 0) s -= 0.6 * (1.0 - l.text.count { it.isLetter() }.toDouble() / most)
                s
            }?.second ?: usable.first().second
        }
    }
}
