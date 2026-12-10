package org.quesel.core.ocr

import java.util.Random
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Keeps a copy of the pre-optimisation LineMerge.merge and TextLayout.groupBlocks and compares
 * them with the live implementations on random inputs. The optimisations there must not change a
 * single line, block or coordinate.
 */
class LineMergeReferenceTest {
    // ---------------------------------------------------------------------------------------
    // The reference implementations, copied verbatim from the old code.
    // ---------------------------------------------------------------------------------------

    private object OldLineMerge {
        private const val MAX_GAP = 0.95f
        private const val MAX_HEIGHT_RATIO = 1.35f
        private const val MAX_CENTRE_SHIFT = 0.3f

        fun merge(lines: List<TextLine>): List<TextLine> {
            if (lines.size < 2) return lines
            val (upright, slanted) = lines.partition { upright(it.quad) }
            val sorted = upright.sortedBy { it.quad.bounds()[0] }.toMutableList()
            val all = upright.map { it.quad.bounds() }
            val out = ArrayList<TextLine>(lines.size)
            while (sorted.isNotEmpty()) {
                var cur = sorted.removeAt(0)
                var i = 0
                while (i < sorted.size) {
                    val next = sorted[i]
                    if (joinable(cur, next, all)) { cur = join(cur, next); sorted.removeAt(i); i = 0 } else i++
                }
                out += cur
            }
            out += slanted
            return out
        }

        private fun joinable(a: TextLine, b: TextLine, all: List<FloatArray>): Boolean {
            val p = a.quad.bounds(); val q = b.quad.bounds()
            val ha = p[3] - p[1]; val hb = q[3] - q[1]
            if (ha <= 0f || hb <= 0f) return false
            val h = min(ha, hb)
            if (max(ha, hb) / h > MAX_HEIGHT_RATIO) return false
            if (abs((p[1] + p[3]) / 2 - (q[1] + q[3]) / 2) > MAX_CENTRE_SHIFT * h) return false
            val gap = q[0] - p[2]
            return gap > -0.6f * h && gap < MAX_GAP * h && !corridor(p, q, h, all)
        }

        private fun corridor(p: FloatArray, q: FloatArray, h: Float, all: List<FloatArray>): Boolean {
            if (all.size < 4) return false
            val yc = ((p[1] + p[3]) / 2 + (q[1] + q[3]) / 2) / 2
            val band = all.filter { abs((it[1] + it[3]) / 2 - yc) <= 2.5f * h }
            if (band.size < 4) return false
            val left = max(0, p[2].toInt()); val right = q[0].toInt()
            if (right <= left) return false
            var run = 0; var best = 0
            for (x in left until right) {
                if (band.count { x >= it[0].toInt() && x <= it[2].toInt() } <= 1) { run++; best = max(best, run) } else run = 0
            }
            return best >= max(4f, 0.2f * h)
        }

        private fun join(a: TextLine, bIn: TextLine): TextLine {
            val p = a.quad.bounds(); val q = bIn.quad.bounds()
            var b = bIn
            if (q[0] < p[2] && a.text.isNotEmpty() && b.text.isNotEmpty()) {
                var k = minOf(4, a.text.length, b.text.length)
                while (k > 0 && !a.text.endsWith(b.text.substring(0, k))) k--
                var strip = k
                while (strip < b.text.length && !b.text[strip].isLetterOrDigit() && b.text[strip] in " \t•·.,;:!|'\"-–—()[]") strip++
                if (strip > 0) b = TextLine(b.text.substring(strip), b.quad, b.confidence, b.charPos.copyOfRange(minOf(strip, b.charPos.size), b.charPos.size))
                if (b.text.isEmpty()) return a
            }
            val l = min(p[0], q[0]); val t = min(p[1], q[1]); val r = max(p[2], q[2]); val bt = max(p[3], q[3])
            val w = r - l
            val pos = FloatArray(a.text.length + 1 + b.text.length)
            var k = 0
            for (i in a.text.indices) pos[k++] = (p[0] + a.charPos.getOrElse(i) { 0.5f } * (p[2] - p[0]) - l) / w
            pos[k++] = ((p[2] + q[0]) / 2 - l) / w
            for (i in b.text.indices) pos[k++] = (q[0] + b.charPos.getOrElse(i) { 0.5f } * (q[2] - q[0]) - l) / w
            val na = a.text.length.toFloat(); val nb = b.text.length.toFloat()
            val conf = if (na + nb > 0) (a.confidence * na + b.confidence * nb) / (na + nb) else min(a.confidence, b.confidence)
            return TextLine(a.text + " " + b.text, Quad(floatArrayOf(l, r, r, l), floatArrayOf(t, t, bt, bt)), conf, pos)
        }

