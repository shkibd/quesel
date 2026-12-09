package org.quesel.core.verify.ocr

import java.util.IdentityHashMap
import org.quesel.core.ocr.Quad
import org.quesel.core.ocr.Script
import org.quesel.core.ocr.ScriptMerge
import org.quesel.core.ocr.TextLine
import kotlin.math.min

/** The pre-refactor `ScriptReadGate` from 17d54e6, for call-for-call comparison. */
object OldScriptGate {
    private const val MIN_CONFIDENCE = 0.96f
    private const val MIN_LETTERS = 4
    private const val PROBE_BOXES = 4
    private const val MIN_WINS = 3
    const val MAX_GAP = 0.10f
    const val PITCH_FACTOR = 3.0f
    const val MARKED = "ĄĆĘŁŃÓŚŹŻąćęłńóśźżÁČĎÉĚÍŇŘŠŤÚŮÝŽáčďéěíňřšťúůýž"
    const val LATIN_LOOKALIKES = "ABCEHKMOPTXYIJSaecopxyikjs"
    const val CYRILLIC_LOOKALIKES = "АВСЕНКМОРТХУІЈЅаесорхуікјѕ"

    class Result(
        val latin: List<TextLine>,
        val cyrillic: List<TextLine>,
        val latinCalls: Int,
        val cyrillicCalls: Int,
    )

    fun skipCyrillic(line: TextLine): Boolean {
        if (line.confidence < MIN_CONFIDENCE || !covers(line.charPos)) return false
        val letters = line.text.filter { it.isLetter() }
        if (letters.length < MIN_LETTERS) return false
        if (letters.any { ScriptMerge.scriptOf(it) != Script.LATIN }) return false
        if (letters.any { it in MARKED }) return true
        return letters.count { it !in LATIN_LOOKALIKES } >= 2
    }

    fun skipLatin(line: TextLine): Boolean {
        if (line.confidence < MIN_CONFIDENCE || !covers(line.charPos)) return false
        val letters = line.text.filter { it.isLetter() }
        if (letters.length < MIN_LETTERS) return false
        if (letters.any { ScriptMerge.scriptOf(it) != Script.CYRILLIC }) return false
        return letters.count { it !in CYRILLIC_LOOKALIKES } >= 2
    }

    fun covers(positions: FloatArray): Boolean {
        if (positions.size < 2) return false
        val gaps = FloatArray(positions.size - 1)
        var previous = positions[0]
        if (!previous.isFinite() || previous < 0f || previous > 1f) return false
        var largest = maxOf(previous, 1f - positions[positions.size - 1])
        for (i in 1 until positions.size) {
            val p = positions[i]
            if (!p.isFinite() || p < previous || p > 1f) return false
            gaps[i - 1] = p - previous
            largest = maxOf(largest, gaps[i - 1])
            previous = p
        }
        gaps.sort()
        val mid = gaps.size / 2
        val pitch = if (gaps.size % 2 == 0) (gaps[mid] + gaps[mid - 1]) / 2f else gaps[mid]
        return largest <= maxOf(MAX_GAP, PITCH_FACTOR * pitch)
    }

    fun read(quads: List<Quad>, read: (cyrillic: Boolean, boxes: List<Quad>) -> List<TextLine>): Result {
        if (quads.isEmpty()) return Result(emptyList(), emptyList(), 0, 0)
        val latin = ArrayList<TextLine>()
        val cyrillic = ArrayList<TextLine>()
        var latinCalls = 0
        var cyrillicCalls = 0

        fun latinFirst(boxes: List<Quad>) {
            if (boxes.isEmpty()) return
            val lines = read(false, boxes)
            latinCalls += boxes.size
            latin += lines
            val byQuad = IdentityHashMap<Quad, TextLine>()
            for (line in lines) byQuad[line.quad] = line
            val next = boxes.filter { q -> byQuad[q]?.let { !skipCyrillic(it) } ?: true }
            if (next.isNotEmpty()) {
                cyrillic += read(true, next)
                cyrillicCalls += next.size
            }
        }

        val kp = min(PROBE_BOXES, quads.size)
        val byWidth = quads.indices.sortedWith(compareByDescending<Int> { BasePaddleOcr.recWidth(quads[it]) }.thenBy { it })
        val probe = byWidth.take(kp).sorted().map { quads[it] }
        val rest = byWidth.drop(kp).sorted().map { quads[it] }
        latinFirst(probe)

        if (rest.isNotEmpty()) {
            val merged = ScriptMerge.merge(listOf(Script.LATIN to latin, Script.CYRILLIC to cyrillic))
            var cyrillicWins = 0
            var latinWins = 0
            for (line in merged) when (ScriptMerge.dominant(line.text)) {
                Script.CYRILLIC -> cyrillicWins++
                Script.LATIN -> latinWins++
                else -> Unit
            }
            val flipped = kp >= MIN_WINS && cyrillicWins >= MIN_WINS && latinWins == 0
            if (flipped) {
                val lines = read(true, rest)
                cyrillicCalls += rest.size
                cyrillic += lines
                val byQuad = IdentityHashMap<Quad, TextLine>()
                for (line in lines) byQuad[line.quad] = line
                val next = rest.filter { q -> byQuad[q]?.let { !skipLatin(it) } ?: true }
                if (next.isNotEmpty()) {
                    latin += read(false, next)
                    latinCalls += next.size
                }
            } else {
                latinFirst(rest)
            }
        }

        return Result(
            inDetectorOrder(latin, quads),
            inDetectorOrder(cyrillic, quads),
            latinCalls = latinCalls,
            cyrillicCalls = cyrillicCalls,
        )
    }

    private fun inDetectorOrder(lines: List<TextLine>, quads: List<Quad>): List<TextLine> {
        if (lines.size < 2) return lines
        val index = IdentityHashMap<Quad, Int>()
        for (i in quads.indices) index[quads[i]] = i
        return lines.sortedBy { index[it.quad] ?: Int.MAX_VALUE }
    }
}
