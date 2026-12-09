package org.quesel.core.verify.overlay

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import org.junit.Assert.assertEquals
import org.junit.Test
import org.quesel.core.ocr.Quad
import org.quesel.core.ocr.TextBlock
import org.quesel.core.ocr.TextLayout
import org.quesel.core.ocr.TextLine

/**
 * Independent base-compatibility check for the merged OCR reading order and block grouping.
 *
 * The base code had a strict upright top-then-left order for the OCR run, the same order before
 * block grouping, and `inRows` (frame centre, centre-distance rows) inside a block. The merged
 * [TextLayout] must return exactly those orders; the synthetic cases that used to show a
 * difference are now equality assertions. `LocalOcr.rows` is app code and is unchanged from the
 * merge base; it has no core counterpart to compare against.
 */
class ReadingOrderBaseCompatTest {

    // ------------------------------------------------------------------ base copies

    /** Base `PaddleOcr.readingOrder`: strict upright top, then left. */
    private fun baseRunOrder(lines: List<TextLine>): List<TextLine> {
        if (lines.size < 2) return lines
        return lines.sortedWith(compareBy({ it.quad.bounds()[1] }, { it.quad.bounds()[0] }))
    }

    /** Base `PaddleOcr.groupBlocks` with the base orders. */
    private fun baseGroupBlocks(lines: List<TextLine>): List<TextBlock> {
        if (lines.isEmpty()) return emptyList()
        val blocks = ArrayList<MutableBlock>()
        for (line in baseRunOrder(lines)) {
            val target = blocks.lastOrNull { !it.closedQuote() && canFollow(it.lastQuad(), line.quad) }
                ?: MutableBlock().also { blocks.add(it) }
            target.append(line)
        }
        return blocks.map { TextBlock(baseInRows(it.lines)) }
    }

    private class MutableBlock {
        val lines = ArrayList<TextLine>()
        fun append(line: TextLine) { lines.add(line) }
        fun lastQuad(): Quad = lines[lines.size - 1].quad
        fun closedQuote(): Boolean {
            val first = lines[0].text.trimStart()
            val last = lines[lines.size - 1].text.trimEnd().trimEnd('.', ',', '!', '?', ':', ';', '…')
            return first.isNotEmpty() && first[0] in OPEN && last.length > 1 && last[last.length - 1] in CLOSE
        }
    }

    /** Base `PaddleOcr.inRows`: frame angle, centre sort, centre-distance rows. */
    private fun baseInRows(lines: List<TextLine>): List<TextLine> {
        if (lines.size < 2) return lines
        val theta = TextBlock.frameAngle(lines)
        val framed = lines.map { it to it.quad.boundsIn(theta) }.sortedBy { (it.second[1] + it.second[3]) / 2 }
        val rows = ArrayList<MutableList<Pair<TextLine, FloatArray>>>()
        for (f in framed) {
            val b = f.second
            val c = (b[1] + b[3]) / 2
            val h = b[3] - b[1]
            val row = rows.lastOrNull()?.takeIf { r ->
                val rb = r[0].second
                abs((rb[1] + rb[3]) / 2 - c) < 0.5f * minOf(h, rb[3] - rb[1])
            }
            if (row != null) row.add(f) else rows.add(mutableListOf(f))
        }
        return rows.flatMap { r -> r.sortedBy { it.second[0] }.map { it.first } }
    }

    private fun canFollow(last: Quad, next: Quad): Boolean {
        if (abs(last.angle() - next.angle()) > MAX_ANGLE) return false
        val theta = if (abs(last.angle()) < TextBlock.UPRIGHT) 0f else last.angle()
        val a = last.boundsIn(theta)
        val b = next.boundsIn(theta)
        val ha = a[3] - a[1]
        val hb = b[3] - b[1]
        if (ha <= 0f || hb <= 0f) return false
        val maxH = max(ha, hb)
        val minH = min(ha, hb)
        if (maxH / minH > MAX_HEIGHT_RATIO) return false
        if (theta != 0f && abs((b[1] + b[3]) / 2 - (a[1] + a[3]) / 2) < 0.5f * minH) {
            val hGap = max(b[0] - a[2], a[0] - b[2])
            return hGap < maxH * MAX_WORD_GAP
        }
        if (b[1] - a[3] > maxH * MAX_LINE_GAP) return false
        if (min(a[2], b[2]) - max(a[0], b[0]) > 0f) return true
        return abs(b[0] - a[0]) <= max(8.0f, max(a[2] - a[0], b[2] - b[0]) * LEFT_EDGE_TOLERANCE)
    }

    // ------------------------------------------------------------------ helpers

    private fun line(text: String, l: Float, t: Float, r: Float, b: Float) =
        TextLine(text, Quad(floatArrayOf(l, r, r, l), floatArrayOf(t, t, b, b)), 0.99f, FloatArray(0))

