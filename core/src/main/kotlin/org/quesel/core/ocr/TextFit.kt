package org.quesel.core.ocr

import java.text.BreakIterator
import kotlin.math.abs

/** A text the app gave without the places of its letters: [box] is left, top, right, bottom; [window] is where it came from. */
class LooseText(val text: String, val box: FloatArray, val window: Int)

/**
 * Checks what the apps say about their text against the screenshot. An app may give a text and
 * only its box: a whole paragraph for the strip of it that is not scrolled away, or a word for
 * the full width of the page. And what it calls visible may lie under a bar.
 */
object TextFit {
    /** Letters are at least this high and at most that, in the font's size. */
    private const val LOWEST = 0.3f
    private const val HIGHEST = 1.4f
    /** Rows are at least this far apart, and at most that. */
    private const val CLOSEST = 0.95f
    private const val FARTHEST = 2.8f
    /** How far a row may be from its expected width: the app's font is not the one measured with. */
    private const val LOOSE = 0.1f
    private const val STRICT = 0.05f
    /** The spaces between words are this much wider than the ones between letters. */
    private const val WIDER = 1.25f
    private const val SPACE = 0.1f
    private const val ROW_HEIGHT = 1.2f
    /** Heights of letters, in the font's size: capitals and "d", "a", and what "p" adds below; and how much fonts differ. */
    private const val TALL = 0.73f
    private const val SMALL = 0.54f
    private const val BELOW = 0.2f
    private const val UNSURE = 0.25f
    private const val WORD_OFF = 0.3f
    /** No space between the letters of a word is this wide, in heights of the row. */
    private const val ONE_WORD = 0.26f
    private const val LATIN = 0x250
    private val SPACES = Regex("\\s+")
    /** Pieces of one row are not further apart than this, in row heights. */
    private const val NEXT = 0.3f
    /** The mark of a footnote ends this much above its row, in its own height. */
    private const val RAISED = 0.7f
    /** Two boxes of one row each differ less than this in height, a footnote's mark included. */
    private const val ONE_ROW = 1.6f

    /** The rows found for [loose] with their windows, and the boxes of the texts that did not fit. */
    class Placed(val lines: List<TextLine>, val windows: List<Int>, val left: List<FloatArray>)

    /**
     * Places all of [loose], which is in reading order. A sentence with links or bold words comes
     * in several texts that share its rows, so those are placed as one.
     */
    fun placeAll(loose: List<LooseText>, img: ArgbImage, measure: (String) -> Float): Placed {
        val lines = ArrayList<TextLine>(); val windows = ArrayList<Int>(); val left = ArrayList<FloatArray>()
        fun put(run: List<LooseText>): Boolean {
            val b = FloatArray(4) { i -> if (i < 2) run.minOf { it.box[i] } else run.maxOf { it.box[i] } }
            val rows = place(joined(run), b[0], b[1], b[2], b[3], img, measure) ?: return false
            lines += rows; rows.forEach { _ -> windows += run[0].window }
            return true
        }
        var from = 0
        while (from < loose.size) {
            var to = from + 1
            while (to < loose.size && continues(loose[to - 1], loose[to])) to++
            // A list's bullet stands on the row too, but outside the paragraph.
            while (to - from > 1 && loose[from].text.none { it.isLetterOrDigit() } && put(loose.subList(from, from + 1))) from++
            val run = loose.subList(from, to)
            // Alone it can only be found where no other text stands in its box.
            if (!put(run)) for (one in run) if (run.size == 1 || run.any { it !== one && shared(it.box, one.box) } || !put(listOf(one))) left += one.box
            from = to
        }
        return Placed(lines, windows, left)
    }

