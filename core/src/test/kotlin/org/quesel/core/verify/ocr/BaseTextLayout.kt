package org.quesel.core.verify.ocr

import org.quesel.core.ocr.Quad
import org.quesel.core.ocr.TextBlock
import org.quesel.core.ocr.TextLine
import org.quesel.core.ocr.TurnedBox
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** The pre-refactor reading order and paragraph grouping from `PaddleOcr.kt` at 17d54e6. */
object BaseTextLayout {
    /** Lines are ordered top to bottom, then left to right. */
    fun readingOrder(lines: List<TextLine>): List<TextLine> {
        if (lines.size < 2) return lines
        val keyed = ArrayList<PositionedLine>(lines.size)
        for (line in lines) {
            val bounds = line.quad.bounds()
            keyed.add(PositionedLine(line, bounds[1], bounds[0]))
        }
        keyed.sortWith(compareBy<PositionedLine> { it.top }.thenBy { it.left })
        return keyed.map { it.line }
    }

    fun groupBlocks(lines: List<TextLine>): List<TextBlock> {
        if (lines.isEmpty()) return emptyList()
        val ordered = if (lines.size < 2) {
            lines
        } else {
            val keyed = ArrayList<PositionedLine>(lines.size)
            for (line in lines) {
                val bounds = line.quad.bounds()
                keyed.add(PositionedLine(line, bounds[1], bounds[0]))
            }
            keyed.sortWith(compareBy<PositionedLine> { it.top }.thenBy { it.left })
            keyed.map { it.line }
        }
        val blocks = ArrayList<MutableBlock>()
        for (line in ordered) {
            val nextAngle = line.quad.angle()
            val nextBounds0 = line.quad.bounds()
            val target = blocks.lastOrNull {
                !it.closedQuote() && canFollow(it.lastAngle, it.lastBounds, it.lastBulleted, line.quad, nextAngle, nextBounds0)
            } ?: MutableBlock().also { blocks.add(it) }
            target.append(line)
        }
        return blocks.map { TextBlock(inRows(it.lines)) }
    }

    private class MutableBlock {
        val lines = ArrayList<TextLine>()
        private var closed = false
        var lastAngle = 0f; private set
        var lastBounds = FloatArray(0); private set
        var lastBulleted = false; private set

        fun append(line: TextLine) {
            lines.add(line); closed = computeClosedQuote()
            lastBulleted = BULLET.containsMatchIn(line.text)
            val quad = line.quad; lastAngle = quad.angle()
            lastBounds = quad.boundsIn(if (abs(lastAngle) < TextBlock.UPRIGHT) 0f else lastAngle)
        }

        fun closedQuote(): Boolean = closed

        private fun computeClosedQuote(): Boolean {
            val first = lines[0].text.trimStart()
            val last = lines[lines.size - 1].text.trimEnd().trimEnd('.', ',', '!', '?', ':', ';', '…')
            return first.isNotEmpty() && first[0] in OPEN_QUOTES && last.length > 1 && last[last.length - 1] in CLOSE_QUOTES
        }
    }

