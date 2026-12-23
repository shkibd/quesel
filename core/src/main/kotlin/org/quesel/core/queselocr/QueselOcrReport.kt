package org.quesel.core.queselocr

import org.quesel.core.geom.Quad

/** One word in a probe record, matching the Quesel OCR CLI's JSONL format. */
class QueselOcrProbeWord(val text: String, val quad: Quad, val confidence: Float)

/** One recognised line in a probe record. */
class QueselOcrProbeLine(
    val text: String,
    val quad: Quad,
    val confidence: Float,
    val words: List<QueselOcrProbeWord>,
)

/** One image's JSONL record for the A/B probe. [coldMs] is the first run's latency. */
class QueselOcrProbeRecord(
    val image: String,
    val engine: String,
    val width: Int,
    val height: Int,
    val latencyMs: List<Double>,
    val coldMs: Double?,
    val stages: QueselOcrStageTimes?,
    val lines: List<QueselOcrProbeLine>,
    val missingModels: List<String> = emptyList(),
    val error: String? = null,
)

/**
 * JSONL writer and summary statistics for the Quesel OCR A/B probe. Pure Kotlin so the format and
 * the percentile arithmetic are host-tested without Android.
 */
object QueselOcrReport {
    /** One record in the Quesel OCR CLI format, with the probe's extra cold and error fields. */
    fun recordJson(r: QueselOcrProbeRecord): String = buildString {
        append('{')
        field("image", r.image)
        append(',').field("engine", r.engine)
        append(",\"width\":").append(r.width).append(",\"height\":").append(r.height)
        append(",\"latency_ms\":")
        append(r.latencyMs.joinToString(prefix = "[", postfix = "]") { num(it) })
        append(",\"latency_ms_median\":").append(num(median(r.latencyMs)))
        if (r.coldMs != null) append(",\"cold_ms\":").append(num(r.coldMs))
        val s = r.stages
        if (s != null) {
            append(",\"stages\":{\"decode\":").append(num(s.decodeMs))
            append(",\"det_pre\":").append(num(s.detPreMs))
            append(",\"det_infer\":").append(num(s.detInferMs))
            append(",\"det_post\":").append(num(s.detPostMs))
            append(",\"crop\":").append(num(s.cropMs))
            append(",\"cls\":").append(num(s.clsMs))
            append(",\"load\":").append(num(s.loadMs))
            append(",\"rec\":").append(num(s.recMs))
            append(",\"total\":").append(num(s.totalMs))
            append('}')
        }
        append(",\"lines\":[")
        for ((li, line) in r.lines.withIndex()) {
            if (li > 0) append(',')
            append("{\"text\":").append(str(line.text))
            append(",\"points\":").append(points(line.quad))
            append(",\"confidence\":").append(num(line.confidence.toDouble()))
            append(",\"words\":[")
            for ((wi, word) in line.words.withIndex()) {
                if (wi > 0) append(',')
                append("{\"text\":").append(str(word.text))
                append(",\"points\":").append(points(word.quad))
                append(",\"confidence\":").append(num(word.confidence.toDouble()))
                append('}')
            }
            append("]}")
        }
        append(']')
        if (r.missingModels.isNotEmpty()) {
            append(",\"missing_models\":")
            append(r.missingModels.joinToString(prefix = "[", postfix = "]") { str(it) })
        }
        if (r.error != null) append(",\"error\":").append(str(r.error))
        append('}')
    }

    /**
     * Final summary record: p50, mean and p95 over the per-image median latencies, peak RSS
     * from VmHWM in MB. Empty input yields zeros.
     */
    fun summaryJson(
        engine: String,
        profile: String,
        images: Int,
        medians: List<Double>,
        peakRssMb: Double,
    ): String = buildString {
        append('{')
        append("\"summary\":true")
        append(',').field("engine", engine)
        append(',').field("profile", profile)
        append(",\"images\":").append(images)
        append(",\"p50_ms\":").append(num(percentile(medians, 0.50)))
        append(",\"mean_ms\":").append(num(mean(medians)))
        append(",\"p95_ms\":").append(num(percentile(medians, 0.95)))
        append(",\"peak_rss_mb\":").append(num(peakRssMb))
        append('}')
    }

    /** Median (ordered, average of the two middle values for an even count); 0 when empty. */
    fun median(values: List<Double>): Double = percentile(values, 0.5)

    /** Linear-interpolation percentile; [q] is clamped to 0..1; 0 when [values] is empty. */
    fun percentile(values: List<Double>, q: Double): Double {
        if (values.isEmpty()) return 0.0
        val sorted = values.sorted()
        val p = q.coerceIn(0.0, 1.0)
        val rank = (sorted.size - 1) * p
        val low = rank.toInt()
        val high = (low + 1).coerceAtMost(sorted.size - 1)
        val weight = rank - low
        return sorted[low] + (sorted[high] - sorted[low]) * weight
    }

    /** Arithmetic mean; 0 when empty. */
    fun mean(values: List<Double>): Double =
        if (values.isEmpty()) 0.0 else values.sum() / values.size

    private fun StringBuilder.field(name: String, value: String): StringBuilder {
        append('"').append(name).append("\":").append(str(value))
        return this
    }

    private fun str(s: String): String = buildString(s.length + 2) {
        append('"')
        for (ch in s) {
            when {
                ch == '"' -> append("\\\"")
                ch == '\\' -> append("\\\\")
                ch == '\n' -> append("\\n")
                ch == '\r' -> append("\\r")
                ch == '\t' -> append("\\t")
                ch < ' ' -> append("\\u").append(ch.code.toString(16).padStart(4, '0'))
                else -> append(ch)
            }
        }
        append('"')
    }

    private fun points(q: Quad): String = buildString {
        append('[')
        for (i in 0 until 4) {
            if (i > 0) append(',')
            append('[').append(num(q.xs[i].toDouble())).append(',').append(num(q.ys[i].toDouble())).append(']')
        }
        append(']')
    }

    /** Finite JSON number, rounded to six decimals so float noise does not bloat the files. */
    private fun num(v: Double): String {
        if (!v.isFinite()) return "0"
        val rounded = Math.round(v * 1_000_000.0) / 1_000_000.0
        return if (rounded == Math.rint(rounded) && kotlin.math.abs(rounded) < 1e15) {
            rounded.toLong().toString()
        } else {
            rounded.toString()
        }
    }
}