    /** The texts of [run] as one. A page may keep the space between two links to itself: only their boxes tell of it. */
    private fun joined(run: List<LooseText>) = buildString {
        for ((i, t) in run.withIndex()) {
            if (i > 0 && lastOrNull()?.isWhitespace() == false && t.text.firstOrNull()?.isWhitespace() == false) {
                val a = run[i - 1].box; val b = t.box
                val high = minOf(a[3] - a[1], b[3] - b[1])
                if (maxOf(a[3] - a[1], b[3] - b[1]) < high * ONE_ROW && b[0] - a[2] > high * SPACE) append(' ')
            }
            append(t.text)
        }
    }

    /** Whether [a] stands inside [b]: more than the edges of their letters touch. */
    private fun shared(a: FloatArray, b: FloatArray): Boolean {
        val high = minOf(a[3] - a[1], b[3] - b[1])
        return minOf(a[2], b[2]) - maxOf(a[0], b[0]) > high * NEXT && minOf(a[3], b[3]) - maxOf(a[1], b[1]) > high * NEXT
    }

    /** Whether [b] goes on where [a] ends: beside it, or inside the rows they share. */
    private fun continues(a: LooseText, b: LooseText): Boolean {
        if (a.window != b.window) return false
        val p = a.box; val q = b.box
        val low = minOf(p[3] - p[1], q[3] - q[1])
        if (minOf(p[3], q[3]) - maxOf(p[1], q[1]) < low * NEXT || q[3] < p[3] - low * RAISED) return false
        val apart = maxOf(p[0], q[0]) - minOf(p[2], q[2])
        return apart < low * NEXT || a.text.none { it.isLetterOrDigit() } && apart < low
    }

    /**
     * [text] in the rows it is written in inside the box, or null when what is written there does
     * not look like this text. [measure] gives a text's width in a font of size 1.
     */
    fun place(text: String, l: Float, t: Float, r: Float, b: Float, img: ArgbImage, measure: (String) -> Float): List<TextLine>? {
        val clean = text.trim()
        val rtl = clean.any(::isRtl)
        // Which way the words of a row run is only certain when they all run the same way.
        if (clean.isEmpty() || rtl && clean.any { it.isLetterOrDigit() && !isRtl(it) }) return null
        val ink = Ink.of(img, l, t, r, b)?.takeIf { it.plain } ?: return null
        val bands = ink.bands()
        if (bands.isEmpty()) return null
        // Ink on the edge of the box goes on outside it: the text is cut off there.
        if (bands.first().top == ink.top && ink.top > 0 || bands.last().bottom == ink.top + ink.height) return null
        val pieces = pieces(clean, measure)
        if (pieces.size < bands.size) return null
        val rows = rows(pieces, bands, ink, measure(" ")) ?: return null
        val size = rows.map { it.band.width / it.width }.sorted()[rows.size / 2]
        for ((i, row) in rows.withIndex()) {
            val off = abs(row.width * size / row.band.width - 1)
            if (off > if (row.words != null) LOOSE else STRICT) return null
            if (row.band.height.toFloat() !in size * LOWEST..size * HIGHEST) return null
            if (i > 0 && (row.band.top + row.band.bottom - rows[i - 1].band.top - rows[i - 1].band.bottom) / 2f !in size * CLOSEST..size * FARTHEST) return null
        }
        // Without other rows to compare with, the words and the letters' height have to fit.
        if (rows.size == 1 && !fits(rows[0], rtl, size, ink, measure)) return null
        return rows.mapIndexed { i, row -> line(row, rtl, size, i, rows.size, t, b, measure) }
    }

    /** Whether [row] alone looks like its text: as many words, each as wide, and letters as high as they should be. */
    private fun fits(row: Row, rtl: Boolean, size: Float, ink: Ink, measure: (String) -> Float): Boolean {
        val places = row.words ?: return false
        val words = row.text.split(SPACES)
        val more = ink.gaps(row.band).map { it[1] }.sortedDescending().getOrNull(words.size - 1) ?: 0
        if (row.text.all { it.code < LATIN }) {
            if (more > row.band.height * ONE_WORD) return false
            val high = (if (row.text.any { it.isUpperCase() || it.isDigit() || it in "bdfhklt!?()[]/" }) TALL else SMALL) + if (row.text.any { it in "gjpqy()[]/," }) BELOW else 0f
            if (row.text.any { it.isLetterOrDigit() } && row.band.height / size !in high * (1 - UNSURE)..high * (1 + UNSURE)) return false
        }
        return words.size == 1 || (if (rtl) places.reversed() else places).zip(words).all { (at, word) ->
            abs(at[1] - at[0] - measure(word) * size) < size * WORD_OFF + measure(word) * size * UNSURE
        }
    }

