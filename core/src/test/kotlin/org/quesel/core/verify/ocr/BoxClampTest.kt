package org.quesel.core.verify.ocr

import java.util.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.quesel.core.geom.Box

/** `Box.clamp` must never throw or invert, and must leave every in-image box untouched. */
class BoxClampTest {

    @Test
    fun everyEdgeOutsideIsASliverInsideTheImage() {
        val cases = listOf(
            Box(-50f, 10f, -30f, 30f),
            Box(200f, 10f, 300f, 30f),
            Box(10f, -50f, 30f, -30f),
            Box(10f, 200f, 30f, 300f),
            Box(-50f, -50f, -30f, -30f),
            Box(200f, 200f, 300f, 300f),
            Box(99.5f, 0f, 120f, 20f),
            Box(Float.NEGATIVE_INFINITY, Float.NEGATIVE_INFINITY, Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY),
        )
        for (box in cases) {
            for ((w, h) in listOf(100 to 100, 1 to 1, 2 to 7, 1080 to 2400)) {
                val clamped = box.clamp(w, h)
                assertTrue("$box in ${w}x$h: left=${clamped.left}", clamped.left >= 0f)
                assertTrue("$box in ${w}x$h: top=${clamped.top}", clamped.top >= 0f)
                assertTrue("$box in ${w}x$h: width=${clamped.width}", clamped.right >= clamped.left + 1f)
                assertTrue("$box in ${w}x$h: height=${clamped.height}", clamped.bottom >= clamped.top + 1f)
                assertTrue("$box in ${w}x$h: right=${clamped.right}", clamped.right <= w.toFloat())
                assertTrue("$box in ${w}x$h: bottom=${clamped.bottom}", clamped.bottom <= h.toFloat())
            }
        }
    }

    @Test
    fun inImageBoxesAreUnchanged() {
        assertEquals(Box(10f, 20f, 30f, 40f), Box(10f, 20f, 30f, 40f).clamp(100, 100))
        assertEquals(Box(0f, 0f, 100f, 100f), Box(0f, 0f, 100f, 100f).clamp(100, 100))
    }

    @Test
    fun clampIsNeverWorseThanTheOldHelper() {
        val random = Random(21)
        repeat(20000) {
            val w = 1 + random.nextInt(300)
            val h = 1 + random.nextInt(300)
            val box = Box(
                (random.nextFloat() - 0.3f) * w * 1.6f,
                (random.nextFloat() - 0.3f) * h * 1.6f,
                (random.nextFloat() - 0.3f) * w * 1.6f,
                (random.nextFloat() - 0.3f) * h * 1.6f,
            )
            val old = runCatching { OldGeometry.clamp(box, w, h) }
            val new = box.clamp(w, h)
            // The old helper is the reference wherever it produced a valid box.
            if (old.isSuccess) {
                val expected = old.getOrThrow()
                if (expected.right >= expected.left + 1f && expected.bottom >= expected.top + 1f) {
                    assertEquals("$box in ${w}x$h", expected, new)
                }
            }
            assertTrue("${box} in ${w}x$h", new.right >= new.left + 1f && new.bottom >= new.top + 1f)
            assertTrue("${box} in ${w}x$h", new.left >= 0f && new.top >= 0f)
            assertTrue("${box} in ${w}x$h", new.right <= w.toFloat() && new.bottom <= h.toFloat())
        }
    }
}
