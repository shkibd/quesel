package org.quesel.core.verify.k2

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.quesel.core.ocr.Geometry
import org.quesel.core.ocr.RotatedRect
import java.util.Random

/**
 * [Geometry] at 421d694 against the rewritten one. Every rectangle field, corner and mutated
 * array is compared as raw bits; exceptions must have the same class and message.
 */
class VerifyGeometryDifferentialTest {
    private fun assertRectSame(old: V2OldRotatedRect, new: RotatedRect, label: String) {
        V2Support.assertDoubleBits(old.cx, new.cx, "$label: cx")
        V2Support.assertDoubleBits(old.cy, new.cy, "$label: cy")
        V2Support.assertDoubleBits(old.width, new.width, "$label: width")
        V2Support.assertDoubleBits(old.height, new.height, "$label: height")
        V2Support.assertDoubleBits(old.angle, new.angle, "$label: angle")
        V2Support.assertDoubleBits(old.minSide, new.minSide, "$label: minSide")
    }

    private fun compareIntRect(xs: IntArray, ys: IntArray, count: Int, label: String) {
        val before = V2Support.outcome { V2OldGeometry.minAreaRect(xs.copyOf(), ys.copyOf(), count) }
        val after = V2Support.outcome { Geometry.minAreaRect(xs.copyOf(), ys.copyOf(), count) }
        V2Support.assertSameOutcome(before, after, label)
        if (before is V2Support.Outcome.Value && after is V2Support.Outcome.Value) {
            assertRectSame(
                before.value as V2OldRotatedRect,
                after.value as RotatedRect,
                label,
            )
        }
    }

    private fun compareDoubleRect(xs: DoubleArray, ys: DoubleArray, label: String) {
        val before = V2Support.outcome { V2OldGeometry.minAreaRect(xs.copyOf(), ys.copyOf()) }
        val after = V2Support.outcome { Geometry.minAreaRect(xs.copyOf(), ys.copyOf()) }
        V2Support.assertSameOutcome(before, after, label)
        if (before is V2Support.Outcome.Value && after is V2Support.Outcome.Value) {
            assertRectSame(
                before.value as V2OldRotatedRect,
                after.value as RotatedRect,
                label,
            )
        }
    }

    private fun compareUnclip(
        cx: Double, cy: Double, width: Double, height: Double, angle: Double, ratio: Double,
        label: String,
    ) {
        val before = V2Support.outcome {
            V2OldGeometry.unclip(V2OldRotatedRect(cx, cy, width, height, angle), ratio)
        }
        val after = V2Support.outcome {
            Geometry.unclip(RotatedRect(cx, cy, width, height, angle), ratio)
        }
        V2Support.assertSameOutcome(before, after, label)
        if (before is V2Support.Outcome.Value && after is V2Support.Outcome.Value) {
            assertRectSame(
                before.value as V2OldRotatedRect,
                after.value as RotatedRect,
                label,
            )
        }
    }

    private fun compareCorners(cx: Double, cy: Double, width: Double, height: Double, angle: Double, label: String) {
        V2Support.assertDoubleArrayBits(
            V2OldRotatedRect(cx, cy, width, height, angle).corners(),
            RotatedRect(cx, cy, width, height, angle).corners(),
            label,
        )
    }

    @Test
    fun integerRectanglesHandPicked() {
        val cases = listOf(
            Triple(intArrayOf(5), intArrayOf(7), 1),
            Triple(intArrayOf(5, 5), intArrayOf(7, 7), 2),
            Triple(intArrayOf(0, 1, 2, 3, 4), intArrayOf(0, 0, 0, 0, 0), 5),
            Triple(intArrayOf(3, 3, 3, 3), intArrayOf(0, 1, 2, 3), 4),
            Triple(intArrayOf(0, 1, 2, 3, 4), intArrayOf(0, 1, 2, 3, 4), 5),
            Triple(intArrayOf(0, 10, 10, 0), intArrayOf(0, 0, 10, 10), 4),
            Triple(intArrayOf(0, 0, 10, 10, 0, 10), intArrayOf(0, 10, 0, 10, 0, 10), 6),
            Triple(intArrayOf(0, 0, 0), intArrayOf(5, 5, 5), 3),
            Triple(intArrayOf(7, 7, 7), intArrayOf(2, 4, 6), 3),
            Triple(intArrayOf(0, 100_000, 50_000, 0), intArrayOf(0, 0, 10, 10), 4),
            Triple(intArrayOf(0, 1, 2, 3, 4, 5, 6, 7), intArrayOf(0, 7, 1, 6, 2, 5, 3, 4), 8),
            Triple(intArrayOf(0, 2, 2, 0, 1), intArrayOf(0, 0, 2, 2, 1), 5),
        )
        for ((xs, ys, count) in cases) compareIntRect(xs, ys, count, "int case ${xs.toList()}/${ys.toList()}")
        compareIntRect(IntArray(4), IntArray(4), 0, "int count 0")
        compareIntRect(IntArray(0), IntArray(0), 1, "int arrays too small")
        compareIntRect(intArrayOf(0, -1), intArrayOf(0, 1), 2, "negative x")
        compareIntRect(intArrayOf(0, 1), intArrayOf(0, -1), 2, "negative y")
    }

