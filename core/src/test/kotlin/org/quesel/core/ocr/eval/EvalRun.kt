package org.quesel.core.ocr.eval

import java.io.File
import java.util.Locale

internal object EvalConfigs {
    fun all(): List<EvalConfig> = listOf(
        EvalConfig("base"),
        EvalConfig("det-thr-030", threshold = 0.30f),
        EvalConfig("det-box-050", boxThreshold = 0.50),
        EvalConfig("det-unclip-160", unclip = 1.60),
        EvalConfig("det-unclip-180", unclip = 1.80),
        EvalConfig("maxside-1920", maxSide = 1920),
        EvalConfig("maxside-2400", maxSide = 2400),
        EvalConfig("maxside-1280", maxSide = 1280),
        EvalConfig("filter-len1", filter = FilterMode.LENGTH_1),
        EvalConfig("filter-conf", filter = FilterMode.CONFIDENCE),
        EvalConfig("filter-off", filter = FilterMode.OFF),
        EvalConfig("gate-off", gate = false),
        EvalConfig("latin-only", latinOnly = true),
        EvalConfig("nomerge", lineMerge = false),
    )

    fun select(names: String?): List<EvalConfig> {
        val all = all()
        if (names.isNullOrBlank()) return all
        val wanted = names.split(',').map { it.trim() }.filter { it.isNotEmpty() }
        return all.filter { it.name in wanted }
    }
}

internal class EvalRun(private val screens: List<EvalScreen>, private val configs: List<EvalConfig>) {
    fun run(outPath: String? = null): List<EvalResult> {
        val pipeline = EvalPipeline()
        val results = configs.map { EvalResult(it) }
        for ((index, screen) in screens.withIndex()) {
            val image = pipeline.load(screen)
            println("screen ${index + 1}/${screens.size}: ${screen.id} (${screen.lines.size} GT lines)")
            for (k in configs.indices) results[k].add(pipeline.evaluate(screen, configs[k], image))
            pipeline.finishScreen()
            if (outPath != null) report(results, screens.subList(0, index + 1), outPath)
        }
        return results
    }
}

/** The Markdown report the evaluation writes to `build/ocr-eval.md`. */
internal fun report(results: List<EvalResult>, screens: List<EvalScreen>, outPath: String): String {
    val out = StringBuilder()
    val gtLines = screens.sumOf { it.lines.size }
    out.append("# OCR evaluation\n\n")
    out.append("- fixture set: `core/fixtures/eval` (${screens.size} screens, $gtLines ground-truth lines)\n")
    out.append("- pipeline: desktop ONNX det.onnx + rec_latin.onnx + rec_cyrillic.onnx, ")
    out.append("Balanced gate and filter as `LocalOcr.runAtPriority`, `rows(LineMerge.merge(...))`\n")
    out.append("- rerun: `./gradlew :core:test -Dquesel.ocrEval=true --tests 'org.quesel.core.ocr.eval.*'`\n\n")
    out.append("## Configurations\n\n")
    out.append("| Config | det threshold / box / unclip | maxSide | filter | gate | scripts | merge | screens | ")
    out.append("CER | line CER | recall | precision | Latin calls | Cyrillic calls | det s | rec s |\n")
    out.append("| --- | --- | ---: | --- | --- | --- | --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |\n")
    for (result in results) {
        val c = result.config
        out.append("| ").append(c.name)
            .append(" | ").append(f2(c.threshold)).append(" / ").append(f2(c.boxThreshold.toFloat()))
            .append(" / ").append(f2(c.unclip.toFloat()))
            .append(" | ").append(c.maxSide)
            .append(" | ").append(c.filter.id)
            .append(" | ").append(if (c.effectiveGate) "on" else "off")
            .append(" | ").append(if (c.latinOnly) "latin" else "latin+cyrillic")
            .append(" | ").append(if (c.lineMerge) "on" else "off")
            .append(" | ").append(result.scores.size)
            .append(" | ").append(pct(result.wholeCer))
            .append(" | ").append(pct(result.lineCer))
            .append(" | ").append(pct(result.recall))
            .append(" | ").append(pct(result.precision))
            .append(" | ").append(result.latinCalls)
            .append(" | ").append(result.cyrillicCalls)
            .append(" | ").append(String.format(Locale.ROOT, "%.1f", result.detNanos / 1e9))
            .append(" | ").append(String.format(Locale.ROOT, "%.1f", result.recNanos / 1e9))
            .append(" |\n")
    }
    out.append("\nCER is edit distance over the whole screen text in reading order; line CER covers ")
    out.append("matched GT lines only; recall/precision count a GT line matched when a final line ")
    out.append("overlaps it with IoU >= 0.5. Times are this desktop harness (wall time excluding ")
    out.append("model load), not phone times.\n\n")

    val base = results.firstOrNull { it.config.name == "base" }
    val latinOnly = results.firstOrNull { it.config.name == "latin-only" }
    if (base != null && latinOnly != null) {
        out.append("## Both readers vs Latin only (same detector)\n\n")
        out.append(lineDiff(base, latinOnly))
        out.append("\n")
    }
    if (base != null) {
        out.append("## Error breakdown (base)\n\n")
        out.append(breakdown(base).markdown())
        out.append("\n## Worst screens (base)\n\n")
        out.append(worstScreens(base))
    }
    File(outPath).parentFile?.mkdirs()
    File(outPath).writeText(out.toString())
    return out.toString()
}

/** Multiset difference of final line texts, per screen, between two configurations. */
private fun lineDiff(main: EvalResult, other: EvalResult): String {
    val out = StringBuilder()
    out.append("Lines that `").append(main.config.name).append("` has and `")
        .append(other.config.name).append("` does not (and the reverse):\n\n")
    out.append("| Screen | only in ").append(main.config.name).append(" | only in ")
        .append(other.config.name).append(" |\n| --- | --- | --- |\n")
    var shown = 0
    for (score in main.scores) {
        val second = other.scores.firstOrNull { it.screen.id == score.screen.id } ?: continue
        val a = score.out.map { it.text }
        val b = second.out.map { it.text }
        val onlyA = difference(a, b)
        val onlyB = difference(b, a)
        if (onlyA.isEmpty() && onlyB.isEmpty()) continue
        out.append("| ").append(score.screen.id).append(" | ")
            .append(onlyA.joinToString("<br>") { "'" + it.replace("|", "\\|") + "'" }.ifEmpty { "—" })
            .append(" | ")
            .append(onlyB.joinToString("<br>") { "'" + it.replace("|", "\\|") + "'" }.ifEmpty { "—" })
            .append(" |\n")
        shown++
    }
    if (shown == 0) out.append("| — | no difference | no difference |\n")
    return out.toString()
}

/** [left]'s texts minus [right]'s, as multisets (so a doubled line still counts once). */
private fun difference(left: List<String>, right: List<String>): List<String> {
    val remaining = right.toMutableList()
    val out = ArrayList<String>()
    for (text in left) {
        val index = remaining.indexOf(text)
        if (index >= 0) remaining.removeAt(index) else out.add(text)
    }
    return out
}

private fun pct(value: Double): String = String.format(Locale.ROOT, "%.2f%%", value * 100)

private fun f2(value: Float): String = String.format(Locale.ROOT, "%.2f", value)
