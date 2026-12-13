package org.quesel.core.net

import org.quesel.core.geom.Quad
import org.quesel.core.ocr.TextLine
import kotlin.math.hypot

/**
 * How a Cloud Vision word continues on the page: the `detectedBreak` Vision reported after it
 * (or before the next word).
 *
 * Vision marks word gaps itself, so the joining rule must use its marks rather than insert a
 * space between every pair of words: a script that does not space its words (Chinese, Japanese)
 * and punctuation attached to the previous word must stay together. [LINE] ends the visual line;
 * [HYPHEN] ends it with a hyphen.
 */
enum class CloudVisionBreak { NONE, SPACE, LINE, HYPHEN }

/**
 * A recognised word (or a piece of one, after a break inside it), how the text continues after
 * it ([next]), and its box in the image sent.
 *
 * [confidence] is 1 for a box Vision placed; a piece whose line break left its place unknown is
 * marked lower, so callers do not treat an approximate box as exact.
 */
class CloudVisionWord(
    val text: String,
    val next: CloudVisionBreak,
    val xs: FloatArray,
    val ys: FloatArray,
    val confidence: Float = 1f,
)

/**
 * Joins the words of one paragraph into the [TextLine]s the reader expects, each tagged with
 * [paragraph] so the overlay keeps Vision's own grouping. The words carry the breaks Vision
 * detected (the parser has already turned prefix and suffix marks into one break on the word
 * before the boundary), so the text, the line quad and the per-character positions are built
 * in one pass and stay consistent: a space only after a spacing break, a new line after a line
 * break, and nothing at all where Vision detected no break.
 *
 * Character positions are a fraction of the line's own length, measured along its reading
 * direction, so the pieces of a rotated word keep progressing in reading order instead of
 * collapsing onto the x axis.
 */
object CloudVisionLines {
    fun join(words: List<CloudVisionWord>, paragraph: Int = TextLine.NO_PARAGRAPH): List<TextLine> {
        val out = ArrayList<TextLine>()
        var current = ArrayList<CloudVisionWord>()
        for (word in words) {
            current += word
            when (word.next) {
                CloudVisionBreak.LINE -> {
                    line(current, hyphen = false, paragraph)?.let(out::add)
                    current = ArrayList()
                }
                CloudVisionBreak.HYPHEN -> {
                    line(current, hyphen = true, paragraph)?.let(out::add)
                    current = ArrayList()
                }
                CloudVisionBreak.NONE, CloudVisionBreak.SPACE -> {}
            }
        }
        line(current, hyphen = false, paragraph)?.let(out::add)
        return out
    }

    /** Words of one visual line: quad from the first word's left edge to the last word's right edge. */
    private fun line(words: List<CloudVisionWord>, hyphen: Boolean, paragraph: Int): TextLine? {
        if (words.isEmpty()) return null
        val first = words.first()
        val last = words.last()
        val xs = floatArrayOf(first.xs[0], last.xs[1], last.xs[2], first.xs[3])
        val ys = floatArrayOf(first.ys[0], last.ys[1], last.ys[2], first.ys[3])
        // The line's reading direction: the first word's top edge. For an upright line this is x,
        // so character positions keep their existing meaning and values.
        var ux = first.xs[1] - first.xs[0]
        var uy = first.ys[1] - first.ys[0]
        val length = hypot(ux.toDouble(), uy.toDouble())
        if (length <= 0.0) {
            ux = 1f; uy = 0f
        } else {
            ux = (ux / length).toFloat(); uy = (uy / length).toFloat()
        }
        // Where every word starts and ends along that direction.
        val starts = FloatArray(words.size)
        val ends = FloatArray(words.size)
        for ((index, word) in words.withIndex()) {
            var a = Float.MAX_VALUE
            var b = -Float.MAX_VALUE
            for (i in 0 until 4) {
                val p = word.xs[i] * ux + word.ys[i] * uy
                if (p < a) a = p
                if (p > b) b = p
            }
            starts[index] = a
            ends[index] = b
        }
        val x0 = starts.min()
        val span = (ends.max() - x0).coerceAtLeast(1f)
        val text = StringBuilder()
        val positions = ArrayList<Float>()
        for ((index, word) in words.withIndex()) {
            val left = (starts[index] - x0) / span
            val right = (ends[index] - x0) / span
            // Only the previous word's break says whether a space belongs between the two.
            if (index > 0 && words[index - 1].next == CloudVisionBreak.SPACE) {
                text.append(' ')
                positions += (((ends[index - 1] - x0) / span) + left) / 2
            }
            for (i in word.text.indices) {
                text.append(word.text[i])
                positions += left + (right - left) * (i + 0.5f) / word.text.length
            }
        }
        if (hyphen) {
            text.append('-')
            positions += 1f
        }
        return TextLine(text.toString(), Quad(xs, ys), words.minOf { it.confidence }, positions.toFloatArray(), paragraph)
    }
}
