package org.quesel.core.verify.ocr

import com.sun.management.ThreadMXBean
import java.lang.management.ManagementFactory
import java.util.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.quesel.core.ocr.DetPost
import org.quesel.core.ocr.Fixtures
import org.quesel.core.ocr.Geometry
import org.quesel.core.ocr.HullScratch
import org.quesel.core.ocr.ImageOps
import org.quesel.core.ocr.Models
import org.quesel.core.ocr.RotatedRect
import kotlin.math.max
import kotlin.math.min
import kotlin.math.round

/**
 * Review 3.6.1: the column-extreme hull must return exactly the old hull's rectangle, both on
 * seeded point sets and on the real detector components of the fixture screenshots. The old code
 * is copied unchanged in [OldHotGeometry].
 */
class HotGeometryEquivalenceTest {

    @Test
    fun integerPathMatchesTheOldImplementation() {
        val random = Random(20261211)
        val scratch = HullScratch()
        val sets = edgeCaseSets() + randomComponents(random)
        var boxes = 0
        for ((xs, ys) in sets) {
            val expected = OldHotGeometry.minAreaRect(xs, ys, xs.size)
            assertSame("component $boxes", expected, Geometry.minAreaRect(xs, ys, xs.size))
            assertSame("component $boxes (scratch)", expected, Geometry.minAreaRect(xs, ys, xs.size, scratch))
            assertHull("component $boxes", xs, ys, scratch)
            boxes++
        }
        println("geometry: $boxes seeded components matched the old hull exactly")
        assertTrue("too few components", boxes >= 200)
    }

    @Test
    fun theScratchPathDoesNotAllocatePerBox() {
        val bean = ManagementFactory.getThreadMXBean() as ThreadMXBean
        val random = Random(5)
        val xs = IntArray(3000) { random.nextInt(200) }
        val ys = IntArray(3000) { random.nextInt(200) }
        val scratch = HullScratch()
        repeat(2000) { Geometry.minAreaRect(xs, ys, xs.size, scratch) }
        repeat(2000) { Geometry.minAreaRect(xs, ys, xs.size) }
        val before = bean.currentThreadAllocatedBytes
        repeat(2000) { Geometry.minAreaRect(xs, ys, xs.size, scratch) }
        val scratchBytes = (bean.currentThreadAllocatedBytes - before) / 2000.0
        val beforeAllocating = bean.currentThreadAllocatedBytes
        repeat(2000) { Geometry.minAreaRect(xs, ys, xs.size) }
        val allocatingBytes = (bean.currentThreadAllocatedBytes - beforeAllocating) / 2000.0
        println("minAreaRect allocations: scratch=${scratchBytes}B allocating=${allocatingBytes}B per box")
        assertTrue(
            "the scratch path allocated $scratchBytes B, the allocating path $allocatingBytes B",
            scratchBytes < allocatingBytes / 10,
        )
    }

    @Test
    fun doublePathMatchesTheOldImplementation() {
        val random = Random(424242)
        repeat(400) { round ->
            val n = 1 + random.nextInt(90)
            val xs = DoubleArray(n) { random.nextDouble() * 500.0 - 20.0 }
            val ys = DoubleArray(n) { random.nextDouble() * 300.0 - 20.0 }
            // Duplicated points are common in detector output and exercise the de-duplication.
            for (i in 1 until n) if (random.nextInt(4) == 0) { xs[i] = xs[i - 1]; ys[i] = ys[i - 1] }
            assertSame("doubles $round", OldHotGeometry.minAreaRect(xs, ys), Geometry.minAreaRect(xs, ys))
        }
    }

    @Test
    fun integerPathMatchesOnFixtureDetectorComponents() {
        assumeTrue("OCR fixtures are missing (run tools/fetch_test_models.sh)", Models.available)
        val net = Models.detector.net
        val scratch = HullScratch()
        var total = 0
        var oldNanos = 0L
        var newNanos = 0L
        for (entry in Fixtures.loadManifest()) {
            val image = Fixtures.loadImage("ocr/images/${entry.image}")
            val scale = min(1.0, 960.0 / max(image.width, image.height))
            val dstW = max(32, (round(image.width * scale / 32.0).toInt()) * 32)
            val dstH = max(32, (round(image.height * scale / 32.0).toInt()) * 32)
            val tensor = FloatArray(3 * dstW * dstH)
            ImageOps.resizeToBgrTensor(image, dstW, dstH, tensor)
            val (map, shape) = net.run(tensor, intArrayOf(1, 3, dstH, dstW))
            val probH = shape[shape.size - 2]
            val probW = shape[shape.size - 1]
            val components = detectorComponents(map, probW, probH)
            for ((xs, ys) in components) {
                val t0 = System.nanoTime()
                val expected = OldHotGeometry.minAreaRect(xs, ys, xs.size)
                oldNanos += System.nanoTime() - t0
                val t1 = System.nanoTime()
                val actual = Geometry.minAreaRect(xs, ys, xs.size, scratch)
                newNanos += System.nanoTime() - t1
                assertSame("${entry.image} component $total", expected, actual)
                assertHull("${entry.image} component $total", xs, ys, scratch)
                total++
            }
            println("${entry.image}: ${components.size} detector components checked")
        }
        println("geometry fixture components: $total old=${oldNanos / 1000}us new=${newNanos / 1000}us")
        assertTrue("no detector components came out of the fixtures", total > 10)
    }

    private fun assertHull(label: String, xs: IntArray, ys: IntArray, scratch: HullScratch) {
        val (oldXs, oldYs) = OldHotGeometry.hullPoints(xs, ys, xs.size)
        assertEquals("$label hull size", oldXs.size, scratch.hullSize)
        for (i in oldXs.indices) {
            assertEquals("$label hull x $i", oldXs[i], scratch.hullXs[i], 0.0)
            assertEquals("$label hull y $i", oldYs[i], scratch.hullYs[i], 0.0)
        }
    }

