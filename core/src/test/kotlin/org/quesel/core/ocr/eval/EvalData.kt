package org.quesel.core.ocr.eval

import java.io.File
import org.junit.Assume.assumeTrue
import org.quesel.core.ocr.Fixtures
import org.quesel.core.ocr.JsonParser

/** One ground-truthed visual line: exact text and its ink box in image pixels. */
internal class EvalLine(val text: String, val box: FloatArray)

/** One ground-truthed screenshot and the visual lines the generator drew on it. */
internal class EvalScreen(
    val id: String,
    val group: String,
    val file: File,
    val lines: List<EvalLine>,
    val tags: List<String>,
)

internal object EvalData {
    /**
     * Loads `eval/gt_synth.json` with its `eval/synth` images and `eval/gt_real.json` with its
     * `eval/real` images. Every file it opens is assumed present, so a missing eval set skips the
     * evaluation instead of failing the normal test run.
     */
    fun load(): List<EvalScreen> {
        val out = ArrayList<EvalScreen>()
        out += loadGroup("synth", "eval/gt_synth.json", "eval")
        out += loadGroup("real", "eval/gt_real.json", "eval")
        assumeTrue("the OCR evaluation set is empty", out.isNotEmpty())
        return out
    }

    private fun loadGroup(group: String, json: String, prefix: String): List<EvalScreen> {
        val file = Fixtures.file(json)
        assumeTrue("$json is missing (the OCR evaluation set is not installed)", file.isFile)
        val root = JsonParser(file.readText()).parse()
        val map = asMap(root)
        val screens = map["screens"] as? List<*> ?: error("$json has no screens array")
        return screens.map { raw ->
            val screen = asMap(raw)
            val relative = screen["file"] as? String ?: error("$json screen without file")
            val image = Fixtures.file("$prefix/$relative")
            assumeTrue("${image.path} is missing (the OCR evaluation set is incomplete)", image.isFile)
            val lines = (screen["lines"] as? List<*> ?: emptyList<Any?>()).map { lineRaw ->
                val line = asMap(lineRaw)
                val text = line["text"] as? String ?: error("$json line without text")
                val box = (line["bbox"] as? List<*> ?: line["box"] as? List<*>)
                    ?: error("$json line without a box")
                EvalLine(text, FloatArray(box.size) { (box[it] as Number).toFloat() })
            }
            val tags = (screen["tags"] as? List<*>)?.mapNotNull { it as? String } ?: emptyList()
            EvalScreen(
                id = screen["id"] as? String ?: relative,
                group = group,
                file = image,
                lines = lines,
                tags = tags,
            )
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun asMap(value: Any?): Map<String, Any?> =
        value as? Map<String, Any?> ?: error("expected a JSON object, got ${value?.javaClass}")
}
