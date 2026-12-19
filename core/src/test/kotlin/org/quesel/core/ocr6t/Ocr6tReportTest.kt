package org.quesel.core.ocr6t

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.quesel.core.geom.Quad
import org.quesel.core.ocr.JsonParser

class Ocr6tReportTest {
    private fun quad(l: Float, t: Float, r: Float, b: Float) =
        Quad(floatArrayOf(l, r, r, l), floatArrayOf(t, t, b, b))

    @Test
    fun percentilesAndMedianInterpolate() {
        val v = listOf(10.0, 20.0, 30.0, 40.0)
        assertEquals(25.0, Ocr6tReport.median(v), 1e-9)
        assertEquals(0.0, Ocr6tReport.percentile(emptyList(), 0.95), 1e-9)
        assertEquals(10.0, Ocr6tReport.percentile(v, 0.0), 1e-9)
        assertEquals(40.0, Ocr6tReport.percentile(v, 1.0), 1e-9)
        assertEquals(25.0, Ocr6tReport.percentile(v, 0.5), 1e-9)
        // rank = 3 * 0.95 = 2.85 -> 30 + (40 - 30) * 0.85
        assertEquals(38.5, Ocr6tReport.percentile(v, 0.95), 1e-9)
        assertEquals(55.0, Ocr6tReport.mean(listOf(10.0, 30.0, 125.0)), 1e-9)
        assertEquals(0.0, Ocr6tReport.mean(emptyList()), 1e-9)
        assertEquals(30.0, Ocr6tReport.median(listOf(40.0, 10.0, 30.0)), 1e-9)
    }

    @Test
    fun recordMatchesTheCliFormat() {
        val line = Ocr6tProbeLine("a \"quoted\"\ntext", quad(1f, 2f, 30f, 12f), 0.9f, listOf(
            Ocr6tProbeWord("a", quad(1f, 2f, 5f, 12f), 0.95f),
            Ocr6tProbeWord("quoted", quad(6f, 2f, 20f, 12f), 0.85f),
        ))
        val stages = Ocr6tStageTimes(1.0, 2.0, 3.0, 4.0, 5.0, 6.0, 7.0, 8.0, 36.0)
        val record = Ocr6tProbeRecord(
            "img.png", "ocr6t", 100, 50, listOf(30.0, 20.0), 30.0, stages, listOf(line),
            missingModels = listOf("v6_small_rec_fg"),
        )
        val parsed = JsonParser(Ocr6tReport.recordJson(record)).parse() as Map<*, *>
        assertEquals("img.png", parsed["image"])
        assertEquals("ocr6t", parsed["engine"])
        assertEquals(100, (parsed["width"] as Number).toInt())
        assertEquals(50, (parsed["height"] as Number).toInt())
        assertEquals(listOf(30.0, 20.0), (parsed["latency_ms"] as List<*>).map { (it as Number).toDouble() })
        assertEquals(25.0, (parsed["latency_ms_median"] as Number).toDouble(), 1e-9)
        assertEquals(30.0, (parsed["cold_ms"] as Number).toDouble(), 1e-9)
        val s = parsed["stages"] as Map<*, *>
        assertEquals(36.0, (s["total"] as Number).toDouble(), 1e-9)
        val lines = parsed["lines"] as List<*>
        assertEquals(1, lines.size)
        val l = lines[0] as Map<*, *>
        assertEquals("a \"quoted\"\ntext", l["text"])
        assertEquals(0.9, (l["confidence"] as Number).toDouble(), 1e-6)
        val points = l["points"] as List<*>
        assertEquals(4, points.size)
        assertEquals(1.0, ((points[0] as List<*>)[0] as Number).toDouble(), 1e-9)
        val words = l["words"] as List<*>
        assertEquals(2, words.size)
        assertEquals("quoted", (words[1] as Map<*, *>)["text"])
        assertEquals(listOf("v6_small_rec_fg"), parsed["missing_models"])
    }

    @Test
    fun recordWithErrorAndSummaryHaveRequiredFields() {
        val failed = Ocr6tProbeRecord(
            "bad.png", "classic", 10, 20, emptyList(), null, null, emptyList(),
            error = "no models",
        )
        val parsed = JsonParser(Ocr6tReport.recordJson(failed)).parse() as Map<*, *>
        assertEquals("no models", parsed["error"])
        assertTrue(!parsed.containsKey("cold_ms"))
        assertTrue(!parsed.containsKey("stages"))

        val summary = JsonParser(
            Ocr6tReport.summaryJson("classic", "balanced", 3, listOf(10.0, 20.0, 30.0), 123.5),
        ).parse() as Map<*, *>
        assertEquals(true, summary["summary"])
        assertEquals("classic", summary["engine"])
        assertEquals("balanced", summary["profile"])
        assertEquals(3, (summary["images"] as Number).toInt())
        assertEquals(20.0, (summary["p50_ms"] as Number).toDouble(), 1e-9)
        assertEquals(20.0, (summary["mean_ms"] as Number).toDouble(), 1e-9)
        assertEquals(29.0, (summary["p95_ms"] as Number).toDouble(), 1e-9)
        assertEquals(123.5, (summary["peak_rss_mb"] as Number).toDouble(), 1e-9)
        assertNotNull(summary)
    }
}