        private fun upright(q: Quad): Boolean {
            val dx = q.xs[1] - q.xs[0]; val dy = q.ys[1] - q.ys[0]
            return dx > 0 && abs(dy) <= 0.1f * dx
        }
    }

    private object OldGroupBlocks {
        private const val MAX_HEIGHT_RATIO = 1.45f
        private const val MAX_LINE_GAP = 0.75f
        private const val LEFT_EDGE_TOLERANCE = 0.15f
        private const val MAX_WORD_GAP = 1.2f
        private val BULLET = Regex("""^\s*([•·▪◦‣*–—-]|\d{1,2}[.)])\s""")
        private const val MAX_ANGLE_DIFFERENCE = 0.14f
        private const val OPEN_QUOTES = "\"„“«‘'‚"
        private const val CLOSE_QUOTES = "\"”“»’'"
        /** The old upright threshold, frozen here: the live [TextBlock.UPRIGHT] must not leak in. */
        private const val UPRIGHT = 0.05f

        private data class PositionedLine(val line: TextLine, val top: Float, val left: Float)

        private class MutableBlock {
            val lines = ArrayList<TextLine>()
            fun append(line: TextLine) { lines.add(line) }
            fun lastQuad(): Quad = lines[lines.size - 1].quad
            fun closedQuote(): Boolean {
                val first = lines[0].text.trimStart()
                val last = lines[lines.size - 1].text.trimEnd().trimEnd('.', ',', '!', '?', ':', ';', '…')
                return first.isNotEmpty() && first[0] in OPEN_QUOTES && last.length > 1 && last[last.length - 1] in CLOSE_QUOTES
            }
        }

        private fun canFollow(lastQuad: Quad, nextQuad: Quad, bulleted: Boolean): Boolean {
            val a = lastQuad.angle()
            if (abs(a - nextQuad.angle()) > MAX_ANGLE_DIFFERENCE) return false
            val theta = if (abs(a) < UPRIGHT) 0f else a
            val last = lastQuad.boundsIn(theta)
            val next = nextQuad.boundsIn(theta)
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

        /** The old frame angle: median line angle, upright within [UPRIGHT]. Frozen, not the live code. */
        private fun oldFrameAngle(lines: List<TextLine>): Float {
            if (lines.isEmpty()) return 0f
            val angles = FloatArray(lines.size) { lines[it].quad.angle() }
            angles.sort()
            val median = angles[angles.size / 2]
            return if (abs(median) < UPRIGHT) 0f else median
        }

        /** The old [TextBlock.box] computation over [oldFrameAngle], frozen for the comparison. */
        fun oldBox(lines: List<TextLine>): TurnedBox {
            if (lines.isEmpty()) return TurnedBox(0f, 0f, 0f, 0f, 0f)
            val theta = oldFrameAngle(lines)
            var l = Float.MAX_VALUE; var t = Float.MAX_VALUE; var r = -Float.MAX_VALUE; var b = -Float.MAX_VALUE
            for (line in lines) {
                val q = line.quad.boundsIn(theta)
                if (q[0] < l) l = q[0]; if (q[1] < t) t = q[1]; if (q[2] > r) r = q[2]; if (q[3] > b) b = q[3]
            }
            val mx = (l + r) / 2; val my = (t + b) / 2
            val c = kotlin.math.cos(theta); val s = kotlin.math.sin(theta)
            return TurnedBox(mx * c - my * s, mx * s + my * c, r - l, b - t, theta)
        }

        private fun inRows(lines: List<TextLine>): List<TextLine> {
            if (lines.size < 2) return lines
            val theta = oldFrameAngle(lines)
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
                var target: MutableBlock? = null
                for (i in blocks.indices.reversed()) {
                    if (!blocks[i].closedQuote() && canFollow(blocks[i].lastQuad(), line.quad, BULLET.containsMatchIn(blocks[i].lines.last().text))) {
                        target = blocks[i]
                        break
                    }
                }
                if (target == null) {
                    target = MutableBlock()
                    blocks.add(target)
                }
                target.append(line)
            }
            return blocks.map { TextBlock(inRows(it.lines)) }
        }
    }