    /** Whether the letters of [line] are on the picture at the places the app gave. */
    fun shows(line: TextLine, img: ArgbImage): Boolean {
        val b = line.quad.bounds()
        val ink = Ink.of(img, b[0], b[1], b[2], b[3]) ?: return false
        if (!ink.plain) return true // a photo behind it: no telling
        val rows = ink.letters()
        if (rows.isEmpty()) return false
        if (line.charPos.size != line.text.length) return true
        var words = 0; var inked = 0; var gaps = 0; var blank = 0
        val half = 0.5f / line.text.length
        var from = -1
        for (i in 0..line.text.length) {
            val space = i == line.text.length || line.text[i].isWhitespace()
            if (!space && from < 0) from = i
            if (space && from >= 0) {
                val a = minOf(line.charPos[from], line.charPos[i - 1]) - half; val z = maxOf(line.charPos[from], line.charPos[i - 1]) + half
                words++; if (columns(ink, rows, b, a, z)) inked++
                from = -1
                if (i < line.text.lastIndex) { gaps++; if (!inked(ink, rows, (b[0] + line.charPos[i] * (b[2] - b[0])).toInt())) blank++ }
            }
        }
        return inked * 2 >= words && blank * 3 >= gaps
    }

    private fun columns(ink: Ink, rows: List<IntRange>, b: FloatArray, a: Float, z: Float): Boolean {
        val w = b[2] - b[0]
        return ((b[0] + a * w).toInt()..(b[0] + z * w).toInt()).any { inked(ink, rows, it) }
    }

    private fun inked(ink: Ink, rows: List<IntRange>, x: Int) = rows.any { ink.column(x, it.first, it.last + 1) }

    /** What is not broken between two rows. [width] is up to its last letter, [full] with the space after it. */
    private class Piece(val text: String, val width: Float, val full: Float, val ends: Boolean)

    private class Row(val text: String, val width: Float, val band: Ink.Band, val words: List<IntArray>?)

    private fun pieces(text: String, measure: (String) -> Float): List<Piece> {
        val at = BreakIterator.getLineInstance().apply { setText(text) }
        val out = ArrayList<Piece>()
        var from = at.first(); var to = at.next()
        while (to != BreakIterator.DONE) {
            val part = text.substring(from, to); val word = part.trimEnd()
            val ends = part.any { it == '\n' }
            if (word.isNotEmpty()) out += Piece(part.trimEnd('\n', '\r'), measure(word), measure(part.trimEnd('\n', '\r')), ends)
            from = to; to = at.next()
        }
        return out
    }

