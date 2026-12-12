package org.quesel.core.ocr

import java.util.Random
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 4.10.3: replacing `% n` with a branch in the rotating calipers must not change one bit of a
 * rectangle. [OldGeometry421] is the old double-point path copied from 421d694.
 */
class GeometryCalipersReferenceTest {
    private fun assertSame(label: String, expected: RotatedRect, actual: RotatedRect) {
        assertEquals("$label cx", expected.cx, actual.cx, 0.0)
        assertEquals("$label cy", expected.cy, actual.cy, 0.0)
        assertEquals("$label width", expected.width, actual.width, 0.0)
        assertEquals("$label height", expected.height, actual.height, 0.0)
        assertEquals("$label angle", expected.angle, actual.angle, 0.0)
    }

    private fun randomPoints(random: Random, count: Int, width: Double, height: Double): Pair<DoubleArray, DoubleArray> {
        val xs = DoubleArray(count)
        val ys = DoubleArray(count)
        for (i in 0 until count) {
            xs[i] = when (random.nextInt(5)) {
                0 -> random.nextInt(width.toInt() + 1).toDouble()
                1 -> (random.nextInt(width.toInt() + 1) / 2).toDouble()
                2 -> 0.0
                else -> random.nextDouble() * width
            }
            ys[i] = when (random.nextInt(5)) {
                0 -> random.nextInt(height.toInt() + 1).toDouble()
                1 -> (random.nextInt(height.toInt() + 1) / 2).toDouble()
                2 -> 0.0
                else -> random.nextDouble() * height
            }
        }
        return xs to ys
    }

    @Test
    fun randomPointSetsGiveTheSameRectangle() {
        val random = Random(20261211)
        for (round in 0 until 800) {
            val count = 1 + random.nextInt(if (round % 9 == 0) 400 else 60)
            val (xs, ys) = randomPoints(random, count, 1.0 + random.nextDouble() * 4000, 1.0 + random.nextDouble() * 4000)
            assertSame(
                "round $round count $count",
                OldGeometry421.minAreaRect(xs, ys),
                Geometry.minAreaRect(xs, ys),
            )
        }
    }

    @Test
    fun degenerateHullsAndDuplicatesAreIdentical() {
        val cases = listOf(
            doubleArrayOf(1.0) to doubleArrayOf(2.0),
            doubleArrayOf(1.0, 4.0) to doubleArrayOf(2.0, 6.0),
            doubleArrayOf(0.0, 0.0, 0.0, 0.0) to doubleArrayOf(0.0, 0.0, 0.0, 0.0),
            doubleArrayOf(1.0, 2.0, 3.0, 4.0) to doubleArrayOf(1.0, 2.0, 3.0, 4.0),
            doubleArrayOf(1.0, 2.0, 3.0, 4.0, 5.0) to doubleArrayOf(5.0, 5.0, 5.0, 5.0, 5.0),
            doubleArrayOf(-1.0, 0.0, 1.0, 0.0, -1.0) to doubleArrayOf(0.0, 1.0, 0.0, -1.0, 0.0),
            doubleArrayOf(1e-12, 2e-12, 3e-12) to doubleArrayOf(0.0, 1e-12, 0.0),
        )
        for ((index, pair) in cases.withIndex()) {
            assertSame("case $index", OldGeometry421.minAreaRect(pair.first, pair.second), Geometry.minAreaRect(pair.first, pair.second))
        }
    }

    @Test
    fun calipersTimingIsPrinted() {
        val random = Random(7)
        val sets = List(300) {
            val (xs, ys) = randomPoints(random, 60, 2000.0, 2000.0)
            xs to ys
        }
        repeat(5) {
            for ((xs, ys) in sets) {
                OldGeometry421.minAreaRect(xs, ys)
                Geometry.minAreaRect(xs, ys)
            }
        }
        fun time(old: Boolean): Long {
            var best = Long.MAX_VALUE
            repeat(5) {
                val start = System.nanoTime()
                repeat(20) {
                    for ((xs, ys) in sets) {
                        if (old) OldGeometry421.minAreaRect(xs, ys) else Geometry.minAreaRect(xs, ys)
                    }
                }
                best = minOf(best, System.nanoTime() - start)
            }
            return best
        }
        val oldNanos = time(true)
        val newNanos = time(false)
        println("Geometry calipers, 300 sets x 60 points: old=${oldNanos / 1_000_000.0} ms new=${newNanos / 1_000_000.0} ms (not asserted)")
    }
}