    // ---------------------------------------------------------------------------------------
    // Random inputs and comparison.
    // ---------------------------------------------------------------------------------------

    private val letters = "aAbBcC 123.,-•„”“\"'АБВабвąćęłńóśźżéü".toCharArray()

    private fun randomText(random: Random, max: Int): String =
        String(CharArray(random.nextInt(max + 1)) { letters[random.nextInt(letters.size)] })

    private fun randomCharPos(random: Random, text: String): FloatArray =
        FloatArray(text.length) { i -> (i + random.nextFloat() * 0.8f) / max(1, text.length) }

    private fun line(random: Random): TextLine {
        val text = randomText(random, 14)
        return if (random.nextInt(4) == 0) {
            // Slanted: a rectangle turned by a random angle, sometimes inverted or degenerate.
            val w = random.nextFloat() * 160f + 2f
            val h = random.nextFloat() * 24f + 1f
            val x = random.nextFloat() * 320f
            val y = random.nextFloat() * 400f
            val a = Math.toRadians(random.nextDouble() * 40 - 20)
            val c = Math.cos(a).toFloat(); val s = Math.sin(a).toFloat()
            val px = floatArrayOf(0f, w, w, 0f); val py = floatArrayOf(0f, 0f, h, h)
            TextLine(text, Quad(FloatArray(4) { x + px[it] * c - py[it] * s }, FloatArray(4) { y + px[it] * s + py[it] * c }),
                random.nextFloat(), randomCharPos(random, text))
        } else {
            val x = random.nextFloat() * 300f
            val y = random.nextFloat() * 380f
            val w = random.nextFloat() * 160f + 2f
            val h = random.nextFloat() * 24f + 1f
            TextLine(text, Quad(floatArrayOf(x, x + w, x + w, x), floatArrayOf(y, y, y + h, y + h)),
                random.nextFloat(), randomCharPos(random, text))
        }
    }

    private fun assertSameLines(expected: List<TextLine>, actual: List<TextLine>, what: String) {
        assertEquals("$what: line count", expected.size, actual.size)
        for (i in expected.indices) {
            val a = expected[i]; val b = actual[i]
            assertEquals("$what: text $i", a.text, b.text)
            assertEquals("$what: confidence $i", a.confidence, b.confidence, 0f)
            assertEquals("$what: xs $i", a.quad.xs.toList(), b.quad.xs.toList())
            assertEquals("$what: ys $i", a.quad.ys.toList(), b.quad.ys.toList())
            assertEquals("$what: charPos $i", a.charPos.toList(), b.charPos.toList())
        }
    }

    private fun assertSameBlocks(expected: List<TextBlock>, actual: List<TextBlock>, what: String) {
        assertEquals("$what: block count", expected.size, actual.size)
        for (i in expected.indices) {
            assertEquals("$what: block $i text", expected[i].text, actual[i].text)
            assertSameLines(expected[i].lines, actual[i].lines, "$what block $i")
            val e = OldGroupBlocks.oldBox(expected[i].lines); val a = actual[i].box()
            assertEquals("$what: block $i angle", e.angle, a.angle, 0f)
            assertEquals("$what: block $i cx", e.cx, a.cx, 0f)
            assertEquals("$what: block $i cy", e.cy, a.cy, 0f)
            assertEquals("$what: block $i width", e.width, a.width, 0f)
            assertEquals("$what: block $i height", e.height, a.height, 0f)
        }
    }

    @Test
    fun mergeMatchesTheOldAlgorithmOnRandomInputs() {
        val random = Random(20261209)
        repeat(400) { round ->
            val lines = List(random.nextInt(21)) { line(random) }
            assertSameLines(OldLineMerge.merge(lines), LineMerge.merge(lines), "merge round $round")
        }
    }

    @Test
    fun groupBlocksMatchesTheOldAlgorithmOnRandomInputs() {
        val random = Random(20261210)
        repeat(400) { round ->
            val lines = List(random.nextInt(21)) { line(random) }
            assertSameBlocks(OldGroupBlocks.groupBlocks(lines), TextLayout.groupBlocks(lines), "blocks round $round")
        }
    }
}
