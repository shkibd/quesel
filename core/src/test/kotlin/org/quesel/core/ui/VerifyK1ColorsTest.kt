package org.quesel.core.ui

import java.util.Random
import kotlin.math.PI
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.quesel.core.geom.TurnedBox
import org.quesel.core.ocr.ArgbImage

/**
 * Differential test for the rewritten TextColors: every public function must return exactly the
 * ints (and raw double bits) the implementation at 421d694 returned. The old object is copied
 * verbatim in VerifyK1OldColors.kt; K1ColorInputs there builds the images.
 */
class VerifyK1ColorsTest {
    private data class Outcome(val background: Int, val ink: Int)

    private fun oldColors(block: () -> K1OldTextColors.Colors): Any =
        try { val c = block(); Outcome(c.background, c.ink) } catch (e: Exception) { e.javaClass }

    private fun newColors(block: () -> TextColors.Colors): Any =
        try { val c = block(); Outcome(c.background, c.ink) } catch (e: Exception) { e.javaClass }

    private fun checkOf(img: ArgbImage, box: TurnedBox, label: String) =
        assertEquals(label, oldColors { K1OldTextColors.of(img, box) }, newColors { TextColors.of(img, box) })

    private fun checkSplit(ring: List<Int>, inside: List<Int>, label: String) =
        assertEquals(label, oldColors { K1OldTextColors.split(ring, inside) }, newColors { TextColors.split(ring, inside) })

    private fun checkSameInk(x: Int, y: Int, label: String) =
        assertEquals(label, K1OldTextColors.sameInk(x, y), TextColors.sameInk(x, y))

    private fun checkReadableOn(background: Int, label: String) =
        assertEquals(label, K1OldTextColors.readableOn(background), TextColors.readableOn(background))

    private fun checkContrast(x: Int, y: Int, label: String) = assertEquals(
        label,
        java.lang.Double.doubleToRawLongBits(K1OldTextColors.contrast(x, y)),
        java.lang.Double.doubleToRawLongBits(TextColors.contrast(x, y)),
    )

    @Test
    fun `documented blocks keep their colours and match old`() {
        val white = 0xFFFFFFFF.toInt()
        val blue = 0xFF1A0DAB.toInt()
        val red = 0xFFD93025.toInt()
        val dark = 0xFF202124.toInt()
        val (link, linkBox) = K1ColorInputs.stroked(white, null, blue)
        val oldLink = K1OldTextColors.of(link, linkBox)
        assertEquals(white, oldLink.background)
        assertEquals(blue, oldLink.ink)
        checkOf(link, linkBox, "blue link on white")
        val (button, buttonBox) = K1ColorInputs.stroked(white, red, white)
        val oldButton = K1OldTextColors.of(button, buttonBox)
        assertEquals(red, oldButton.background)
        assertEquals(white, oldButton.ink)
        checkOf(button, buttonBox, "white on red button")
        val grey = 0xFFE8EAED.toInt()
        val (page, pageBox) = K1ColorInputs.stroked(dark, null, grey)
        val oldPage = K1OldTextColors.of(page, pageBox)
        assertEquals(dark, oldPage.background)
        assertEquals(grey, oldPage.ink)
        checkOf(page, pageBox, "light text on dark page")
        val faint = 0xFFF0F0F0.toInt()
        val (faintPage, faintBox) = K1ColorInputs.stroked(white, null, faint)
        val oldFaint = K1OldTextColors.of(faintPage, faintBox)
        assertEquals(white, oldFaint.background)
        assertTrue(K1OldTextColors.contrast(oldFaint.ink, oldFaint.background) >= 3.0)
        checkOf(faintPage, faintBox, "faint text")
    }

