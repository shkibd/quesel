package org.quesel.core.verify.ocr

import org.quesel.core.geom.Box

/** The pre-refactor `Geometry.startAtTopLeft` and `Box.clamp` from 17d54e6, for comparison only. */
object OldGeometry {
    fun startAtTopLeft(xs: FloatArray, ys: FloatArray) {
        val idx = (0 until 4).sortedWith(compareBy<Int>({ xs[it] }, { ys[it] }))
        val (l0, l1) = if (ys[idx[0]] <= ys[idx[1]]) idx[0] to idx[1] else idx[1] to idx[0]
        val (r0, r1) = if (ys[idx[2]] <= ys[idx[3]]) idx[2] to idx[3] else idx[3] to idx[2]
        val order = intArrayOf(l0, r0, r1, l1)
        val rx = FloatArray(4) { xs[order[it]] }
        val ry = FloatArray(4) { ys[order[it]] }
        rx.copyInto(xs)
        ry.copyInto(ys)
    }

    /** Throws when the original left/top is outside the image, as the old helper did. */
    fun clamp(box: Box, width: Int, height: Int): Box = Box(
        box.left.coerceIn(0f, width - 1f), box.top.coerceIn(0f, height - 1f),
        box.right.coerceIn(box.left + 1f, width.toFloat()), box.bottom.coerceIn(box.top + 1f, height.toFloat()),
    )
}
