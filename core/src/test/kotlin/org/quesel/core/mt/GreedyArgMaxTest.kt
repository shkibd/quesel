package org.quesel.core.mt

import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Random

/**
 * The 3.2 argmax replaced a per-id scan with a bulk row copy and a primitive loop; it must pick
 * exactly the id the old scan picked: banned and bad-word ids never win, a tie keeps the lowest
 * id.
 */
class GreedyArgMaxTest {

    /** The loop from before 3.2, kept as the reference: skip the banned ids, take a strictly higher score. */
    private fun oldArgMax(logits: FloatArray, banned: Set<Int>, bad: Set<Int>): Int {
        var bestId = 0
        var bestScore = Float.NEGATIVE_INFINITY
        for (id in logits.indices) {
            if (id in bad || id in banned) continue
            val score = logits[id]
            if (score > bestScore) {
                bestScore = score
                bestId = id
            }
        }
        return bestId
    }

    @Test
    fun matchesOldScanOnRandomLogitsWithTies() {
        val random = Random(7)
        repeat(300) { round ->
            val size = 1 + random.nextInt(128)
            // A small value range makes ties common, which is where the lowest-index rule shows.
            val logits = FloatArray(size) { (random.nextInt(7) - 3).toFloat() }
            val banned = (0 until size).filter { random.nextInt(5) == 0 }
            val bad = (0 until size).filter { random.nextInt(5) == 0 }
            val expected = oldArgMax(logits, banned.toSet(), bad.toSet())
            val actual = greedyArgMax(logits.copyOf(), banned.toIntArray(), bad.toIntArray())
            assertEquals("round $round, size $size, banned $banned, bad $bad", expected, actual)
        }
    }

    @Test
    fun tiesKeepTheLowestId() {
        assertEquals(0, greedyArgMax(floatArrayOf(2f, 2f, 2f), IntArray(0), IntArray(0)))
        assertEquals(1, greedyArgMax(floatArrayOf(2f, 2f, 1f), intArrayOf(0), IntArray(0)))
        assertEquals(2, greedyArgMax(floatArrayOf(1f, 2f, 2f), IntArray(0), intArrayOf(1)))
    }

    @Test
    fun aBannedMaximumDoesNotWin() {
        assertEquals(1, greedyArgMax(floatArrayOf(9f, 3f), intArrayOf(0), IntArray(0)))
        assertEquals(0, greedyArgMax(floatArrayOf(9f, 3f), IntArray(0), intArrayOf(1)))
    }

    @Test
    fun allBannedMatchesTheOldScan() {
        assertEquals(0, greedyArgMax(floatArrayOf(1f, 2f), intArrayOf(0, 1), IntArray(0)))
        assertEquals(0, oldArgMax(floatArrayOf(1f, 2f), setOf(0, 1), emptySet()))
    }

    @Test
    fun onlyTheFirstBannedCountEntriesAreBanned() {
        // A reused scratch array has stale ids past the count; they must not affect the scan.
        assertEquals(2, greedyArgMax(floatArrayOf(9f, 3f, 8f), intArrayOf(0, 2), 1, IntArray(0)))
    }
}