    @Test
    fun `single pixel images at many angles and colours match old`() {
        val colours = intArrayOf(0, 1, 0xFF000000.toInt(), 0xFFFFFFFF.toInt(), 0xFF808080.toInt(), 0xFFD93025.toInt(), 0x00123456, -1)
        val angles = floatArrayOf(0f, 0.000001f, 0.5f, (PI / 2).toFloat(), -1.2f, PI.toFloat(), 1000f)
        for (colour in colours) {
            val img = K1ColorInputs.solid(1, 1, colour)
            for (angle in angles) {
                checkOf(img, TurnedBox(0f, 0f, 1f, 1f, angle), "1x1 colour=$colour angle=$angle")
                checkOf(img, TurnedBox(0.5f, 0.5f, 0.2f, 0.3f, angle), "1x1 small colour=$colour angle=$angle")
                checkOf(img, TurnedBox(-50f, 90f, 1000f, 1000f, angle), "1x1 far colour=$colour angle=$angle")
            }
        }
        val black = K1OldTextColors.of(K1ColorInputs.solid(1, 1, 0xFF000000.toInt()), TurnedBox(0f, 0f, 1f, 1f, 0f))
        assertEquals(0xFF000000.toInt(), black.background)
        assertEquals(0xFFF5F5F5.toInt(), black.ink)
        val white = K1OldTextColors.of(K1ColorInputs.solid(1, 1, 0xFFFFFFFF.toInt()), TurnedBox(0f, 0f, 1f, 1f, 0f))
        assertEquals(0xFFFFFFFF.toInt(), white.background)
        assertEquals(0xFF141414.toInt(), white.ink)
    }

    @Test
    fun `solid and multi colour images match old`() {
        val colours = intArrayOf(0xFF000000.toInt(), 0xFFFFFFFF.toInt(), 0xFF808080.toInt(), 0xFF0A0A0A.toInt(), 0xFFF5F5F5.toInt(), 0xFF7F7F7F.toInt())
        val boxes = listOf(
            TurnedBox(32f, 24f, 20f, 16f, 0f), TurnedBox(32f, 24f, 64f, 48f, 0f), TurnedBox(0f, 0f, 10f, 10f, 0f),
            TurnedBox(64f, 48f, 10f, 10f, 0f), TurnedBox(-10f, -10f, 30f, 30f, 0.4f), TurnedBox(32f, 24f, 200f, 200f, 2.5f),
            TurnedBox(31.7f, 23.9f, 17.3f, 9.1f, 0.7f),
        )
        for (colour in colours) for (box in boxes) checkOf(K1ColorInputs.solid(64, 48, colour), box, "solid colour=$colour box=$box")
        val a = 0xFF1A0DAB.toInt(); val b = 0xFFD93025.toInt(); val c = 0xFFFFFFFF.toInt(); val d = 0xFF202124.toInt()
        for (palette in listOf(intArrayOf(a, b), intArrayOf(a, b, c), intArrayOf(a, b, c, d))) {
            val img = K1ColorInputs.regions(200, 60, palette)
            for (i in palette.indices) {
                val x = (i + 0.5f) * 200f / palette.size
                checkOf(img, TurnedBox(x, 30f, 10f, 10f, 0f), "region inside index=$i size=${palette.size}")
                checkOf(img, TurnedBox(x, 30f, 40f, 20f, 0f), "region straddle index=$i size=${palette.size}")
            }
            checkOf(img, TurnedBox(100f, 30f, 200f, 60f, 0f), "whole block size=${palette.size}")
            checkOf(img, TurnedBox(100f, 30f, 199f, 59f, 0.3f), "whole block rotated size=${palette.size}")
        }
    }

