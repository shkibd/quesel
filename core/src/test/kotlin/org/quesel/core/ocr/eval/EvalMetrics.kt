package org.quesel.core.ocr.eval

import org.quesel.core.ocr.DetPost
import org.quesel.core.ocr.Quad
import org.quesel.core.ocr.TextLine

/** The final short-text filter as it ships, and the variants the sweep compares. */
internal enum class FilterMode(val id: String) {
    CURRENT("current"),
    LENGTH_1("len>1"),
    CONFIDENCE("conf>=0.5"),
    OFF("off"),
    ;

    fun keep(line: TextLine): Boolean = when (this) {
        CURRENT -> line.confidence >= 0.5f && (line.text.trim().length > 2 || line.confidence >= 0.85f)
        LENGTH_1 -> line.confidence >= 0.5f && (line.text.trim().length > 1 || line.confidence >= 0.85f)
        CONFIDENCE -> line.confidence >= 0.5f
        OFF -> true
    }
}

/** One point of the parameter sweep. */
internal class EvalConfig(
    val name: String,
    val threshold: Float = DetPost.V5.threshold,
    val boxThreshold: Double = DetPost.V5.boxThreshold,
    val unclip: Double = DetPost.V5.unclipRatio,
    val maxSide: Int = 1600,
    val filter: FilterMode = FilterMode.CURRENT,
    val gate: Boolean = true,
    val latinOnly: Boolean = false,
    val lineMerge: Boolean = true,
) {
    val det: DetKey get() = DetKey(threshold, boxThreshold, unclip, maxSide)

    /** The app gates only on Balanced (both readers) at a full-screen or selection cap. */
    val effectiveGate: Boolean get() = gate && !latinOnly && (maxSide == 1600 || maxSide == 1280)
}

/** Everything the detector post-processing needs; cache key for one detection pass. */
internal data class DetKey(val threshold: Float, val boxThreshold: Double, val unclip: Double, val maxSide: Int)

/** A GT line's box as a [TextLine], for row ordering and matching only. */
internal fun evalLine(text: String, box: FloatArray): TextLine = TextLine(
    text,
    Quad(floatArrayOf(box[0], box[2], box[2], box[0]), floatArrayOf(box[1], box[1], box[3], box[3])),
    1f,
    FloatArray(text.length),
)

/**
 * The app's row grouping ([org.quesel.ml.LocalOcr.rows]): vertical centres overlapping, rows
 * top-down, each row left-to-right. Copied here because the app module is not on the core test
 * classpath; the evaluation must report text in the same order the app returns it.
 */
internal fun rows(lines: List<TextLine>): List<List<TextLine>> {
    if (lines.isEmpty()) return emptyList()
    val keyed = lines.map { RowLine(it, it.quad.bounds()) }.sortedBy { (it.bounds[1] + it.bounds[3]) / 2 }
    val out = ArrayList<MutableList<RowLine>>()
    for (k in keyed) {
        val b = k.bounds
        val c = (b[1] + b[3]) / 2
        val h = b[3] - b[1]
        val row = out.lastOrNull()?.takeIf { r ->
            val rb = r[0].bounds
            kotlin.math.abs((rb[1] + rb[3]) / 2 - c) < 0.5f * minOf(h, rb[3] - rb[1])
        }
        if (row != null) row.add(k) else out.add(mutableListOf(k))
    }
    out.forEach { r -> r.sortWith(compareBy { it.bounds[0] }) }
    return out.map { r -> r.map { it.line } }
}

private class RowLine(val line: TextLine, val bounds: FloatArray)

/** Ground-truth lines in the pipeline's reading order. */
internal fun gtInReadingOrder(screen: EvalScreen): List<TextLine> =
    rows(screen.lines.map { evalLine(it.text, it.box) }).flatten()

/** One GT line paired with the output line that overlaps it, or null when it was lost. */
internal class MatchedLine(val gt: TextLine, val out: TextLine?, val iou: Float)

internal class ScreenScore(
    val screen: EvalScreen,
    val out: List<TextLine>,
    val raw: List<TextLine>,
    val matched: List<MatchedLine>,
    val outputLines: Int,
    val matchedOutput: Int,
    val wholeEdits: Int,
    val gtChars: Int,
    val lineEdits: Int,
    val matchedChars: Int,
    val latinCalls: Int,
    val cyrillicCalls: Int,
    val detNanos: Long,
    val recNanos: Long,
) {
    val matchedGt: Int get() = matched.count { it.out != null }
}

