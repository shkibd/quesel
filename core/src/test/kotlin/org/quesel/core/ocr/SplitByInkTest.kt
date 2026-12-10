package org.quesel.core.ocr

import org.junit.Assert.assertEquals
import org.junit.Test
import org.quesel.core.geom.Quad
import org.quesel.core.ui.TextColors

class SplitByInkTest {
    private fun line(text: String, l: Float, t: Float, r: Float, b: Float) =
        TextLine(text, Quad(floatArrayOf(l, r, r, l), floatArrayOf(t, t, b, b)), 0.99f, FloatArray(0))

    private val heading = 0xFF202124.toInt()
    private val body = 0xFF3C4043.toInt()
    private val bodyNoise = 0xFF3E4245.toInt()
    private val link = 0xFF1A0DAB.toInt()

    @Test fun `a heading, its paragraph and a link under it become three blocks`() {
        val lines = listOf(
            line("Prognoza pogody na weekend", 60f, 300f, 900f, 366f),
            line("W sobotę na północy kraju będzie", 60f, 420f, 800f, 470f),
            line("pochmurno, a po południu spadnie", 60f, 482f, 820f, 532f),
            line("Przeczytaj pełny artykuł", 60f, 590f, 580f, 640f),
        )
        val ink = listOf(heading, body, bodyNoise, link)
        val parts = TextLayout.splitByInk(TextBlock(lines), ink, TextColors::sameInk)
        assertEquals(listOf(1, 2, 1), parts.map { it.lines.size })
        assertEquals("Przeczytaj pełny artykuł", parts[2].text)
    }

    @Test fun `pieces of one row stay together whatever their colour`() {
        val lines = listOf(line("Read", 60f, 300f, 200f, 350f), line("more", 230f, 302f, 380f, 352f))
        val parts = TextLayout.splitByInk(TextBlock(lines), listOf(body, link), TextColors::sameInk)
        assertEquals(1, parts.size)
    }

    @Test fun `one colour keeps one block`() {
        val lines = listOf(line("a", 60f, 300f, 600f, 350f), line("b", 60f, 362f, 600f, 412f))
        assertEquals(1, TextLayout.splitByInk(TextBlock(lines), listOf(body, bodyNoise), TextColors::sameInk).size)
    }
}