    @Test
    fun `noise and large images match old`() {
        val palettes = listOf(
            intArrayOf(0xFF000000.toInt(), 0xFFFFFFFF.toInt()),
            intArrayOf(0xFF808080.toInt(), 0xFF818181.toInt(), 0xFF7F7F7F.toInt()),
            intArrayOf(0xFF1A0DAB.toInt(), 0xFFD93025.toInt(), 0xFFFFFFFF.toInt()),
            IntArray(16) { i -> 0xFF000000.toInt() or (i * 0x111111) },
            intArrayOf(0xFF000000.toInt()),
        )
        for ((index, palette) in palettes.withIndex()) {
            for ((w, h) in listOf(1 to 1, 2 to 2, 3 to 1, 64 to 48, 200 to 120)) {
                for (seed in 1L..5L) {
                    val img = K1ColorInputs.noise(w, h, seed + index * 10L, palette)
                    checkOf(img, TurnedBox(w / 2f, h / 2f, w.toFloat(), h.toFloat(), 0f), "noise ${w}x$h seed=$seed palette=$index")
                    checkOf(img, TurnedBox(w / 2f, h / 2f, w * 0.8f, h * 0.8f, 0.6f), "noise inner ${w}x$h seed=$seed palette=$index")
                    checkOf(img, TurnedBox(-w * 0.1f, h * 1.1f, w * 1.5f, h * 1.5f, -1.9f), "noise outside ${w}x$h seed=$seed palette=$index")
                }
            }
        }
        val img = K1ColorInputs.regions(1080, 200, intArrayOf(0xFFFFFFFF.toInt(), 0xFF202124.toInt(), 0xFF1A0DAB.toInt(), 0xFFF0F0F0.toInt()))
        val boxes = listOf(
            TurnedBox(540f, 100f, 1080f, 200f, 0f), TurnedBox(540f, 100f, 4096f, 1024f, 0f), TurnedBox(539.5f, 99.5f, 63.9f, 64.1f, 0f),
            TurnedBox(0f, 0f, 100f, 100f, 0f), TurnedBox(1079f, 199f, 100f, 100f, 0f), TurnedBox(540f, 100f, 400f, 120f, 0.3f),
            TurnedBox(540f, 100f, 400f, 120f, (PI / 4).toFloat()), TurnedBox(540f, 100f, 400f, 120f, 2.9f),
            TurnedBox(540f, 100f, 1080f, 200f, (PI / 2).toFloat()),
        )
        for (box in boxes) checkOf(img, box, "large box=$box")
        val noise = K1ColorInputs.noise(1080, 200, 99L, intArrayOf(0xFF000000.toInt(), 0xFFFFFFFF.toInt(), 0xFF808080.toInt()))
        checkOf(noise, TurnedBox(540f, 100f, 1080f, 200f, 0.1f), "large noise")
    }

