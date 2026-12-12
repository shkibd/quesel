package org.quesel.core.ui

import kotlin.math.pow
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Review 4.2.1 replaces `x.pow(2)` with `x * x` in the distance checks. The JVM must return the
 * same double bits, otherwise the k-means groups and the chosen colours could differ.
 */
class PowSquareTest {
    private fun same(x: Double) {
        assertEquals(
            "pow($x, 2) != $x * $x",
            java.lang.Double.doubleToRawLongBits(x.pow(2)),
            java.lang.Double.doubleToRawLongBits(x * x),
        )
        assertEquals(
            "pow($x, 2.0) != $x * $x",
            java.lang.Double.doubleToRawLongBits(x.pow(2.0)),
            java.lang.Double.doubleToRawLongBits(x * x),
        )
    }

    @Test
    fun `pow square is multiplication for many doubles`() {
        for (value in -100_000..100_000) same(value.toDouble())
        val random = Random(20261211)
        repeat(500_000) { same((random.nextDouble() - 0.5) * 2000.0) }
        repeat(500_000) {
            val bits = random.nextLong()
            // Infinite and NaN values cannot occur in these distances; their payload is not
            // required to match.
            if (((bits ushr 52) and 0x7ffL) != 0x7ffL) same(java.lang.Double.longBitsToDouble(bits))
        }
        repeat(200_000) { same(random.nextDouble() * 255.0) }
    }
}
