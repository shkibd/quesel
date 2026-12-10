package org.quesel.core.verify.overlay

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.quesel.core.ocr.Fixtures
import org.quesel.core.ocr.Models
import org.quesel.core.ocr.Quad
import org.quesel.core.ocr.TextBlock
import org.quesel.core.ocr.TextLayout
import org.quesel.core.ocr.TextLine

/**
 * Real-page check of the merged reading order and block grouping. The fixture `pl_wiki.png` is a
 * Wikipedia infobox with two columns, the kind of page where a row-wise order would differ from
 * the base top-then-left order. The merged [TextLayout] must return exactly the base line order
 * and the base blocks on this real OCR output, not just on synthetic boxes.
 */
class RealPageOrderTest {

    private fun baseOrder(lines: List<TextLine>): List<TextLine> {
        if (lines.size < 2) return lines
        return lines.sortedWith(compareBy({ it.quad.bounds()[1] }, { it.quad.bounds()[0] }))
    }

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

    private class MutableBlock {
        val lines = ArrayList<TextLine>()
        fun append(l: TextLine) { lines.add(l) }
        fun lastQuad(): Quad = lines.last().quad
        fun closedQuote(): Boolean {
            val first = lines[0].text.trimStart()
            val last = lines.last().text.trimEnd().trimEnd('.', ',', '!', '?', ':', ';', '…')
            return first.isNotEmpty() && first[0] in "\"„“«‘'‚" && last.length > 1 && last.last() in "\"”“»’'"
        }
    }

    private val BULLET = Regex("""^\s*([•·▪◦‣*–—-]|\d{1,2}[.)])\s""")

    private fun baseGroupBlocks(lines: List<TextLine>): List<TextBlock> {
        if (lines.isEmpty()) return emptyList()
        val blocks = ArrayList<MutableBlock>()
        for (line in baseOrder(lines)) {
            var target: MutableBlock? = null
            for (i in blocks.indices.reversed()) {
                if (!blocks[i].closedQuote() && canFollow(blocks[i].lastQuad(), line.quad, BULLET.containsMatchIn(blocks[i].lines.last().text))) { target = blocks[i]; break }
            }
            if (target == null) { target = MutableBlock(); blocks.add(target) }
            target.append(line)
        }
        return blocks.map { TextBlock(baseInRows(it.lines)) }
    }

    private fun canFollow(last: Quad, next: Quad, bulleted: Boolean): Boolean {
        if (abs(last.angle() - next.angle()) > 0.14f) return false
        val theta = if (abs(last.angle()) < TextBlock.UPRIGHT) 0f else last.angle()
        val a = last.boundsIn(theta)
        val b = next.boundsIn(theta)
        val ha = a[3] - a[1]
        val hb = b[3] - b[1]
        if (ha <= 0f || hb <= 0f) return false
        val maxH = max(ha, hb)
        val minH = min(ha, hb)
        if (maxH / minH > 1.45f) return false
        if (theta != 0f && abs((b[1] + b[3]) / 2 - (a[1] + a[3]) / 2) < 0.5f * minH) {
            val hGap = max(b[0] - a[2], a[0] - b[2])
            return hGap < maxH * 1.2f
        }
        if (b[1] - a[3] > maxH * 0.75f) return false
        // Added with the live rule (2026-12-10): a new row that overlaps must share an edge or a
        // centre with the last line, or follow a list item's bullet.
        if (min(a[2], b[2]) - max(a[0], b[0]) > 0f) {
            if ((b[1] + b[3]) / 2 <= a[3]) return true
            val tolerance = max(8.0f, 0.5f * minH)
            return b[0] <= a[0] + tolerance || abs(b[2] - a[2]) <= tolerance ||
                abs((b[0] + b[2]) - (a[0] + a[2])) / 2 <= tolerance || bulleted
        }
        return abs(b[0] - a[0]) <= max(8.0f, max(a[2] - a[0], b[2] - b[0]) * 0.15f)
    }

    @Test
    fun realInfoboxPageKeepsTheBaseLineAndBlockOrder() {
        assumeTrue("OCR fixtures are not available", Models.available)
        assumeTrue("pl_wiki.png is not available", Fixtures.file("ocr/images/pl_wiki.png").isFile)
        val lines = Models.run(Fixtures.loadImage("ocr/images/pl_wiki.png"))
        val base = baseOrder(lines).map { it.text }
        val live = TextLayout.readingOrder(lines).map { it.text }
        // Same lines, same order: the merge must not re-order the infobox.
        assertEquals("the line set must not change", base.sorted(), live.sorted())
        assertEquals("the real-page reading order changed", base, live)

        val baseBlocks = baseGroupBlocks(lines).map { b -> b.lines.map { it.text } }
        val liveBlocks = TextLayout.groupBlocks(lines).map { b -> b.lines.map { it.text } }
        assertEquals("the real-page block order changed", baseBlocks, liveBlocks)
        println("PL_WIKI order=$live")
        println("PL_WIKI blocks=$liveBlocks")
    }
}