    @Test
    fun `boxes partly outside degenerate and nan match old`() {
        val img = K1ColorInputs.regions(32, 16, intArrayOf(0xFF000000.toInt(), 0xFFFFFFFF.toInt()))
        val boxes = listOf(
            TurnedBox(-1f, -1f, 4f, 4f, 0f), TurnedBox(33f, 17f, 4f, 4f, 0f), TurnedBox(-100f, -100f, 400f, 400f, 0f),
            TurnedBox(16f, 8f, 1_000_000f, 1_000_000f, 0.3f), TurnedBox(0f, 0f, 32f, 16f, (PI / 2).toFloat()),
            TurnedBox(-3f, 20f, 0.5f, 0.5f, 1.1f), TurnedBox(16f, 8f, 1_000_000f, 0.001f, 0f), TurnedBox(16f, 8f, 0.001f, 1_000_000f, 0f),
        )
        for (box in boxes) checkOf(img, box, "outside box=$box")
        val palette = intArrayOf(0xFF000000.toInt(), 0xFFFFFFFF.toInt(), 0xFF7F7F7F.toInt())
        val noise = K1ColorInputs.noise(96, 96, 7L, palette)
        val degenerate = listOf(
            TurnedBox(48f, 48f, 0f, 0f, 0f), TurnedBox(48f, 48f, 0f, 10f, 0.5f), TurnedBox(48f, 48f, 10f, 0f, 0.5f),
            TurnedBox(48f, 48f, -10f, -10f, 0f), TurnedBox(48f, 48f, -10f, 10f, 0f), TurnedBox(48f, 48f, 0.001f, 0.001f, 0f),
            TurnedBox(48f, 48f, 4095.9f, 1f, 0f), TurnedBox(48f, 48f, 4096f, 1f, 0f), TurnedBox(48f, 48f, 4096.1f, 1f, 0f),
            TurnedBox(48f, 48f, 63.999f, 64f, 0f), TurnedBox(48f, 48f, 64f, 64f, 0f), TurnedBox(48f, 48f, 64.001f, 64f, 0f),
            TurnedBox(48f, 48f, 16_384f, 0.25f, 0f), TurnedBox(48f, 48f, 0.25f, 16_384f, 0f),
        )
        for (box in degenerate) checkOf(noise, box, "degenerate box=$box")
        val extreme = listOf(
            TurnedBox(48f, 48f, Float.NaN, 10f, 0f), TurnedBox(48f, 48f, 10f, Float.NaN, 0f),
            TurnedBox(48f, 48f, Float.NaN, Float.NaN, 0.3f), TurnedBox(Float.NaN, 48f, 10f, 10f, 0f),
            TurnedBox(48f, Float.NaN, 10f, 10f, 0f), TurnedBox(Float.POSITIVE_INFINITY, 48f, 10f, 10f, 0.2f),
            TurnedBox(48f, Float.NEGATIVE_INFINITY, 10f, 10f, 0.2f), TurnedBox(48f, 48f, Float.POSITIVE_INFINITY, 10f, 0f),
            TurnedBox(48f, 48f, 10f, Float.NEGATIVE_INFINITY, 0f), TurnedBox(48f, 48f, Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY, 0.5f),
        )
        for (box in extreme) checkOf(noise, box, "extreme box=$box")
        for (angle in floatArrayOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, Float.MAX_VALUE, Float.MIN_VALUE, -0.0f)) {
            checkOf(noise, TurnedBox(48f, 48f, 10f, 8f, angle), "angle=$angle small")
            checkOf(noise, TurnedBox(0f, 0f, 1000f, 1000f, angle), "angle=$angle large")
        }
    }

    @Test
    fun `random images and boxes match old`() {
        val r = Random(0x4B31_0001L)
        repeat(10_000) { i ->
            var w: Int
            var h: Int
            when (i % 12) {
                0, 1 -> { w = 1 + r.nextInt(4); h = 1 + r.nextInt(4) }
                2, 3, 4 -> { w = 1 + r.nextInt(32); h = 1 + r.nextInt(24) }
                5, 6, 7 -> { w = 1 + r.nextInt(128); h = 1 + r.nextInt(96) }
                8, 9 -> { w = 1 + r.nextInt(1080); h = 1 + r.nextInt(200) }
                else -> { w = 200 + r.nextInt(881); h = 1 + r.nextInt(200) }
            }
            if (i % 1000 == 0) { w = 1080; h = 200 }
            checkOf(K1ColorInputs.randomImage(r, w, h), K1ColorInputs.randomBox(r, w, h), "random of case=$i size=${w}x$h")
        }
    }

    @Test
    fun `empty split inputs are rejected or match old`() {
        val cases = listOf(
            emptyList<Int>() to emptyList(),
            emptyList<Int>() to listOf(0xFF000000.toInt()),
            listOf(0xFFFFFFFF.toInt()) to emptyList<Int>(),
            emptyList<Int>() to List(10) { 1 },
        )
        val differences = cases.mapNotNull { (ring, inside) ->
            val old = oldColors { K1OldTextColors.split(ring, inside) }
            val new = newColors { TextColors.split(ring, inside) }
            // An empty ring is rejected by both: the old code with NoSuchElementException from
            // its empty maxBy, the new one with IllegalArgumentException from its check. No caller
            // passes one (of() always samples a full ring), so only the exception type differs.
            val bothReject = ring.isEmpty() && old == java.util.NoSuchElementException::class.java &&
                new == IllegalArgumentException::class.java
            if (old != new && !bothReject) "ring=$ring inside=$inside old=$old new=$new" else null
        }
        assertTrue(differences.joinToString("\n"), differences.isEmpty())
    }

    @Test
    fun `one element and all equal split lists match old`() {
        for (colour in intArrayOf(0, 1, 0xFF000000.toInt(), 0xFFFFFFFF.toInt(), 0xFF7F7F7F.toInt(), -1, 0x7FFFFFFF)) {
            checkSplit(listOf(colour), listOf(colour), "split single single colour=$colour")
            checkSplit(listOf(colour), listOf(colour, colour), "split single pair colour=$colour")
            checkSplit(List(7) { colour }, List(50) { colour }, "split all equal colour=$colour")
            checkSplit(List(7) { colour }, List(50) { colour xor 0x00010101 }, "split two flat colour=$colour")
        }
        checkSplit(listOf(0), List(100) { 0 }, "split zeros")
        checkSplit(List(100) { 0 }, listOf(0), "split zeros reversed")
    }

    @Test
    fun `tie heavy split lists match old`() {
        val a = 0xFF112233.toInt(); val b = 0xFF445566.toInt(); val c = 0xFF778899.toInt(); val d = 0xFFAABBCC.toInt()
        val lists = listOf(
            listOf(a, b), listOf(b, a), listOf(a, b, c), listOf(c, b, a), listOf(a, a, b, b), listOf(b, b, a, a),
            listOf(a, b, c, a, b, c), listOf(c, b, a, c, b, a), listOf(a, b, a, b, a, b),
            List(6) { a } + List(6) { b } + List(6) { c }, List(4) { a } + List(4) { b } + List(4) { c } + List(4) { d },
            // Values in one 5-bit bucket: commonest() groups them and takes the bucket mean.
            listOf(0, 1, 2, 3), listOf(4, 5, 6, 7), listOf(0, 4, 0, 4), listOf(0x00FF0000, 0x00FF0001, 0x00FEFFFF),
        )
        for (ring in lists) for (inside in lists) checkSplit(ring, inside, "split tie ring=$ring inside=$inside")
        val distanceTies = listOf(
            listOf(5, 10), listOf(5, 10, 0), listOf(5, 5, 10, 10), listOf(0, 5, 10, 15, 20),
            listOf(15, 20, 0, 5, 10), listOf(1, 2, 3, 4, 5, 6, 7, 8), listOf(0, 0, 0, 10, 10, 10, 5), listOf(5, 15, 5, 15, 10, 10),
        )
        for (inside in distanceTies) checkSplit(listOf(0), inside, "split distance tie inside=$inside")
    }

    @Test
    fun `median boundary split lists match old`() {
        val values = intArrayOf(0, 1, 2, 3, 4, 5, 7, 8, 15, 16, 31, 32, 63, 64, 127, 128, 254, 255)
        for (x in values) for (y in values) {
            checkSplit(listOf(x), listOf(y), "split boundary x=$x y=$y")
            checkSplit(listOf(x), listOf(x, y), "split boundary pair x=$x y=$y")
            checkSplit(listOf(x), listOf(y, x), "split boundary pair reversed x=$x y=$y")
            checkSplit(listOf(x), listOf(y, y, x), "split boundary triple x=$x y=$y")
            checkSplit(listOf(x), listOf(y, x, y, x), "split boundary quad x=$x y=$y")
        }
    }

    @Test
    fun `random splits match old`() {
        val r = Random(0x4B31_0005L)
        repeat(10_000) { i ->
            // An empty ring is a known finding, covered by `empty split inputs are rejected or match old`; keep the
            // seeded sweep on inputs the old code accepted so it can find numeric differences too.
            val ringSize = when (i % 9) { 0 -> 1; 1, 2 -> 1 + r.nextInt(3); else -> 1 + r.nextInt(59) }
            val insideSize = when (i % 11) { 0 -> 0; 1, 2 -> 1 + r.nextInt(3); else -> r.nextInt(300) }
            val distinct = 1 + r.nextInt(6)
            val ring = if (i % 17 == 0) List(ringSize) { r.nextInt() } else K1ColorInputs.randomList(r, ringSize, distinct)
            val inside = if (i % 19 == 0) List(insideSize) { r.nextInt() } else K1ColorInputs.randomList(r, insideSize, distinct)
            checkSplit(ring, inside, "random split case=$i ring=$ringSize inside=$insideSize distinct=$distinct")
        }
    }

    @Test
    fun `sameInk boundaries match old`() {
        val black = 0xFF000000.toInt()
        val cases = listOf(
            0 to 0, 0 to 1,
            black to 0xFF280000.toInt(), black to 0xFF270000.toInt(), black to 0xFF002800.toInt(), black to 0xFF000028.toInt(),
            black to 0xFF002700.toInt(), black to 0xFF000027.toInt(), black to 0xFF201800.toInt(), black to 0xFF221501.toInt(),
            black to 0xFF221502.toInt(), 0x00112233 to 0x7F112233, 0x00112233 to 0xFF112233.toInt(),
            0xFFFFFFFF.toInt() to 0xFFD7FFFF.toInt(), 0xFFFFFFFF.toInt() to 0xFFD8FFFF.toInt(),
            0xFFFFFFFF.toInt() to 0xFFFFFFD7.toInt(), 0xFFFFFFFF.toInt() to 0xFFFFFFD8.toInt(),
            0x7FFFFFFF to 0x7F800000.toInt(), -1 to -2,
        )
        for ((x, y) in cases) checkSameInk(x, y, "sameInk $x $y")
        assertTrue(K1OldTextColors.sameInk(0, 0))
        assertTrue(!K1OldTextColors.sameInk(black, 0xFF280000.toInt()))
    }

    @Test
    fun `random sameInk pairs match old`() {
        val r = Random(0x4B31_0006L)
        repeat(10_000) { i ->
            val x = when (i % 4) {
                0 -> r.nextInt()
                1 -> (0xff shl 24) or r.nextInt(0x1000000)
                2 -> r.nextInt(256) * 0x010101
                else -> 0xFF000000.toInt() or r.nextInt(0x1000000)
            }
            val y = when (i % 3) {
                0 -> r.nextInt()
                1 -> x xor (r.nextInt(0x1000000))
                else -> x + (r.nextInt(81) - 40) * 0x00010101
            }
            checkSameInk(x, y, "random sameInk case=$i x=$x y=$y")
        }
    }

    @Test
    fun `readableOn matches old on greys and channel boundaries`() {
        for (grey in 0..255) checkReadableOn((0xff shl 24) or (grey shl 16) or (grey shl 8) or grey, "readableOn grey=$grey")
        val channels = intArrayOf(0, 1, 10, 11, 12, 13, 50, 100, 117, 118, 119, 120, 127, 128, 129, 200, 254, 255)
        for (rv in channels) for (gv in channels) for (bv in channels) {
            checkReadableOn(0xFF000000.toInt() or (rv shl 16) or (gv shl 8) or bv, "readableOn rgb=$rv,$gv,$bv")
        }
        val r = Random(0x4B31_0007L)
        repeat(10_000) { checkReadableOn(r.nextInt(), "random readableOn case=$it") }
        assertEquals(0xFFF5F5F5.toInt(), K1OldTextColors.readableOn(0xFF000000.toInt()))
        assertEquals(0xFF141414.toInt(), K1OldTextColors.readableOn(0xFFFFFFFF.toInt()))
    }

    @Test
    fun `contrast matches old bit for bit`() {
        for (a in 0..255) for (b in 0..255) {
            val x = (0xff shl 24) or (a shl 16) or (a shl 8) or a
            val y = (0xff shl 24) or (b shl 16) or (b shl 8) or b
            checkContrast(x, y, "contrast grey $a $b")
        }
        val colours = intArrayOf(
            0, 1, 0xFF000000.toInt(), 0xFFFFFFFF.toInt(), 0xFF141414.toInt(), 0xFFF5F5F5.toInt(), 0xFF1A0DAB.toInt(),
            0xFFD93025.toInt(), 0xFF808080.toInt(), 0xFF7F7F7F.toInt(), 0x7FFFFFFF, -1, 0x00123456,
        )
        for (x in colours) for (y in colours) checkContrast(x, y, "contrast colour $x $y")
        val r = Random(0x4B31_0008L)
        repeat(10_000) { checkContrast(r.nextInt(), r.nextInt(), "random contrast case=$it") }
        assertEquals(21.0, K1OldTextColors.contrast(0xFF000000.toInt(), 0xFFFFFFFF.toInt()), 1e-12)
        assertEquals(1.0, K1OldTextColors.contrast(0xFFD93025.toInt(), 0xFFD93025.toInt()), 1e-12)
    }
}
