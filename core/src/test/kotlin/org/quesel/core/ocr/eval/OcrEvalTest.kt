package org.quesel.core.ocr.eval

import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Ground-truthed OCR evaluation. It is excluded from the normal test run unless
 * `-Dquesel.ocrEval=true` is passed to Gradle; a missing eval set or model fixture skips it.
 */
class OcrEvalTest {
    @Test
    fun evaluateGroundTruth() {
        assumeTrue(
            "set -Dquesel.ocrEval=true to run the OCR evaluation",
            System.getProperty("quesel.ocrEval") == "true",
        )
        val all = EvalData.load()
        val wanted = System.getProperty("quesel.ocrEval.screens")
            ?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }
        val selected = if (wanted.isNullOrEmpty()) all else all.filter { it.id in wanted }
        assumeTrue("no evaluation screen matches the requested names", selected.isNotEmpty())
        val limit = System.getProperty("quesel.ocrEval.limit")?.toIntOrNull()
        val screens = if (limit != null && limit > 0) selected.take(limit) else selected
        val configs = EvalConfigs.select(System.getProperty("quesel.ocrEval.configs"))
        assumeTrue("no evaluation configuration matches the requested names", configs.isNotEmpty())
        println("OCR evaluation: ${screens.size} screens, ${configs.size} configurations")
        val out = System.getProperty("quesel.ocrEvalOut") ?: "build/ocr-eval.md"
        val results = EvalRun(screens, configs).run(out)
        println(report(results, screens, out))
    }
}
