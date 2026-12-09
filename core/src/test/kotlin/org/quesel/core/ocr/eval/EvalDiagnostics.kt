package org.quesel.core.ocr.eval

import java.util.Locale
import org.quesel.core.ocr.ScriptMerge

/** Where the character errors and lost lines of one configuration come from. */
internal class Breakdown {
    val counts = LinkedHashMap<String, Int>()
    val examples = LinkedHashMap<String, MutableList<String>>()

    fun add(category: String, count: Int = 1) {
        counts[category] = (counts[category] ?: 0) + count
    }

    fun example(category: String, text: String) {
        val list = examples.getOrPut(category) { ArrayList() }
        if (list.size < 6) list.add(text)
    }

    fun count(category: String): Int = counts[category] ?: 0

    fun markdown(): String {
        val out = StringBuilder()
        out.append("| Cause | Count | Examples |\n| --- | ---: | --- |\n")
        for ((category, count) in counts) {
            val shown = examples[category]?.joinToString("<br>")?.replace("|", "\\|") ?: ""
            out.append("| ").append(category).append(" | ").append(count).append(" | ").append(shown).append(" |\n")
        }
        return out.toString()
    }
}

/**
 * Classifies the base configuration: lost GT lines (no box, filter, merge, garbled), merged and
 * split lines, extra lines, and character edits of matched lines (diacritics, Cyrillic winners,
 * spacing, other substitutions/insertions/deletions).
 */
internal fun breakdown(result: EvalResult): Breakdown {
    val b = Breakdown()
    for (score in result.scores) {
        val screen = score.screen
        val gt = gtInReadingOrder(screen)
        val gtBoxes = gt.map { it.quad.bounds() }
        val outBoxes = score.out.map { it.quad.bounds() }
        b.add("GT lines", gt.size)
        b.add("output lines", score.out.size)

        // A final line overlapping two GT lines swallowed both.
        val mergedGt = BooleanArray(gt.size)
        for (o in outBoxes.indices) {
            val inside = gtBoxes.indices.filter { iou(gtBoxes[it], outBoxes[o]) >= 0.5f }
            if (inside.size >= 2) {
                for (i in inside) mergedGt[i] = true
                b.add("merged-lines", inside.size)
                b.example("merged-lines", "${screen.id}: '${score.out[o].text}' covers " +
                    inside.joinToString(" + ") { "'${gt[it].text}'" })
            }
        }

        val matched = score.matched
        for ((gtIndex, m) in matched.withIndex()) {
            val actual = m.out
            if (actual == null) {
                val index = gtIndex
                if (mergedGt[index]) continue
                if (splitCount(gtBoxes[index], outBoxes) >= 2) {
                    b.add("split-lines")
                    b.example("split-lines", "${screen.id}: '${m.gt.text}'")
                    continue
                }
                val rawIoU = score.raw.maxOfOrNull { iou(gtBoxes[index], it.quad.bounds()) } ?: 0f
                when {
                    rawIoU < 0.3f -> {
                        b.add("missed-no-box")
                        b.example("missed-no-box", "${screen.id}: '${m.gt.text}'")
                    }
                    m.gt.text.trim().length <= 2 -> {
                        b.add("missed-filtered-short")
                        b.example("missed-filtered-short", "${screen.id}: '${m.gt.text}'")
                    }
                    else -> {
                        b.add("missed-filtered-other")
                        b.example("missed-filtered-other", "${screen.id}: '${m.gt.text}'")
                    }
                }
            } else {
                b.add("matched lines")
                if (actual.text.any { ScriptMerge.scriptOf(it) == org.quesel.core.ocr.Script.CYRILLIC } &&
                    m.gt.text.none { ScriptMerge.scriptOf(it) == org.quesel.core.ocr.Script.CYRILLIC }) {
                    b.add("lines with Cyrillic reading")
                    b.example("lines with Cyrillic reading", "${screen.id}: '${m.gt.text}' -> '${actual.text}'")
                }
                classifyEdits(m.gt.text, actual.text, screen.id, b)
            }
        }

        // Lines the filter/merge kept but no GT box claims.
        for (o in score.out.indices) {
            if (gtBoxes.none { iou(it, outBoxes[o]) >= 0.3f }) {
                b.add("extra-lines")
                if (score.out[o].text.trim().length <= 2) b.add("extra-short-lines")
                b.example("extra-lines", "${screen.id}: '${score.out[o].text}'")
            }
        }
    }
    return b
}

private fun splitCount(gtBox: FloatArray, outBoxes: List<FloatArray>): Int =
    outBoxes.count { iou(gtBox, it) >= 0.3f }

