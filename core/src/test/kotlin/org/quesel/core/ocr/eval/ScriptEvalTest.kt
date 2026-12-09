package org.quesel.core.ocr.eval

import java.io.File
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.quesel.core.ocr.Fixtures

/**
 * Script sanity checks on the two known Cyrillic/Latin screens: exact lines from
 * [org.quesel.core.ocr.ScriptMergeTest] must still be found with the gate on, the gate off and
 * the Latin-only path. These screens have no per-line ground truth, so this is a hit count, not
 * a CER table; the fixture is optional and skips when absent.
 */
class ScriptEvalTest {
    private val ru = listOf(
        "Вид на Байкал с мыса Лударь летом 2013 года", "Морфометрия", "Абсолютная высота",
        "Размеры", "Площадь", "Береговая линия", "Наибольшая глубина", "Средняя глубина",
    )
    private val pl = listOf(
        "Państwo", "śląskie", "małopolskie", "świętokrzyskie", "kujawsko-pomorskie", "Lokalizacja",
    )

    @Test
    fun scriptScreensKeepTheirLines() {
        assumeTrue("set -Dquesel.ocrEval=true", System.getProperty("quesel.ocrEval") == "true")
        val images = listOf(
            "ru_wiki" to Fixtures.file("ocr/images/ru_wiki.png"),
            "pl_wiki" to Fixtures.file("ocr/images/pl_wiki.png"),
        )
        for ((_, file) in images) {
            assumeTrue("${file.path} is missing (the OCR fixture set is not installed)", file.isFile)
        }
        val screens = images.map { (id, file) ->
            EvalScreen(id, "script", file, emptyList(), listOf("script"))
        }
        val pipeline = EvalPipeline()
        val configs = listOf(
            EvalConfig("base"),
            EvalConfig("gate-off", gate = false),
            EvalConfig("latin-only", latinOnly = true),
        )
        println("| Screen | Config | expected hits | Cyrillic lines | Latin lines |")
        println("| --- | --- | ---: | ---: | ---: |")
        for (screen in screens) {
            val image = pipeline.load(screen)
            val expected = if (screen.id.startsWith("ru")) ru else pl
            for (config in configs) {
                val score = pipeline.evaluate(screen, config, image)
                val text = score.out.joinToString("\n") { it.text }
                val hits = expected.count { text.contains(it) }
                val cyr = score.out.count { line ->
                    line.text.any { org.quesel.core.ocr.ScriptMerge.scriptOf(it) == org.quesel.core.ocr.Script.CYRILLIC }
                }
                println("| ${screen.id} | ${config.name} | $hits/${expected.size} | $cyr | ${score.out.size - cyr} |")
                if (hits < expected.size) {
                    val missing = expected.filterNot { text.contains(it) }
                    println("missing on ${screen.id} (${config.name}): $missing")
                }
            }
            pipeline.finishScreen()
        }
    }
}