/** Maximum edit distance and the aligned pairs are all this needs; plain DP, no allocation tricks. */
internal fun editDistance(left: String, right: String): Int {
    if (left.isEmpty()) return right.length
    if (right.isEmpty()) return left.length
    var previous = IntArray(right.length + 1) { it }
    var current = IntArray(right.length + 1)
    for (i in 1..left.length) {
        current[0] = i
        val c = left[i - 1]
        for (j in 1..right.length) {
            val substitution = if (c == right[j - 1]) 0 else 1
            current[j] = minOf(previous[j] + 1, current[j - 1] + 1, previous[j - 1] + substitution)
        }
        val swap = previous
        previous = current
        current = swap
    }
    return previous[right.length]
}

/** Best one-to-one overlap match per GT line: greedy by highest IoU, as the fixture tests do. */
internal fun matchLines(gt: List<TextLine>, out: List<TextLine>): List<MatchedLine> {
    val used = BooleanArray(out.size)
    return gt.map { expected ->
        var best = -1
        var bestIou = 0f
        val b = expected.quad.bounds()
        for (i in out.indices) {
            if (used[i]) continue
            val iou = iou(b, out[i].quad.bounds())
            if (iou > bestIou) {
                bestIou = iou
                best = i
            }
        }
        val picked = if (best >= 0 && bestIou >= 0.5f) {
            used[best] = true
            out[best]
        } else {
            null
        }
        MatchedLine(expected, picked, if (picked == null) 0f else bestIou)
    }
}

internal fun iou(expected: FloatArray, actual: FloatArray): Float {
    val left = maxOf(expected[0], actual[0])
    val top = maxOf(expected[1], actual[1])
    val right = minOf(expected[2], actual[2])
    val bottom = minOf(expected[3], actual[3])
    val intersection = maxOf(0f, right - left) * maxOf(0f, bottom - top)
    val expectedArea = (expected[2] - expected[0]) * (expected[3] - expected[1])
    val actualArea = (actual[2] - actual[0]) * (actual[3] - actual[1])
    val union = expectedArea + actualArea - intersection
    return if (union <= 0f) 0f else intersection / union
}

/** Whole-screen text of [lines] in reading order, one line per joined entry. */
internal fun joinedText(inOrder: List<TextLine>): String = inOrder.joinToString("\n") { it.text }

/** Scores one screen for one configuration. */
internal fun score(screen: EvalScreen, out: List<TextLine>, raw: List<TextLine>,
                   latinCalls: Int, cyrillicCalls: Int, detNanos: Long, recNanos: Long): ScreenScore {
    val orderedGt = gtInReadingOrder(screen)
    val matched = matchLines(orderedGt, out)
    var lineEdits = 0
    var matchedChars = 0
    for (m in matched) {
        val actual = m.out ?: continue
        lineEdits += editDistance(m.gt.text, actual.text)
        matchedChars += m.gt.text.length
    }
    val gtText = joinedText(orderedGt)
    val outText = joinedText(out)
    return ScreenScore(
        screen = screen,
        out = out,
        raw = raw,
        matched = matched,
        outputLines = out.size,
        matchedOutput = matched.count { it.out != null },
        wholeEdits = editDistance(gtText, outText),
        gtChars = gtText.length,
        lineEdits = lineEdits,
        matchedChars = matchedChars,
        latinCalls = latinCalls,
        cyrillicCalls = cyrillicCalls,
        detNanos = detNanos,
        recNanos = recNanos,
    )
}

/** Aggregated metrics of one configuration over the screens it ran. */
internal class EvalResult(val config: EvalConfig) {
    val scores = ArrayList<ScreenScore>()
    var wholeEdits = 0L
    var gtChars = 0L
    var lineEdits = 0L
    var matchedChars = 0L
    var gtLines = 0
    var matchedGt = 0
    var outputLines = 0
    var matchedOutput = 0
    var latinCalls = 0L
    var cyrillicCalls = 0L
    var detNanos = 0L
    var recNanos = 0L

    fun add(score: ScreenScore) {
        scores += score
        wholeEdits += score.wholeEdits
        gtChars += score.gtChars
        lineEdits += score.lineEdits
        matchedChars += score.matchedChars
        gtLines += score.matched.size
        matchedGt += score.matchedGt
        outputLines += score.outputLines
        matchedOutput += score.matchedOutput
        latinCalls += score.latinCalls
        cyrillicCalls += score.cyrillicCalls
        detNanos += score.detNanos
        recNanos += score.recNanos
    }

    val wholeCer: Double get() = if (gtChars == 0L) 0.0 else wholeEdits.toDouble() / gtChars
    val lineCer: Double get() = if (matchedChars == 0L) 0.0 else lineEdits.toDouble() / matchedChars
    val recall: Double get() = if (gtLines == 0) 0.0 else matchedGt.toDouble() / gtLines
    val precision: Double get() = if (outputLines == 0) 0.0 else matchedOutput.toDouble() / outputLines
    val seconds: Double get() = (detNanos + recNanos) / 1e9
    val calls: Long get() = latinCalls + cyrillicCalls
}
