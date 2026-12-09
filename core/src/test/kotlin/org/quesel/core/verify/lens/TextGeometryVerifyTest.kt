package org.quesel.core.verify.lens

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import org.quesel.core.geom.Quad
import org.quesel.core.ocr.ArgbImage
import org.quesel.core.ocr.PixelRect
import org.quesel.core.ocr.TextGeometry
import org.quesel.core.ocr.TextLine
import kotlin.random.Random

/**
 * Compares the functions moved from the old LensActivity (commit b4ba453) with the copies in
 * [TextGeometry]. The base bodies are copied here verbatim, only `Rect` is replaced by the pure
 * [PixelRect] with the same left/top/right/bottom arithmetic.
 */
class TextGeometryVerifyTest {
    private fun line(text: String, left: Float, top: Float, right: Float, bottom: Float,
                     pos: FloatArray = floatArrayOf()) =
        TextLine(text, Quad(floatArrayOf(left, right, right, left), floatArrayOf(top, top, bottom, bottom)), 1f, pos)

    // ------------------------------------------------------------------ old LensActivity.kt (b4ba453)
    private fun baseClipChars(l: TextLine, left: Float, width: Float, x0: Float, x1: Float): TextLine? {
        val t = l.text; val pos = l.charPos
        if (pos.size != t.length) return l.takeIf { left >= x0 && left + width <= x1 }
        val keep = StringBuilder(); val kept = ArrayList<Float>()
        for (k in t.indices) if (left + width * pos[k] in x0..x1) {
            if (t[k] == ' ' && (keep.isEmpty() || keep.last() == ' ')) continue
            keep.append(t[k]); kept += pos[k]
        }
        while (keep.isNotEmpty() && keep.last() == ' ') { keep.setLength(keep.length - 1); kept.removeAt(kept.size - 1) }
        if (keep.isEmpty()) return null
        return if (keep.length == t.length) l else TextLine(keep.toString(), l.quad, l.confidence, kept.toFloatArray())
    }

    private fun baseInsideLine(l: TextLine, area: PixelRect, sel: PixelRect): TextLine? {
        val b = l.quad.bounds(); val top = b[1] + area.top; val bottom = b[3] + area.top
        val overlap = minOf(bottom, sel.bottom.toFloat()) - maxOf(top, sel.top.toFloat())
        if (overlap < 0.6f * (bottom - top)) return null
        return baseClipChars(l, b[0] + area.left, b[2] - b[0], sel.left.toFloat(), sel.right.toFloat())
    }

    private fun baseInside(lines: List<TextLine>, area: PixelRect, sel: PixelRect): List<TextLine> =
        lines.mapNotNull { baseInsideLine(it, area, sel) }

    private fun baseTranslatable(lines: List<TextLine>, statusBarHeight: Int): List<TextLine> = lines.filter { l ->
        val b = l.quad.bounds()
        b[1] >= statusBarHeight && l.text.count { it.isLetter() } >= 2 && l.confidence >= 0.5f
    }

