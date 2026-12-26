package org.quesel.core.live

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.random.Random

/**
 * Finds how the content of a screen moved from one frame to the next. A screen can move in several
 * ways at once: a list scrolls while its title bar stays, or a map is zoomed below its search
 * field. Each way has to be supported by many points that agree on it.
 */
object Motions {
    private class Match(val x: Float, val y: Float, val toX: Float, val toY: Float)

    /** The ways found, the best supported first; standing still is always among them. */
    fun between(a: Sight, b: Sight): List<Motion> {
        if (a.luma.width != b.luma.width || a.luma.height != b.luma.height) return emptyList()
        val from = a.corners; val to = b.corners
        if (from.count < SUPPORT || to.count < SUPPORT) return listOf(Motion.STILL)
        var left = matches(from, a.marks, to, b.marks)
        val out = ArrayList<Motion>()
        var explained = 0
        while (out.size < MOST) {
            val m = shift(left) ?: break
            val rest = left.filterNot { near(m, it) }
            explained += left.size - rest.size
            out += m; left = rest
        }
        // Zoomed content is described at the size it has now; only looked for when much is left unexplained.
        if (explained < from.count * EXPLAINED) zoomed(from, a.smooth, to, b.marks, out)?.let { out += it }
        if (out.none { it.still }) out += Motion.STILL
        return out
    }

    private fun matches(from: Corners, a: LongArray, to: Corners, b: LongArray): List<Match> {
        val out = ArrayList<Match>(from.count)
        val w = Corners.WORDS
        for (i in 0 until from.count) {
            var best = Int.MAX_VALUE; var second = Int.MAX_VALUE; var at = -1
            for (j in 0 until to.count) {
                var d = 0
                for (k in 0 until w) { d += java.lang.Long.bitCount(a[i * w + k] xor b[j * w + k]); if (d >= second) break }
                if (d < best) { second = best; best = d; at = j } else if (d < second) second = d
            }
            // One clear answer: the same letter further down the page fits nearly as well.
            if (best <= FAR && best < second * CLEAR) out += Match(from.x[i].toFloat(), from.y[i].toFloat(), to.x[at].toFloat(), to.y[at].toFloat())
        }
        return out
    }

    /** The shift that most of [matches] agree on, measured finer than a pixel; null when too few do. */
    private fun shift(matches: List<Match>): Motion? {
        val votes = HashMap<Long, Int>()
        for (m in matches) {
            val vx = Math.floorDiv(Math.round(m.toX - m.x), BIN); val vy = Math.floorDiv(Math.round(m.toY - m.y), BIN)
            // Into the neighbours as well: a shift on the border of two bins must not lose half its votes.
            for (ox in 0..1) for (oy in 0..1) votes.merge(key(vx + ox, vy + oy), 1, Int::plus)
        }
        val top = votes.maxByOrNull { it.value }?.takeIf { it.value >= SUPPORT } ?: return null
        val cx = (top.key shr 32).toInt() * BIN; val cy = top.key.toInt() * BIN
        val agree = matches.filter { abs(it.toX - it.x - cx) <= BIN && abs(it.toY - it.y - cy) <= BIN }
        if (agree.size < SUPPORT) return null
        val dx = agree.sumOf { (it.toX - it.x).toDouble() } / agree.size; val dy = agree.sumOf { (it.toY - it.y).toDouble() } / agree.size
        // What stands still does so exactly; a hair's breadth would make boxes creep.
        return Motion(1f, if (abs(dx) < STILL) 0f else dx.toFloat(), if (abs(dy) < STILL) 0f else dy.toFloat())
    }

    private fun key(x: Int, y: Int) = (x.toLong() shl 32) or (y.toLong() and 0xffffffffL)

    private fun near(m: Motion, p: Match) = abs(m.x(p.x) - p.toX) <= NEAR && abs(m.y(p.y) - p.toY) <= NEAR

    /** Content that got larger or smaller: the size at which most points are found again, then its exact measure. */
    private fun zoomed(all: Corners, sa: Smooth, to: Corners, target: LongArray, known: List<Motion>): Motion? {
        val from = all.some(SAMPLE)
        var best: Motion? = null; var most = SUPPORT - 1
        for (s in SIZES) {
            val found = matches(from, from.describe(sa, s), to, target).filter { m -> known.none { near(it, m) } }
            if (found.size < SUPPORT) continue
            val m = agreed(found) ?: continue
            val n = found.count { near(m, it) }
            if (n > most) { most = n; best = refined(m, found) }
        }
        // Now that the size is known, far more points are found again. Over the width of a screen a
        // hundredth off is as much as a letter.
        return best?.let { m ->
            val near = matches(all, all.describe(sa, m.scale), to, target).filter { abs(m.x(it.x) - it.toX) <= CLOSE && abs(m.y(it.y) - it.toY) <= CLOSE }
            (if (near.size >= SUPPORT) agreed(near) else null)?.let { refined(it, near) } ?: m
        }
    }

    /** Two points give a size and a place; the pair that most others agree with wins. */
    private fun agreed(found: List<Match>): Motion? {
        val r = Random(found.size)
        var best: Motion? = null; var most = 0
        repeat(TRIES) {
            val p = found[r.nextInt(found.size)]; val q = found[r.nextInt(found.size)]
            val was = hypot(p.x - q.x, p.y - q.y)
            if (was < APART) return@repeat
            val s = hypot(p.toX - q.toX, p.toY - q.toY) / was
            if (s !in LEAST..LARGEST) return@repeat
            val m = Motion(s, p.toX - p.x * s, p.toY - p.y * s)
            if (!near(m, q)) return@repeat // turned, not zoomed
            val n = found.count { near(m, it) }
            if (n > most) { most = n; best = m }
        }
        return best
    }

    /** The least squares fit to everything that agrees with [m]. */
    private fun refined(m: Motion, found: List<Match>): Motion {
        val ok = found.filter { near(m, it) }
        val mx = ok.sumOf { it.x.toDouble() } / ok.size; val my = ok.sumOf { it.y.toDouble() } / ok.size
        val tx = ok.sumOf { it.toX.toDouble() } / ok.size; val ty = ok.sumOf { it.toY.toDouble() } / ok.size
        val top = ok.sumOf { (it.x - mx) * (it.toX - tx) + (it.y - my) * (it.toY - ty) }
        val bottom = ok.sumOf { (it.x - mx) * (it.x - mx) + (it.y - my) * (it.y - my) }
        if (bottom < 1.0) return m
        val s = top / bottom
        return Motion(s.toFloat(), (tx - mx * s).toFloat(), (ty - my * s).toFloat())
    }

    /** So many points have to agree before content counts as moved. */
    private const val SUPPORT = 10
    /** Ways a screen can move at once: a title bar, two lists side by side, a floating window. */
    private const val MOST = 4
    /** With this share of the points explained there is no zoomed area worth looking for. */
    private const val EXPLAINED = 0.4f
    private const val SAMPLE = 300
    private const val FAR = 60
    private const val CLEAR = 0.8f
    private const val BIN = 2
    private const val NEAR = 2.5f
    private const val CLOSE = 8f
    private const val STILL = 0.35f
    private const val TRIES = 400
    private const val APART = 24f
    private const val LEAST = 0.3f
    private const val LARGEST = 3.2f
    private val SIZES = floatArrayOf(1.2f, 0.83f, 1.45f, 0.69f, 1.75f, 0.57f, 2.1f, 0.48f, 2.5f, 0.4f)
}
