package org.quesel.core.ui

import org.junit.Assert.assertEquals
import org.junit.Test
import org.quesel.core.geom.Box
import org.quesel.core.ocr.ArgbImage

class StrokeEndsTest {
    private val white = 0xFFFFFFFF.toInt()
    private val black = 0xFF000000.toInt()
    private val box = Box(10f, 40f, 190f, 80f)

    private fun page(draw: (set: (IntRange, IntRange) -> Unit) -> Unit): ArgbImage {
        val px = IntArray(200 * 200) { white }
        draw { xs, ys -> for (y in ys) for (x in xs) px[y * 200 + x] = black }
        return ArgbImage(200, 200, px)
    }
    private fun of(img: ArgbImage) = StrokeEnds.of(img, box, 40f, white)

    @Test fun aTailBelowTheBoxIsCovered() {
        // A letter that ends in the box, and one that goes on to row 88.
        assertEquals(Box(10f, 40f, 190f, 89f), of(page { it(20..24, 50..75); it(60..64, 50..88) }))
    }

    @Test fun anAccentAboveTheBoxIsCovered() {
        assertEquals(Box(10f, 35f, 190f, 80f), of(page { it(60..64, 35..70) }))
    }

    @Test fun whatDoesNotTouchTheTextStays() {
        assertEquals(box, of(page { it(20..24, 50..75); it(20..180, 83..90) }))
    }

    @Test fun aLineOrAPictureIsNoTail() {
        assertEquals("a line down the page", box, of(page { it(60..61, 45..190) }))
        assertEquals("a picture", box, of(page { it(10..150, 45..90) }))
    }

    @Test fun aBoxAtTheEdgeOfThePictureStaysInIt() {
        val img = page { it(60..64, 180..199) }
        assertEquals(Box(10f, 170f, 190f, 200f), StrokeEnds.of(img, Box(10f, 170f, 190f, 195f), 30f, white))
        assertEquals(Box(10f, 170f, 190f, 201f), StrokeEnds.of(img, Box(10f, 170f, 190f, 201f), 30f, white))
    }
}