    @Test
    fun integerRectanglesRandom() {
        val random = Random(2026121202L)
        repeat(4000) { index ->
            val count = 1 + random.nextInt(200)
            val span = when (random.nextInt(4)) {
                0 -> 3
                1 -> 16
                2 -> 64
                else -> 300
            }
            val xs = IntArray(count) { random.nextInt(span) }
            val ys = IntArray(count) { random.nextInt(span) }
            compareIntRect(xs, ys, count, "int random $index count=$count span=$span")
        }
        for (index in 0 until 40) {
            val count = 1 + random.nextInt(30)
            val xs = IntArray(count) { random.nextInt(100_000) }
            val ys = IntArray(count) { random.nextInt(10) }
            compareIntRect(xs, ys, count, "int wide $index count=$count")
        }
    }

    private fun doubleSet(random: Random, count: Int, mode: Int): Pair<DoubleArray, DoubleArray> {
        val poolSize = 1 + random.nextInt(4)
        val poolX = DoubleArray(poolSize) {
            when (random.nextInt(6)) {
                0 -> random.nextInt(50).toDouble()
                1 -> random.nextDouble() * 1000.0
                2 -> random.nextDouble() * 1e300 - 5e299
                3 -> -random.nextDouble() * 100.0
                4 -> if (random.nextBoolean()) 0.0 else -0.0
                else -> (random.nextInt(200) - 100).toDouble()
            }
        }
        val poolY = DoubleArray(poolSize) {
            when (random.nextInt(6)) {
                0 -> random.nextInt(50).toDouble()
                1 -> random.nextDouble() * 1000.0
                2 -> random.nextDouble() * 1e300 - 5e299
                3 -> -random.nextDouble() * 100.0
                4 -> if (random.nextBoolean()) 0.0 else -0.0
                else -> (random.nextInt(200) - 100).toDouble()
            }
        }
        val xs = DoubleArray(count) { i ->
            if (mode == 0) poolX[random.nextInt(poolSize)] else poolX[i % poolSize]
        }
        val ys = DoubleArray(count) { i ->
            if (mode == 0) poolY[random.nextInt(poolSize)] else poolY[i % poolSize]
        }
        return xs to ys
    }

    @Test
    fun doubleRectanglesHandPicked() {
        val cases = listOf(
            doubleArrayOf(0.0) to doubleArrayOf(0.0),
            doubleArrayOf(5.0) to doubleArrayOf(7.0),
            doubleArrayOf(1.0, 1.0) to doubleArrayOf(2.0, 2.0),
            doubleArrayOf(0.0, 1.0, 2.0, 3.0) to doubleArrayOf(0.0, 0.0, 0.0, 0.0),
            doubleArrayOf(3.0, 3.0, 3.0) to doubleArrayOf(0.0, 5.0, 9.0),
            doubleArrayOf(0.0, 0.0, 10.0, 10.0) to doubleArrayOf(0.0, 10.0, 0.0, 10.0),
            doubleArrayOf(0.0, 0.0, 10.0, 10.0, 0.0, 10.0) to doubleArrayOf(0.0, 10.0, 0.0, 10.0, 0.0, 10.0),
            doubleArrayOf(-10.0, -10.0, -5.0, -5.0) to doubleArrayOf(-10.0, -5.0, -10.0, -5.0),
            doubleArrayOf(1e308, -1e308, 0.0) to doubleArrayOf(1e308, -1e308, 0.0),
            doubleArrayOf(Double.NaN, 1.0, 2.0) to doubleArrayOf(0.0, 1.0, 2.0),
            doubleArrayOf(0.0, Double.POSITIVE_INFINITY, 2.0) to doubleArrayOf(0.0, 1.0, 2.0),
            doubleArrayOf(0.0, Double.NEGATIVE_INFINITY, 2.0) to doubleArrayOf(0.0, 1.0, 2.0),
            doubleArrayOf(0.0, Double.NaN, Double.NaN) to doubleArrayOf(0.0, Double.NaN, Double.NaN),
            doubleArrayOf(0.0, -0.0, 0.0) to doubleArrayOf(0.0, 0.0, -0.0),
        )
        for ((xs, ys) in cases) compareDoubleRect(xs, ys, "double case ${xs.toList()}/${ys.toList()}")
        compareDoubleRect(DoubleArray(0), DoubleArray(0), "double empty")
        compareDoubleRect(doubleArrayOf(0.0, 1.0), doubleArrayOf(0.0), "double size mismatch")
        compareDoubleRect(doubleArrayOf(0.0), doubleArrayOf(0.0, 1.0), "double size mismatch 2")
    }

