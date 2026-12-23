package org.quesel.core.vision

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.quesel.core.ocr.ArgbImage
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.sin

class EdgeSnapTest {
    private val w = EdgeSnap.WIDTH
    private val h = EdgeSnap.HEIGHT

    /** A disc's logits, with a border that wobbles by [wobble] pixels, on the grid of either network. */
    private fun logits(cx: Float, cy: Float, r: Float, wobble: Float, cols: Int = EdgeTam.GRID_W, rows: Int = EdgeTam.GRID_H) = FloatArray(cols * rows) { i ->
        val dx = (i % cols + 0.5f) * w / cols - cx; val dy = (i / cols + 0.5f) * h / rows - cy
        ((r + wobble * sin(40 * kotlin.math.atan2(dy, dx)) - hypot(dx, dy)) / 2f).coerceIn(-10f, 10f)
    }

    private fun picture(cx: Float, cy: Float, r: Float) = ArgbImage(w, h, IntArray(w * h) {
        if (hypot(it % w + 0.5f - cx, it / w + 0.5f - cy) < r) 0xFFC04020.toInt() else 0xFF203040.toInt()
    })

    private fun off(loop: FloatArray, cx: Float, cy: Float, r: Float) =
        (0 until loop.size / 2).map { abs(hypot(loop[2 * it] + 0.5f - cx, loop[2 * it + 1] + 0.5f - cy) - r) }.average()

    private fun snap(logits: FloatArray, picture: ArgbImage, cols: Int = EdgeTam.GRID_W, rows: Int = EdgeTam.GRID_H) = checkNotNull(
        EdgeSnap.line(EdgeSnap.pack(logits, 0, logits.size), checkNotNull(ObjectMask.of(logits, cols, rows)), picture,
            OutlineNet.Workers(3) { jobs -> jobs.asReversed().forEach { it() } }))

    @Test
    fun aWobblyLineSettlesOnThePicturesEdge() {
        val l = logits(200f, 500f, 90f, wobble = 3f)
        val before = checkNotNull(MaskOutline.trace(l, EdgeTam.GRID_W, EdgeTam.GRID_H)).let { t -> FloatArray(t.size) { (t[it] + 0.5f) * 4 - 0.5f } }
        val after = snap(l, picture(200f, 500f, 90f))
        assertTrue("before", off(before, 200f, 500f, 90f) > 1.2)
        assertTrue("after: ${off(after, 200f, 500f, 90f)}", off(after, 200f, 500f, 90f) < 0.8)
    }

    @Test
    fun aCoarserGridSettlesOnTheSameEdge() {
        val after = snap(logits(200f, 500f, 90f, wobble = 3f, Yoloe.GRID_W, Yoloe.GRID_H), picture(200f, 500f, 90f), Yoloe.GRID_W, Yoloe.GRID_H)
        assertTrue("${off(after, 200f, 500f, 90f)}", off(after, 200f, 500f, 90f) < 0.8)
    }

    @Test
    fun whereThePictureIsPlainTheLineStays() {
        val l = logits(200f, 500f, 90f, wobble = 0f)
        assertEquals(0.0, off(snap(l, ArgbImage(w, h, IntArray(w * h))), 200f, 500f, 90f), 1.0)
    }

    @Test
    fun anObjectAtTheScreensCornerKeepsItsShape() {
        val after = snap(logits(0f, 0f, 120f, wobble = 0f), picture(0f, 0f, 120f))
        assertNotNull(after)
        assertEquals(Math.PI.toFloat() * 120 * 120 / 4, abs(MaskOutline.signedArea(after)), 400f)
        assertTrue(after.indices.all { after[it] > -1f })
    }
}
