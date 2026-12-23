package org.quesel.core.ui

import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

class EdgePullTest {
    private fun isPull(vararg path: Pair<Float, Float>): Boolean {
        val xs = path.map { it.first }; val ys = path.map { it.second }
        return EdgePull.isPull(xs.last() - xs.first(), ys.last() - ys.first(), xs.max() - xs.min(), ys.max() - ys.min())
    }

    @Test fun aSwipeAwayFromTheEdgeIsAPull() {
        assertEquals(true, isPull(540f to 3f, 560f to 700f))
        assertEquals("a short one", true, isPull(540f to 3f, 541f to 40f))
        assertEquals("with a drift", true, isPull(300f to 20f, 380f to 200f, 480f to 420f))
        assertEquals("up from the bottom", true, isPull(500f to 2300f, 520f to 1900f))
    }

    @Test fun circlesAndOtherStrokesAreNot() {
        assertEquals("no movement yet", false, isPull(540f to 3f))
        assertEquals("along the top", false, isPull(100f to 40f, 900f to 80f))
        val circle = Array(40) { i ->
            val a = -PI / 2 + 2 * PI * i / 39
            Pair((500 + 200 * cos(a)).toFloat(), (260 + 200 * sin(a)).toFloat())
        }
        assertEquals("a circle that starts at the top", false, isPull(*circle))
        assertEquals("an open one", false, isPull(*circle.copyOf(30).requireNoNulls()))
    }
}