    private fun assertSame(label: String, expected: RotatedRect, actual: RotatedRect) {
        assertEquals("$label cx", expected.cx, actual.cx, 0.0)
        assertEquals("$label cy", expected.cy, actual.cy, 0.0)
        assertEquals("$label width", expected.width, actual.width, 0.0)
        assertEquals("$label height", expected.height, actual.height, 0.0)
        assertEquals("$label angle", expected.angle, actual.angle, 0.0)
    }

    private fun edgeCaseSets(): List<Pair<IntArray, IntArray>> = listOf(
        intArrayOf(3) to intArrayOf(4),
        intArrayOf(3, 3, 3) to intArrayOf(4, 4, 4),
        intArrayOf(2, 9) to intArrayOf(7, 7),
        intArrayOf(5, 5) to intArrayOf(1, 9),
        intArrayOf(5, 5, 5) to intArrayOf(1, 5, 9),
        intArrayOf(0, 1, 2, 3, 4, 5) to intArrayOf(0, 1, 2, 3, 4, 5),
        intArrayOf(0, 2, 4, 6, 8) to intArrayOf(0, 0, 0, 0, 0),
        // Holes in the x range: only every other column has points.
        intArrayOf(0, 0, 2, 2, 4, 4) to intArrayOf(0, 9, 4, 9, 0, 9),
        // Collinear points on the hull edges must not change the corner sequence.
        intArrayOf(0, 0, 0, 5, 10, 10, 10) to intArrayOf(0, 5, 10, 0, 0, 5, 10),
    )

    private fun randomComponents(random: Random): List<Pair<IntArray, IntArray>> {
        val out = ArrayList<Pair<IntArray, IntArray>>()
        repeat(240) { round ->
            when (round % 6) {
                0 -> { // A solid rectangle, like a dense BFS component.
                    val w = 1 + random.nextInt(120)
                    val h = 1 + random.nextInt(120)
                    val x0 = random.nextInt(300)
                    val y0 = random.nextInt(300)
                    out.add(IntArray(w * h) { x0 + it % w } to IntArray(w * h) { y0 + it / w })
                }
                1 -> { // Sparse points with the same small x values.
                    val n = 1 + random.nextInt(400)
                    out.add(
                        IntArray(n) { if (random.nextBoolean()) random.nextInt(200) else random.nextInt(4) } to
                            IntArray(n) { random.nextInt(200) },
                    )
                }
                2 -> { // A diagonal line: all points collinear.
                    val n = 1 + random.nextInt(300)
                    val sx = random.nextInt(200)
                    val sy = random.nextInt(200)
                    out.add(IntArray(n) { sx + it } to IntArray(n) { sy + it })
                }
                3 -> { // One column, many holes.
                    val n = 1 + random.nextInt(200)
                    val x = random.nextInt(100)
                    out.add(IntArray(n) { x } to IntArray(n) { random.nextInt(300) })
                }
                4 -> { // A random walk blob with duplicates.
                    val n = 20 + random.nextInt(500)
                    val xs = IntArray(n)
                    val ys = IntArray(n)
                    var x = random.nextInt(200)
                    var y = random.nextInt(200)
                    for (i in 0 until n) {
                        x = (x + random.nextInt(3) - 1).coerceIn(0, 250)
                        y = (y + random.nextInt(3) - 1).coerceIn(0, 250)
                        xs[i] = x
                        ys[i] = y
                    }
                    out.add(xs to ys)
                }
                else -> { // A mixture: rectangle plus noise, so some x have several points.
                    val w = 4 + random.nextInt(80)
                    val h = 4 + random.nextInt(80)
                    val x0 = random.nextInt(200)
                    val y0 = random.nextInt(200)
                    val extra = random.nextInt(50)
                    val n = w * h + extra
                    val xs = IntArray(n) { if (it < w * h) x0 + it % w else x0 + random.nextInt(w) }
                    val ys = IntArray(n) { if (it < w * h) y0 + it / w else y0 + random.nextInt(h) }
                    out.add(xs to ys)
                }
            }
        }
        return out
    }

    /** The detector's own BFS, without the mean-score reject, so every component is exercised. */
    private fun detectorComponents(map: FloatArray, probW: Int, probH: Int): List<Pair<IntArray, IntArray>> {
        val threshold = DetPost.V5.threshold
        val visited = BooleanArray(probW * probH)
        val queue = IntArray(probW * probH)
        val out = ArrayList<Pair<IntArray, IntArray>>()
        for (start in 0 until probW * probH) {
            if (visited[start] || map[start] <= threshold) continue
            visited[start] = true
            var head = 0
            var tail = 0
            queue[tail++] = start
            var xs = IntArray(4096)
            var ys = IntArray(4096)
            var size = 0
            while (head < tail) {
                val pixel = queue[head++]
                val x = pixel % probW
                val y = pixel / probW
                if (size == xs.size) {
                    xs = xs.copyOf(size * 2)
                    ys = ys.copyOf(size * 2)
                }
                xs[size] = x
                ys[size] = y
                size++
                for (ny in max(0, y - 1)..min(probH - 1, y + 1)) {
                    for (nx in max(0, x - 1)..min(probW - 1, x + 1)) {
                        val next = ny * probW + nx
                        if (!visited[next] && map[next] > threshold) {
                            visited[next] = true
                            queue[tail++] = next
                        }
                    }
                }
            }
            out.add(xs.copyOf(size) to ys.copyOf(size))
        }
        return out
    }
}
