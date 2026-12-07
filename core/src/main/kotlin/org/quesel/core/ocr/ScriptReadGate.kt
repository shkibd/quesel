package org.quesel.core.ocr

import java.util.IdentityHashMap
import kotlin.math.min

/**
 * Decides which script reader may skip which detected box, so the Balanced path does not always
 * read every box with both recognizers.
 *
 * A reader is skipped only on boxes where its reading is very unlikely to win [ScriptMerge]. It is
 * not a guarantee: a skipped reading still cannot vote in the merge's screen-wide script count,
 * so a mixed-script box read confidently in the wrong script could keep that reading. Measured on
 * held-out Polish, Czech and Russian pages and on mixed-script control screens, both rules left
 * text, accent errors, wrong-script lines and control lines unchanged on both test phones.
 */
object ScriptReadGate {
    private const val MIN_CONFIDENCE = 0.96f
    private const val MIN_LETTERS = 4
    private const val PROBE_BOXES = 4
    private const val MIN_WINS = 3

    /**
     * A reader emits blanks over a script it cannot read, and its confidence averages emitted
     * characters only, so a confident Latin reading of "ПЕРЕВОД z czeskiego" can be just
     * " z czeskiego". A reading therefore only lets the other reader skip a box when it covers
     * the box: no stretch without an emitted character, ends included, may be wider than
     * [PITCH_FACTOR] times the line's median character spacing, or [MAX_GAP] of the box,
     * whichever is larger. The spacing term lets short labels pass, whose characters are more
     * than 0.10 apart anyway. Measured on held-out pages on two phones at 1600 and 1280 px:
     * no text lost against reading every box with both readers, both known losses caught.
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

    /**
     * Whether the Cyrillic reader may skip a box the Latin reader read as [line]: the line is
     * confident, long enough, entirely Latin, and either carries a marked Latin letter or two
     * letters that are not Cyrillic look-alikes. Such text is Latin, and [ScriptMerge] penalises a
     * Cyrillic reading without Cyrillic letters, so the Latin line would win.
     */
    fun skipCyrillic(line: TextLine): Boolean {
        if (line.confidence < MIN_CONFIDENCE || !covers(line.charPos)) return false
        val letters = line.text.filter { it.isLetter() }
        if (letters.length < MIN_LETTERS) return false
        if (letters.any { ScriptMerge.scriptOf(it) != "latin" }) return false
        if (letters.any { it in MARKED }) return true
        return letters.count { it !in LATIN_LOOKALIKES } >= 2
    }

    /**
     * Whether the Latin reader may skip a box the Cyrillic reader read as [line]: confident, long
     * enough, entirely Cyrillic, with at least two letters that are not Latin look-alikes. A Latin
     * letter in the reading, marked or not, means both scripts could be present, so the Latin
     * reader runs.
     */
    fun skipLatin(line: TextLine): Boolean {
        if (line.confidence < MIN_CONFIDENCE || !covers(line.charPos)) return false
        val letters = line.text.filter { it.isLetter() }
        if (letters.length < MIN_LETTERS) return false
        if (letters.any { ScriptMerge.scriptOf(it) != "cyrillic" }) return false
        return letters.count { it !in CYRILLIC_LOOKALIKES } >= 2
    }

    /**
     * Whether the emitted characters at [positions] (centres along the box, 0 to 1, in order)
     * cover the box (see [MAX_GAP]). Fewer than two, unordered or out-of-range positions do not.
     */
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

    /**
     * Reads [quads] with as few reader calls as the rules allow. [read] reads [boxes] with the
     * Cyrillic reader when `cyrillic` is true, the Latin reader otherwise, and returns its lines
     * (matched to boxes by [Quad] identity); it is never called with an empty list.
     *
     * Rule 1: the Latin reader reads every box first, then the Cyrillic reader gets only the boxes
     * whose Latin line does not satisfy [skipCyrillic]. A box with no Latin line is always read.
     *
     * Rule 2: on a Russian page Latin-first wastes the Latin pass, so the four widest boxes (at
     * least three) are read by Rule 1 first. If the merged probe lines are all Cyrillic, the rest
     * is read Cyrillic-first, with the Latin reader skipped wherever [skipLatin] holds; otherwise
     * the rest is read by Rule 1 too. With at most four boxes there is no rest: Rule 1 alone.
     *
     * Both returned lists are in detector order, so [ScriptMerge] sees the same order as when both
     * readers read every box.
     */
    fun read(quads: List<Quad>, read: (cyrillic: Boolean, boxes: List<Quad>) -> List<TextLine>): Result {
        if (quads.isEmpty()) return Result(emptyList(), emptyList(), 0, 0)
        val latin = ArrayList<TextLine>()
        val cyrillic = ArrayList<TextLine>()
        var latinCalls = 0
        var cyrillicCalls = 0

        /** Rule 1 over [boxes]: Latin first, then Cyrillic where its reading could win. */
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
        val byWidth = quads.indices.sortedWith(compareByDescending<Int> { PaddleOcr.recWidth(quads[it]) }.thenBy { it })
        val probe = byWidth.take(kp).sorted().map { quads[it] }
        val rest = byWidth.drop(kp).sorted().map { quads[it] }
        latinFirst(probe)

        if (rest.isNotEmpty()) {
            val merged = ScriptMerge.merge(listOf("latin" to latin, "cyrillic" to cyrillic))
            var cyrillicWins = 0
            var latinWins = 0
            for (line in merged) when (ScriptMerge.dominant(line.text)) {
                "cyrillic" -> cyrillicWins++
                "latin" -> latinWins++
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

    /** [lines] in the order of their boxes in [quads], whatever order the readers returned them. */
    private fun inDetectorOrder(lines: List<TextLine>, quads: List<Quad>): List<TextLine> {
        if (lines.size < 2) return lines
        val index = IdentityHashMap<Quad, Int>()
        for (i in quads.indices) index[quads[i]] = i
        return lines.sortedBy { index[it.quad] ?: Int.MAX_VALUE }
    }
}