    /** Which pieces stand in which row: the ones that come nearest to its width. */
    private fun rows(pieces: List<Piece>, bands: List<Ink.Band>, ink: Ink, space: Float): List<Row>? {
        val all = pieces.sumOf { it.full.toDouble() } - (bands.size - 1) * space
        val size = bands.sumOf { it.width } / all.toFloat()
        val out = ArrayList<Row>()
        var from = 0
        for ((n, band) in bands.withIndex()) {
            val last = pieces.size - (bands.size - 1 - n) // a piece at least for each row after it
            if (from >= last) return null
            val gaps = ink.gaps(band).sortedByDescending { it[1] }
            fun row(to: Int): Row {
                val text = (from until to).joinToString("") { pieces[it].text }.trimEnd()
                val width = (from until to - 1).fold(0f) { s, i -> s + pieces[i].full } + pieces[to - 1].width
                return Row(text, width, band, words(text, band, gaps, size))
            }
            val end = if (n == bands.lastIndex) pieces.size else {
                var best = from + 1; var least = Float.MAX_VALUE; var before = 0f
                for (to in from + 1..last) {
                    val off = abs((before + pieces[to - 1].width) * size - band.width)
                    // Of two that are about as wide, the one with its spaces in the right places.
                    val cost = off + if (off < size * 2 && row(to).words == null) size * 2 else 0f
                    if (cost < least) { least = cost; best = to }
                    if (pieces[to - 1].ends || (before - space) * size > band.width + size * 2) break
                    before += pieces[to - 1].full
                }
                best
            }
            out += row(end)
            from = end
        }
        return out
    }

    /** The place of each word of [text] in [band], by the widest of its [gaps], which come first; null when they are not that many. */
    private fun words(text: String, band: Ink.Band, gaps: List<IntArray>, size: Float): List<IntArray>? {
        val count = text.split(SPACES).size
        if (count == 1) return listOf(intArrayOf(band.left, band.right))
        if (gaps.size < count - 1 || gaps[count - 2][1] < size * SPACE) return null
        if (gaps.size >= count && gaps[count - 2][1] < gaps[count - 1][1] * WIDER) return null
        var from = band.left
        return gaps.take(count - 1).sortedBy { it[0] }.map { g -> intArrayOf(from, g[0]).also { from = g[0] + g[1] } } + listOf(intArrayOf(from, band.right))
    }

    private fun line(row: Row, rtl: Boolean, size: Float, n: Int, of: Int, t: Float, b: Float, measure: (String) -> Float): TextLine {
        val band = row.band; val w = band.width.toFloat()
        val pos = FloatArray(row.text.length)
        val words = row.words?.let { if (rtl) it.reversed() else it }
        var word = 0; var i = 0
        while (i < row.text.length) {
            if (row.text[i].isWhitespace()) { i++; continue }
            var end = i; while (end < row.text.length && !row.text[end].isWhitespace()) end++
            val text = row.text.substring(i, end); val wide = measure(text).coerceAtLeast(1e-6f)
            val place = words?.get(word)
            val from: Float; val to: Float
            if (place != null) { from = (place[0] - band.left) / w; to = (place[1] - band.left) / w }
            else {
                val a = measure(row.text.substring(0, i)) / row.width; val z = a + wide / row.width
                from = if (rtl) 1 - z else a; to = if (rtl) 1 - a else z
            }
            for (k in text.indices) {
                val mid = (measure(text.substring(0, k)) + measure(text.substring(0, k + 1))) / 2 / wide
                pos[i + k] = (from + (to - from) * (if (rtl) 1 - mid else mid)).coerceIn(0f, 1f)
            }
            i = end; word++
        }
        for (k in pos.indices) if (row.text[k].isWhitespace()) pos[k] = (pos[k - 1] + (k + 1 until pos.size).first { !row.text[it].isWhitespace() }.let { pos[it] }) / 2
        // The rows share the box equally, whatever letters they have; a box with other things in it does not tell.
        val cell = (b - t) / of; val middle = (band.top + band.bottom) / 2f; val own = t + (n + 0.5f) * cell
        val at = if (cell in size..size * FARTHEST && abs(middle - own) < size / 3) own else middle
        val half = size * ROW_HEIGHT / 2
        val l = band.left.toFloat(); val r = band.right.toFloat(); val top = maxOf(t, at - half); val bottom = minOf(b, at + half)
        return TextLine(row.text, Quad(floatArrayOf(l, r, r, l), floatArrayOf(top, top, bottom, bottom)), 1f, pos)
    }

    private fun isRtl(c: Char) = Character.getDirectionality(c).let { it == Character.DIRECTIONALITY_RIGHT_TO_LEFT || it == Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC }
}