    @Test
    fun doubleRectanglesRandom() {
        val random = Random(2026121203L)
        repeat(4000) { index ->
            val count = 1 + random.nextInt(120)
            val (xs, ys) = doubleSet(random, count, random.nextInt(2))
            compareDoubleRect(xs, ys, "double random $index count=$count")
        }
    }

    @Test
    fun unclipRandomAndEdges() {
        val random = Random(2026121204L)
        val ratios = doubleArrayOf(0.0, 1.5, -1.0, Double.NaN, Double.POSITIVE_INFINITY, 1e300)
        val sizes = doubleArrayOf(0.0, -0.0, 1.0, -1.0, 40.0, 1e300, Double.NaN, Double.POSITIVE_INFINITY)
        for (i in 0 until 2000) {
            val cx = (random.nextDouble() - 0.5) * 1000.0
            val cy = (random.nextDouble() - 0.5) * 1000.0
            val width = sizes[random.nextInt(sizes.size)]
            val height = sizes[random.nextInt(sizes.size)]
            val angle = (random.nextDouble() - 0.5) * 6.0
            val ratio = ratios[random.nextInt(ratios.size)]
            compareUnclip(cx, cy, width, height, angle, ratio,
                "unclip $i cx=$cx cy=$cy w=$width h=$height angle=$angle ratio=$ratio")
        }
        compareUnclip(50.0, 60.0, 40.0, 10.0, 0.0, 1.5, "unclip example")
    }

    @Test
    fun cornersAndTopLeftOrdering() {
        val random = Random(2026121205L)
        val pool = floatArrayOf(0f, -0f, 1f, -1f, 5f, 5f, 100f, -100f, Float.NaN,
            Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, 0.5f, -0.5f)
        repeat(2000) { index ->
            val xs = FloatArray(4) { pool[random.nextInt(pool.size)] }
            val ys = FloatArray(4) { pool[random.nextInt(pool.size)] }
            val oldXs = xs.copyOf(); val oldYs = ys.copyOf()
            val newXs = xs.copyOf(); val newYs = ys.copyOf()
            val before = V2Support.outcome { V2OldGeometry.startAtTopLeft(oldXs, oldYs) }
            val after = V2Support.outcome { Geometry.startAtTopLeft(newXs, newYs) }
            V2Support.assertSameOutcome(before, after, "startAtTopLeft $index")
            V2Support.assertFloatArrayBits(oldXs, newXs, "startAtTopLeft $index: xs")
            V2Support.assertFloatArrayBits(oldYs, newYs, "startAtTopLeft $index: ys")
        }
        for (index in 0 until 500) {
            compareCorners(
                random.nextDouble() * 1000 - 500,
                random.nextDouble() * 1000 - 500,
                random.nextDouble() * 100,
                random.nextDouble() * 100,
                random.nextDouble() * 20 - 10,
                "corners $index",
            )
        }
    }

    @Test
    fun rotatedRectAccessorsMatch() {
        val rect = RotatedRect(1.5, -2.5, 30.0, 10.0, 0.25)
        assertEquals(10.0, rect.minSide, 0.0)
        assertTrue(rect.corners().size == 8)
    }
}
