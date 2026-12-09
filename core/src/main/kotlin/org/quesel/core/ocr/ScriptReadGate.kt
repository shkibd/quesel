package org.quesel.core.ocr

import java.util.IdentityHashMap
import kotlin.math.min

/**
 * Decides which script reader may skip which detected box, so the Balanced path does not read
 * every box with both recognizers. A skip is only allowed where the reading cannot win
 * [ScriptMerge]; measured on Polish, Czech, Russian and mixed-script control screens, no text or
 * accent changed on either test phone.
 */
object ScriptReadGate {
    private const val MIN_CONFIDENCE = 0.96f
    private const val MIN_LETTERS = 4
    private const val PROBE_BOXES = 4
    private const val MIN_WINS = 3

    /**
     * A reader returns blanks over a script it cannot read, so a confident Latin reading of
     * "ПЕРЕВОД z czeskiego" can be just " z czeskiego". A reading covers a box only when no
     * stretch without an emitted character (ends included) is wider than [PITCH_FACTOR] times
     * the median character spacing or [MAX_GAP] of the box, whichever is larger.
     */
    const val MAX_GAP = 0.10f
    const val PITCH_FACTOR = 3.0f

    /** Letters only the Latin alphabet has: one of them makes a Latin reading trustworthy. */
    const val MARKED = "ĄĆĘŁŃÓŚŹŻąćęłńóśźżÁČĎÉĚÍŇŘŠŤÚŮÝŽáčďéěíňřšťúůýž"

    /** Latin letters the Cyrillic reader also returns, or confuses with its own: weak evidence. */
    const val LATIN_LOOKALIKES = "ABCEHKMOPTXYIJSaecopxyikjs"

    /** Cyrillic letters that look like Latin ones: a reading made only of them may be Latin junk. */
    const val CYRILLIC_LOOKALIKES = "АВСЕНКМОРТХУІЈЅаесорхуікјѕ"

    /** The lines each reader returned and how many boxes each reader read (one box = one call). */
    class Result(
        val latin: List<TextLine>,
        val cyrillic: List<TextLine>,
        val latinCalls: Int,
        val cyrillicCalls: Int,
    )

    /** Whether the Cyrillic reader may skip a Latin reading: confident, long enough, entirely
     * Latin, and either marked or with two letters that are not Cyrillic look-alikes. */
    fun skipCyrillic(line: TextLine): Boolean =
        skipCyrillic(line, FloatArray(maxOf(0, line.charPos.size - 1)))

    /** [skipCyrillic] with a caller-owned [gaps] buffer, so a reader loop does not allocate per line. */
    internal fun skipCyrillic(line: TextLine, gaps: FloatArray): Boolean {
        if (line.confidence < MIN_CONFIDENCE || !covers(line.charPos, gaps)) return false
        var letters = 0
        var marked = false
        var uncommon = 0
        for (c in line.text) {
            if (!c.isLetter()) continue
            letters++
            if (ScriptMerge.scriptOf(c) != Script.LATIN) return false
            if (c in MARKED) marked = true
            if (c !in LATIN_LOOKALIKES) uncommon++
        }
        if (letters < MIN_LETTERS) return false
        return marked || uncommon >= 2
    }

    /** Whether the Latin reader may skip a Cyrillic reading: confident, long enough, entirely
     * Cyrillic, with two letters that are not Latin look-alikes. */
    fun skipLatin(line: TextLine): Boolean =
        skipLatin(line, FloatArray(maxOf(0, line.charPos.size - 1)))

    /** [skipLatin] with a caller-owned [gaps] buffer, so a reader loop does not allocate per line. */
    internal fun skipLatin(line: TextLine, gaps: FloatArray): Boolean {
        if (line.confidence < MIN_CONFIDENCE || !covers(line.charPos, gaps)) return false
        var letters = 0
        var uncommon = 0
        for (c in line.text) {
            if (!c.isLetter()) continue
            letters++
            if (ScriptMerge.scriptOf(c) != Script.CYRILLIC) return false
            if (c !in CYRILLIC_LOOKALIKES) uncommon++
        }
        if (letters < MIN_LETTERS) return false
        return uncommon >= 2
    }

    /** Whether the emitted character centres [positions] cover the box (see [MAX_GAP]); fewer
     * than two, unordered or out-of-range positions do not. */
    fun covers(positions: FloatArray): Boolean =
        covers(positions, FloatArray(maxOf(0, positions.size - 1)))

    /** [covers] with a caller-owned [gaps] buffer (at least `positions.size - 1` floats). */
    internal fun covers(positions: FloatArray, gaps: FloatArray): Boolean {
        if (positions.size < 2) return false
        val count = positions.size - 1
        require(gaps.size >= count) { "gaps buffer is too small" }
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
        java.util.Arrays.sort(gaps, 0, count)
        val mid = count / 2
        val pitch = if (count % 2 == 0) (gaps[mid] + gaps[mid - 1]) / 2f else gaps[mid]
        return largest <= maxOf(MAX_GAP, PITCH_FACTOR * pitch)
    }

    /**
     * Reads [quads] with as few reader calls as the rules allow. Rule 1: Latin first, then
     * Cyrillic only where the Latin line does not satisfy [skipCyrillic]. Rule 2: on a Cyrillic
     * screen the four widest boxes are probed with Rule 1; if every probe line is Cyrillic, the
     * rest is read Cyrillic-first and [skipLatin] decides where Latin is skipped. Both returned
     * lists stay in detector order.
     */
    fun read(quads: List<Quad>, read: (cyrillic: Boolean, boxes: List<Quad>) -> List<TextLine>): Result {
        if (quads.isEmpty()) return Result(emptyList(), emptyList(), 0, 0)
        val latin = ArrayList<TextLine>()
        val cyrillic = ArrayList<TextLine>()
        var latinCalls = 0
        var cyrillicCalls = 0
        // One gap buffer per read() call: skipCyrillic/skipLatin used to allocate one per line.
        var gaps = FloatArray(0)
        fun gapsFor(line: TextLine): FloatArray {
            val needed = maxOf(0, line.charPos.size - 1)
            if (gaps.size < needed) gaps = FloatArray(needed)
            return gaps
        }

        /** Rule 1 over [boxes]: Latin first, then Cyrillic where its reading could win. */
        fun latinFirst(boxes: List<Quad>) {
            if (boxes.isEmpty()) return
            val lines = read(false, boxes)
            latinCalls += boxes.size
            latin += lines
            val byQuad = IdentityHashMap<Quad, TextLine>()
            for (line in lines) byQuad[line.quad] = line
            val next = boxes.filter { q ->
                val line = byQuad[q] ?: return@filter true
                !skipCyrillic(line, gapsFor(line))
            }
            if (next.isNotEmpty()) {
                cyrillic += read(true, next)
                cyrillicCalls += next.size
            }
        }

        val kp = min(PROBE_BOXES, quads.size)
        val byWidth = quads.indices.sortedWith(compareByDescending<Int> { PaddleRecognizer.recWidth(quads[it]) }.thenBy { it })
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
                val next = rest.filter { q ->
                    val line = byQuad[q] ?: return@filter true
                    !skipLatin(line, gapsFor(line))
                }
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

    /** [lines] in the order of their boxes in [quads], whatever order the readers returned them. */
    private fun inDetectorOrder(lines: List<TextLine>, quads: List<Quad>): List<TextLine> {
        if (lines.size < 2) return lines
        val index = IdentityHashMap<Quad, Int>()
        for (i in quads.indices) index[quads[i]] = i
        return lines.sortedBy { index[it.quad] ?: Int.MAX_VALUE }
    }
}