    private fun canFollow(
        lastAngle: Float, lastBounds: FloatArray, bulleted: Boolean, nextQuad: Quad, nextAngle: Float, nextBounds0: FloatArray,
    ): Boolean {
        if (abs(lastAngle - nextAngle) > MAX_ANGLE_DIFFERENCE) return false
        val theta = if (abs(lastAngle) < TextBlock.UPRIGHT) 0f else lastAngle
        val last = lastBounds
        val next = if (theta == 0f) nextBounds0 else nextQuad.boundsIn(theta)
        val lastHeight = last[3] - last[1]
        val nextHeight = next[3] - next[1]
        if (lastHeight <= 0.0f || nextHeight <= 0.0f) return false
        val maxHeight = max(lastHeight, nextHeight)
        val minHeight = min(lastHeight, nextHeight)
        if (maxHeight / minHeight > MAX_HEIGHT_RATIO) return false
        if (theta != 0f && abs((next[1] + next[3]) / 2 - (last[1] + last[3]) / 2) < 0.5f * minHeight) {
            val hGap = max(next[0] - last[2], last[0] - next[2])
            return hGap < maxHeight * MAX_WORD_GAP
        }
        val gap = next[1] - last[3]
        if (gap > maxHeight * MAX_LINE_GAP) return false
        val overlap = min(last[2], next[2]) - max(last[0], next[0])
        // Added with the live rule (2026-12-10): a new row that overlaps must share an edge or a
        // centre with the last line, or follow a list item's bullet.
        if (overlap > 0.0f) {
            if ((next[1] + next[3]) / 2 <= last[3]) return true
            val tolerance = max(8.0f, 0.5f * minHeight)
            return next[0] <= last[0] + tolerance || abs(next[2] - last[2]) <= tolerance ||
                abs((next[0] + next[2]) - (last[0] + last[2])) / 2 <= tolerance || bulleted
        }
        val lastWidth = last[2] - last[0]
        val nextWidth = next[2] - next[0]
        val leftDifference = abs(next[0] - last[0])
        return leftDifference <= max(8.0f, max(lastWidth, nextWidth) * LEFT_EDGE_TOLERANCE)
    }

    private fun inRows(lines: List<TextLine>): List<TextLine> {
        if (lines.size < 2) return lines
        val theta = frameAngle(lines)
        val framed = lines.map { it to it.quad.boundsIn(theta) }.sortedBy { (it.second[1] + it.second[3]) / 2 }
        val rows = ArrayList<MutableList<Pair<TextLine, FloatArray>>>()
        for (f in framed) {
            val b = f.second; val c = (b[1] + b[3]) / 2; val h = b[3] - b[1]
            val row = rows.lastOrNull()?.takeIf { r ->
                val rb = r[0].second; abs((rb[1] + rb[3]) / 2 - c) < 0.5f * min(h, rb[3] - rb[1])
            }
            if (row != null) row.add(f) else rows.add(mutableListOf(f))
        }
        return rows.flatMap { r -> r.sortedBy { it.second[0] }.map { it.first } }
    }

    /** The pre-refactor `TextBlock.box` over a frozen median-angle frame, for the angle comparison. */
    fun oldBox(lines: List<TextLine>): TurnedBox {
        if (lines.isEmpty()) return TurnedBox(0f, 0f, 0f, 0f, 0f)
        val theta = frameAngle(lines)
        var l = Float.MAX_VALUE; var t = Float.MAX_VALUE; var r = -Float.MAX_VALUE; var b = -Float.MAX_VALUE
        for (line in lines) {
            val q = line.quad.boundsIn(theta)
            if (q[0] < l) l = q[0]; if (q[1] < t) t = q[1]; if (q[2] > r) r = q[2]; if (q[3] > b) b = q[3]
        }
        val mx = (l + r) / 2; val my = (t + b) / 2
        val c = kotlin.math.cos(theta); val s = kotlin.math.sin(theta)
        return TurnedBox(mx * c - my * s, mx * s + my * c, r - l, b - t, theta)
    }

    private fun frameAngle(lines: List<TextLine>): Float {
        if (lines.isEmpty()) return 0f
        val angles = FloatArray(lines.size) { lines[it].quad.angle() }
        angles.sort()
        val median = angles[angles.size / 2]
        return if (abs(median) < TextBlock.UPRIGHT) 0f else median
    }

    private data class PositionedLine(val line: TextLine, val top: Float, val left: Float)

    private const val MAX_HEIGHT_RATIO = 1.45f
    private const val MAX_LINE_GAP = 0.75f
    private const val LEFT_EDGE_TOLERANCE = 0.15f
    private const val MAX_WORD_GAP = 1.2f
    private val BULLET = Regex("""^\s*([•·▪◦‣*–—-]|\d{1,2}[.)])\s""")
    private const val MAX_ANGLE_DIFFERENCE = 0.14f
    private const val OPEN_QUOTES = "\"„“«‘'‚"
    private const val CLOSE_QUOTES = "\"”“»’'"
}