    private fun slanted(text: String, x: Float, y: Float, w: Float, h: Float, deg: Double): TextLine {
        val a = Math.toRadians(deg); val c = Math.cos(a).toFloat(); val s = Math.sin(a).toFloat()
        val px = floatArrayOf(0f, w, w, 0f); val py = floatArrayOf(0f, 0f, h, h)
        return TextLine(
            text,
            Quad(FloatArray(4) { x + px[it] * c - py[it] * s }, FloatArray(4) { y + px[it] * s + py[it] * c }),
            0.99f, FloatArray(0),
        )
    }

    private fun ordered(lines: List<TextLine>): List<String> = TextLayout.readingOrder(lines).map { it.text }

    // ------------------------------------------------------------------ OCR run order

    @Test
    fun runOrderIsTheBaseTopThenLeftOrderForSimpleUprightRows() {
        val lines = listOf(
            line("b", 10f, 40f, 100f, 60f),
            line("a", 10f, 10f, 100f, 30f),
            line("c", 150f, 42f, 250f, 62f),
        )
        assertEquals(baseRunOrder(lines).map { it.text }, ordered(lines))
    }

    @Test
    fun runOrderStaysTheBaseTopThenLeftOrderWhenRowsOverlap() {
        // A right-hand column line starts at the very top; the left one starts 5 px lower. The
        // base reads the higher top first, and the merged TextLayout must keep doing that.
        val right = line("right", 200f, 0f, 290f, 20f)
        val left = line("left", 10f, 5f, 100f, 25f)
        assertEquals(listOf("right", "left"), baseRunOrder(listOf(right, left)).map { it.text })
        assertEquals(listOf("right", "left"), ordered(listOf(right, left)))
    }

    @Test
    fun runOrderStaysTheBaseTopThenLeftOrderForOneSlantedRow() {
        val a = Math.toRadians(-12.0)
        val left = slanted("left", 100f, 500f, 200f, 40f, -12.0)
        val right = slanted("right", 100f + 220f * Math.cos(a).toFloat(), 500f + 220f * Math.sin(a).toFloat(), 200f, 40f, -12.0)
        // The raised right piece has the higher top: the base reads it first and the merged
        // TextLayout does too.
        assertEquals(listOf("right", "left"), baseRunOrder(listOf(left, right)).map { it.text })
        assertEquals(listOf("right", "left"), ordered(listOf(right, left)))
    }

    // ------------------------------------------------------------------ groupBlocks

    @Test
    fun groupBlocksKeepsTheBaseResultForOneUprightColumn() {
        val lines = listOf(
            line("first line", 10f, 10f, 300f, 30f),
            line("second line", 10f, 36f, 290f, 56f),
            line("next paragraph", 10f, 100f, 250f, 120f),
        )
        assertEquals(baseGroupBlocks(lines).map { it.text }, TextLayout.groupBlocks(lines).map { it.text })
        assertEquals(baseGroupBlocks(lines).map { b -> b.lines.map { it.text } },
            TextLayout.groupBlocks(lines).map { b -> b.lines.map { it.text } })
    }

    @Test
    fun groupBlocksKeepsTheBaseTwoColumnOrder() {
        val right1 = line("right one", 200f, 0f, 290f, 20f)
        val left1 = line("left one", 10f, 5f, 100f, 25f)
        val left2 = line("left two", 10f, 30f, 100f, 50f)
        val right2 = line("right two", 200f, 35f, 290f, 55f)
        val input = listOf(right1, left1, left2, right2)

        assertEquals(listOf(listOf("right one", "right two"), listOf("left one", "left two")),
            baseGroupBlocks(input).map { b -> b.lines.map { it.text } })
        assertEquals(baseGroupBlocks(input).map { b -> b.lines.map { it.text } },
            TextLayout.groupBlocks(input).map { b -> b.lines.map { it.text } })
    }

    @Test
    fun slantedBlockLineOrderStaysTheBaseInRowsOrder() {
        val a = slanted("a", 20.27f, 182.71f, 115.73f, 22.20f, -12.0)
        val b = slanted("b", 29.66f, 171.72f, 213.74f, 17.61f, -12.0)
        assertEquals(listOf(listOf("b", "a")), baseGroupBlocks(listOf(a, b)).map { block -> block.lines.map { it.text } })
        assertEquals(listOf(listOf("b", "a")), TextLayout.groupBlocks(listOf(a, b)).map { block -> block.lines.map { it.text } })
    }

    @Test
    fun emptyAndSingleLineBlocksAreUnchanged() {
        assertEquals(emptyList<TextBlock>(), TextLayout.groupBlocks(emptyList()))
        val one = listOf(line("only", 10f, 10f, 100f, 30f))
        assertEquals(baseGroupBlocks(one).map { it.text }, TextLayout.groupBlocks(one).map { it.text })
        assertEquals(baseRunOrder(one).map { it.text }, ordered(one))
    }

    private companion object {
        const val MAX_HEIGHT_RATIO = 1.45f
        const val MAX_LINE_GAP = 0.75f
        const val LEFT_EDGE_TOLERANCE = 0.15f
        const val MAX_WORD_GAP = 1.2f
        const val MAX_ANGLE = 0.14f
        const val OPEN = "\"„“«‘'‚"
        const val CLOSE = "\"”“»’'"
    }
}
