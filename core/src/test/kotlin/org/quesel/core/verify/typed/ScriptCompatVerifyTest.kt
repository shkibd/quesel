package org.quesel.core.verify.typed

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import org.quesel.core.geom.Quad
import org.quesel.core.ocr.Script
import org.quesel.core.ocr.ScriptMerge
import org.quesel.core.ocr.TextLine

/**
 * Independent verification of review finding 8: the script id became a core enum. The base
 * (42b0255) functions are copied here as strings and compared with the typed ones, so a renamed
 * id, a lost Unicode script or a changed merge rule fails.
 */
class ScriptCompatVerifyTest {

    // ---------------------------------------------------------------- base functions, copied

    private fun baseScriptOf(c: Char): String? = when (Character.UnicodeScript.of(c.code)) {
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

    private val baseScripts = arrayOf("latin", "cyrillic", "greek", "arabic", "devanagari", "thai", "korean", "cjk")

    private fun baseDominant(text: String): String? {
        val counts = IntArray(baseScripts.size); val order = IntArray(baseScripts.size); var seen = 0
        for (c in text) {
            if (!c.isLetter()) continue
            val i = baseScriptOf(c)?.let { baseScripts.indexOf(it) } ?: continue
            if (counts[i]++ == 0) order[seen++] = i
        }
        var best = 0
        for (k in 1 until seen) if (counts[order[k]] > counts[order[best]]) best = k
        return if (seen == 0) null else baseScripts[order[best]]
    }

    /** Base ScriptMerge.merge, copied with string script ids. */
    private fun baseMerge(candidates: List<Pair<String, List<TextLine>>>): List<TextLine> {
        if (candidates.size == 1) return candidates[0].second
        val byQuad = LinkedHashMap<Quad, MutableList<Pair<String, TextLine>>>()
        for ((script, lines) in candidates) for (l in lines) byQuad.getOrPut(l.quad) { ArrayList() }.add(script to l)
        val votes = HashMap<String, Double>()
        for (readings in byQuad.values) {
            val top = readings.maxByOrNull { it.second.confidence }?.second ?: readings.first().second
            for (c in top.text) if (c.isLetter()) baseScriptOf(c)?.let { votes[it] = (votes[it] ?: 0.0) + top.confidence }
        }
        val screen = votes.maxByOrNull { it.value }?.key
        val hasLatinModel = candidates.any { it.first == "latin" }
        return byQuad.values.map { readings ->
            val most = readings.maxOf { r -> r.second.text.count { it.isLetter() } }
            readings.maxByOrNull { (script, l) ->
                var s = l.confidence.toDouble()
                val own = baseDominant(l.text)
                if (script != "latin" && hasLatinModel && l.text.none { it.isLetter() && baseScriptOf(it) == script }) s -= 0.3
                if (own != null && own == screen) s += 0.25
                if (most > 0) s -= 0.6 * (1.0 - l.text.count { it.isLetter() }.toDouble() / most)
                s
            }?.second ?: readings.first().second
        }
    }

    // ---------------------------------------------------------------- comparisons

    @Test
    fun everyUnicodeScriptMapsToTheSameId() {
        val samples = "aAzZéßЯяαΩبسहिन्दीกข한국어漢字あいうアエオＡ１!€ ٣"
        for (c in samples) {
            assertEquals("script of '$c'", baseScriptOf(c), ScriptMerge.scriptOf(c)?.id)
        }
        assertNull(ScriptMerge.scriptOf('1'))
        assertNull(ScriptMerge.scriptOf('!'))
    }

    @Test
    fun dominantScriptMatchesTheBaseIncludingTies() {
        val texts = listOf(
            "", "123 !", "małopolskie", "Наибольшая глубина", "Ελληνικά", "العربية",
            "हिन्दी", "ภาษาไทย", "한국어", "日本語", "あいう", "ABC ЯЯЯ", "ЯЯЯ ABC",
            "abc ЯЯЯ def", "aβγ", "aβγδ",
        )
        for (t in texts) assertEquals("dominant of '$t'", baseDominant(t), ScriptMerge.dominant(t)?.id)
        // Equal counts go to the script seen first, as in the base.
        assertEquals("latin", baseDominant("abc ЯЯЯ"))
        assertEquals(Script.LATIN, ScriptMerge.dominant("abc ЯЯЯ"))
    }

    @Test
    fun mergeChoosesTheSameReadingAsTheBase() {
        val q1 = quad(0f); val q2 = quad(20f); val q3 = quad(40f)
        fun line(text: String, conf: Float, q: Quad) = TextLine(text, q, conf, FloatArray(0))
        val latin = listOf(line("matopolskie", 0.5f, q1), line("CAPE", 0.99f, q2), line("Eλλ", 0.10f, q3))
        val cyrillic = listOf(line("Наибольшая глубина", 0.98f, q1), line("САРЕ", 0.40f, q2), line("ЕАА", 0.20f, q3))
        val greek = listOf(line("Ελληνικά", 0.90f, q3))
        val base = baseMerge(listOf("latin" to latin, "cyrillic" to cyrillic, "greek" to greek))
        val head = ScriptMerge.merge(listOf(Script.LATIN to latin, Script.CYRILLIC to cyrillic, Script.GREEK to greek))
        assertEquals(base.map { it.text }, head.map { it.text })
        for (i in base.indices) assertSame("quad identity at $i", base[i].quad, head[i].quad)
    }

    @Test
    fun singleModelMergeReturnsTheSameLines() {
        val q = quad(0f)
        val lines = listOf(TextLine("CAPE", q, 0.9f, FloatArray(0)))
        assertSame(lines, ScriptMerge.merge(listOf(Script.LATIN to lines)))
    }

    private fun quad(top: Float) = Quad(
        floatArrayOf(0f, 10f, 10f, 0f),
        floatArrayOf(top, top, top + 5f, top + 5f),
    )
}
