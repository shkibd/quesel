package org.quesel.core.vision

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.quesel.core.ocr.ArgbImage

/** The scene map from scripted answers: a person before a sky. */
class SceneMapTest {
    private val w = 448
    private val h = 1024
    private val img = ArgbImage(w, h, IntArray(w * h) { -1 })

    /** [kind] for every place of the screen (0..1 each way); [asked] squares are answered from the top down. */
    private fun answers(kind: (Float, Float) -> Int): (FloatArray) -> List<Pair<FloatArray, IntArray>> {
        val starts = ObjectBoxes.starts(h, w, w * 3 / 5).iterator()
        val n = SceneMap.OUTPUT
        return {
            val top = starts.next()
            val map = FloatArray(SceneMap.CLASSES * n * n)
            for (y in 0 until n) for (x in 0 until n) map[(kind((x + 0.5f) / n, (top + (y + 0.5f) / n * w) / h) * n + y) * n + x] = 12f
            listOf(FloatArray(4) to intArrayOf(1, 2, 2), map to intArrayOf(SceneMap.CLASSES, n, n))
        }
    }

    private fun survey(run: (FloatArray) -> List<Pair<FloatArray, IntArray>>) =
        SceneMap.Survey(img).also { s -> s.jobs(run).forEach { it() } }.map()

    @Test
    fun knowsBackgroundFromThingsWhereverTheSquaresMeet() {
        val map = survey(answers { x, y -> if (x in 0.3f..0.7f && y in 0.2f..0.8f) PERSON else SKY })
        for (y in 0 until EdgeTam.GRID_H step 5) {
            val inside = (y + 0.5f) / EdgeTam.GRID_H in 0.23f..0.77f
            assertEquals("row $y", if (inside) 0f else 1f, map.background(56, y), if ((y + 0.5f) / EdgeTam.GRID_H in 0.17f..0.83f && !inside) 1f else 0.05f)
            assertEquals(1f, map.background(5, y), 0.05f)
        }
    }

    @Test
    fun givesTheWholeShapesOfThings() {
        val map = survey(answers { x, y -> if (x in 0.3f..0.7f && y in 0.2f..0.5f) PERSON else if (x in 0.3f..0.7f && y in 0.5f..0.8f) CAR else SKY })
        val shapes = map.shapes { _, _ -> true }
        // The person, the car, and the two as one thing that is not background.
        assertEquals(3, shapes.size)
        assertEquals(0.4f * 112, (shapes[0].right - shapes[0].left).toFloat(), 3f)
        assertEquals(0.3f * 256, (shapes[0].bottom - shapes[0].top).toFloat(), 5f)
        assertEquals(0.6f * 256, (shapes[2].bottom - shapes[2].top).toFloat(), 5f)
        assertTrue("nothing outside pictures", map.shapes { _, _ -> false }.isEmpty())
    }

    private companion object {
        const val SKY = 2
        const val PERSON = 12
        const val CAR = 20
    }
}