    private fun baseHalf(img: ArgbImage): ArgbImage {
        val w = img.width / 2; val h = img.height / 2; val src = img.pixels; val out = IntArray(w * h)
        for (y in 0 until h) {
            val r0 = 2 * y * img.width; val r1 = r0 + img.width
            for (x in 0 until w) {
                val a = src[r0 + 2 * x]; val b = src[r0 + 2 * x + 1]; val c = src[r1 + 2 * x]; val d = src[r1 + 2 * x + 1]
                fun ch(sh: Int) = (((a shr sh) and 255) + ((b shr sh) and 255) + ((c shr sh) and 255) + ((d shr sh) and 255)) / 4
                out[y * w + x] = (0xFF shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
            }
        }
        return ArgbImage(w, h, out)
    }

    // ------------------------------------------------------------------ comparisons
    @Test fun `clipChars matches the old function on random lines and borders`() {
        val rnd = Random(7)
        val alphabet = "ab cd ef  "
        repeat(2000) {
            val length = rnd.nextInt(0, 12)
            val text = buildString { repeat(length) { append(alphabet[rnd.nextInt(alphabet.length)]) } }
            val pos = if (rnd.nextBoolean()) {
                FloatArray(length) { rnd.nextFloat() }
            } else FloatArray(rnd.nextInt(0, 12)) { rnd.nextFloat() } // also exercise the no-position path
            val line = line(text, rnd.nextFloat() * 100 - 20, 0f, rnd.nextFloat() * 100, 20f, pos)
            val left = rnd.nextFloat() * 100 - 20
            val width = rnd.nextFloat() * 120
            val x0 = rnd.nextFloat() * 120 - 20
            val x1 = rnd.nextFloat() * 120 - 20
            val expected = baseClipChars(line, left, width, x0, x1)
            val actual = TextGeometry.clipChars(line, left, width, x0, x1)
            if (expected == null) assertNull(actual)
            else {
                assertEquals(expected.text, actual?.text)
                assertEquals(expected.charPos.toList(), actual?.charPos?.toList())
                assertEquals(expected.confidence, actual?.confidence)
            }
        }
    }

    @Test fun `inside matches the old function on random areas and selections`() {
        val rnd = Random(11)
        repeat(1500) {
            val lines = List(rnd.nextInt(0, 8)) {
                val top = rnd.nextFloat() * 40 - 20
                val bottom = top + rnd.nextFloat() * 80 + 1f
                val left = rnd.nextFloat() * 40 - 20
                val right = left + rnd.nextFloat() * 80 + 1f
                val text = "ab" + "x".repeat(rnd.nextInt(0, 4))
                val pos = if (rnd.nextBoolean()) FloatArray(text.length) { rnd.nextFloat() } else FloatArray(0)
                line(text, left, top, right, bottom, pos)
            }
            val area = PixelRect(rnd.nextInt(0, 100), rnd.nextInt(0, 100), rnd.nextInt(101, 300), rnd.nextInt(101, 300))
            val selLeft = rnd.nextInt(0, 300); val selTop = rnd.nextInt(0, 300)
            val sel = PixelRect(selLeft, selTop, selLeft + rnd.nextInt(1, 200), selTop + rnd.nextInt(1, 200))
            val expected = baseInside(lines, area, sel).map { it.text }
            val actual = TextGeometry.inside(lines, area, sel).map { it.text }
            assertEquals("area=$area sel=$sel", expected, actual)
        }
    }

    @Test fun `translatable matches the old status-bar and confidence filter`() {
        val rnd = Random(13)
        repeat(1000) {
            val lines = List(rnd.nextInt(0, 10)) {
                val top = rnd.nextInt(0, 100).toFloat()
                val text = buildString { repeat(rnd.nextInt(0, 6)) { append(if (rnd.nextBoolean()) 'a' else '1') } }
                TextLine(text, Quad(floatArrayOf(0f, 10f, 10f, 0f), floatArrayOf(top, top, top + 5f, top + 5f)),
                    rnd.nextFloat(), floatArrayOf())
            }
            val status = rnd.nextInt(0, 100)
            assertEquals(baseTranslatable(lines, status).map { it.text },
                TextGeometry.translatable(lines, status).map { it.text })
        }
    }

    @Test fun `half matches the old 2x2 average including odd sizes`() {
        val rnd = Random(17)
        repeat(300) {
            val w = rnd.nextInt(2, 10); val h = rnd.nextInt(2, 10)
            val img = ArgbImage(w, h, IntArray(w * h) { rnd.nextInt() })
            val expected = baseHalf(img)
            val actual = TextGeometry.half(img)
            assertEquals(expected.width, actual.width)
            assertEquals(expected.height, actual.height)
            assertEquals(expected.pixels.toList(), actual.pixels.toList())
        }
    }

    @Test fun `clip keeps the same object only when nothing was cut`() {
        val l = line("abc", 10f, 0f, 60f, 20f, floatArrayOf(0.1f, 0.5f, 0.9f))
        assertSame(l, TextGeometry.clipChars(l, 10f, 50f, 0f, 100f))
    }
}