private enum class Kind { SUB, DEL, INS }

private class EditOp(val kind: Kind, val expected: Char?, val actual: Char?)

/** Levenshtein alignment with a traceback, enough to name the cause of each edit. */
private fun editScript(expected: String, actual: String): List<EditOp> {
    val n = expected.length
    val m = actual.length
    val width = m + 1
    val dp = IntArray((n + 1) * width)
    for (j in 0..m) dp[j] = j
    for (i in 1..n) {
        dp[i * width] = i
        for (j in 1..m) {
            val substitution = if (expected[i - 1] == actual[j - 1]) 0 else 1
            dp[i * width + j] = minOf(
                dp[(i - 1) * width + j] + 1,
                dp[i * width + j - 1] + 1,
                dp[(i - 1) * width + j - 1] + substitution,
            )
        }
    }
    val out = ArrayList<EditOp>()
    var i = n
    var j = m
    while (i > 0 || j > 0) {
        if (i > 0 && j > 0) {
            val same = expected[i - 1] == actual[j - 1]
            val diagonal = dp[(i - 1) * width + j - 1] + if (same) 0 else 1
            if (same || dp[i * width + j] == diagonal) {
                if (!same) out.add(EditOp(Kind.SUB, expected[i - 1], actual[j - 1]))
                i--
                j--
                continue
            }
        }
        if (i > 0 && dp[i * width + j] == dp[(i - 1) * width + j] + 1) {
            out.add(EditOp(Kind.DEL, expected[i - 1], null))
            i--
        } else {
            out.add(EditOp(Kind.INS, null, actual[j - 1]))
            j--
        }
    }
    out.reverse()
    return out
}

private fun isLatinLetter(c: Char): Boolean = ScriptMerge.scriptOf(c) == org.quesel.core.ocr.Script.LATIN
private fun isCyrillicLetter(c: Char): Boolean = ScriptMerge.scriptOf(c) == org.quesel.core.ocr.Script.CYRILLIC

private fun classifyEdits(expected: String, actual: String, screen: String, b: Breakdown) {
    for (op in editScript(expected, actual)) {
        val category = when (op.kind) {
            Kind.SUB -> {
                val e = op.expected
                val a = op.actual
                when {
                    e != null && a != null && isLatinLetter(e) && isCyrillicLetter(a) -> "char-cyrillic-won"
                    e != null && a != null && isCyrillicLetter(e) && isLatinLetter(a) -> "char-latin-won"
                    e != null && isLatinLetter(e) && e.code > 127 -> "char-diacritic"
                    else -> "char-substitution"
                }
            }
            Kind.DEL -> {
                val e = op.expected
                when {
                    e != null && e.isWhitespace() -> "char-dropped-space"
                    e != null && isLatinLetter(e) && e.code > 127 -> "char-diacritic-dropped"
                    else -> "char-missing"
                }
            }
            Kind.INS -> {
                val a = op.actual
                when {
                    a != null && a.isWhitespace() -> "char-extra-space"
                    a != null && isCyrillicLetter(a) -> "char-cyrillic-inserted"
                    else -> "char-extra"
                }
            }
        }
        b.add(category)
        val detail = when (op.kind) {
            Kind.SUB -> "'${op.expected}'->'${op.actual}'"
            Kind.DEL -> "lost '${op.expected}'"
            Kind.INS -> "added '${op.actual}'"
        }
        b.example(category, "$screen: '$expected' -> '$actual' ($detail)")
    }
}

/** The screens with the largest whole-screen character error, with a bounded text excerpt. */
internal fun worstScreens(result: EvalResult, count: Int = 10): String {
    val worst = result.scores
        .filter { it.gtChars > 0 }
        .sortedByDescending { it.wholeEdits.toDouble() / it.gtChars }
        .take(count)
    val out = StringBuilder()
    out.append("| Screen | CER | GT text (excerpt) | Output text (excerpt) |\n| --- | ---: | --- | --- |\n")
    for (s in worst) {
        val cer = s.wholeEdits.toDouble() / s.gtChars
        val gt = excerpt(s.screen.lines.joinToString(" / ") { it.text })
        val actual = excerpt(s.out.joinToString(" / ") { it.text })
        out.append("| ").append(s.screen.id).append(" | ")
            .append(String.format(Locale.ROOT, "%.2f%%", cer * 100)).append(" | ")
            .append(gt.replace("|", "\\|")).append(" | ")
            .append(actual.replace("|", "\\|")).append(" |\n")
    }
    return out.toString()
}

private fun excerpt(text: String, max: Int = 240): String =
    if (text.length <= max) text else text.substring(0, max) + "…"

