package org.quesel.core.vision

import org.junit.Assert.assertEquals
import org.junit.Test
import org.quesel.core.geom.Box
import kotlin.random.Random

/** The one-pass grouping in [PicoDet.nms] must return the old algorithm's detections in its order. */
class PicoDetNmsOrderTest {
    /** The old `map{}.distinct()` plus per-class `filter`, copied as the reference. */
    private fun oldNms(dets: List<PicoDet.Detection>, threshold: Float = 0.45f): List<PicoDet.Detection> {
        if (dets.size < 2) return dets
        val out = ArrayList<PicoDet.Detection>(dets.size)
        for (label in dets.map { it.label }.distinct()) {
            val group = dets.filter { it.label == label }.sortedByDescending { it.score }
            val kept = ArrayList<PicoDet.Detection>()
            for (d in group) if (kept.none { it.box.iou(d.box) > threshold }) kept += d
            out += kept
        }
        return out
    }

    @Test
    fun returnsTheOldAlgorithmDetectionsInTheSameOrder() {
        val random = Random(20261211)
        repeat(500) {
            val dets = List(random.nextInt(0, 40)) {
                val x = random.nextFloat() * 300f
                val y = random.nextFloat() * 300f
                PicoDet.Detection(
                    Box(x, y, x + 2f + random.nextFloat() * 60f, y + 2f + random.nextFloat() * 60f),
                    random.nextFloat(),
                    random.nextInt(0, 80),
                )
            }
            assertEquals("nms changed the detections or their order", oldNms(dets), PicoDet.nms(dets))
        }
    }
}
