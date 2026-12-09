package org.quesel.core.ocr

import ai.onnxruntime.OrtEnvironment
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Latin + Cyrillic models over the same screen: each line must come from the right model. */
class ScriptMergeTest {
    private val env = OrtEnvironment.getEnvironment()

    private fun recognizer(script: String): PaddleRecognizer? {
        val onnx = Fixtures.file("ocr/rec_$script.onnx"); val yml = Fixtures.file("ocr/rec_$script.yml")
        if (!onnx.isFile || !yml.isFile || !Models.available) return null
        return PaddleRecognizer(OrtNet(env.createSession(onnx.path)), PaddleDict.parseYaml(yml.readText()))
    }

    private val detector by lazy { PaddleDetector(OrtNet(env.createSession(Fixtures.file("ocr/det.onnx").path))) }

    private fun read(image: String): String {
        val latin = recognizer("latin"); val cyrillic = recognizer("cyrillic")
        assumeTrue("needs rec_latin and rec_cyrillic fixtures", latin != null && cyrillic != null)
        val img = Fixtures.loadImage("ocr/images/$image")
        val quads = detector.detect(img, 1280)
        val merged = ScriptMerge.merge(listOf(
            Script.LATIN to checkNotNull(latin).recognize(img, quads),
            Script.CYRILLIC to checkNotNull(cyrillic).recognize(img, quads),
        ))
        return merged.joinToString("\n") { it.text }
    }

    @Test
    fun russianLinesAreNotLostToBlankLatinReadings() {
        val text = read("ru_wiki.png")
        for (want in listOf("Вид на Байкал с мыса Лударь летом 2013 года", "Морфометрия", "Абсолютная высота",
                "Размеры", "Площадь", "Береговая линия", "Наибольшая глубина", "Средняя глубина")) {
            assertTrue("missing '$want' in:\n$text", text.contains(want))
        }
    }

    @Test
    fun polishDiacriticsComeFromTheLatinModel() {
        val text = read("pl_wiki.png")
        for (want in listOf("Państwo", "śląskie", "małopolskie", "świętokrzyskie", "kujawsko-pomorskie", "Lokalizacja")) {
            assertTrue("missing '$want' in:\n$text", text.contains(want))
        }
    }

    @Test
    fun scoringPrefersFullReadingsAndScreenScript() {
        fun line(t: String, c: Float, q: Quad) = TextLine(t, q, c, FloatArray(t.length))
        val q1 = Quad(floatArrayOf(0f, 10f, 10f, 0f), floatArrayOf(0f, 0f, 5f, 5f))
        val q2 = Quad(floatArrayOf(0f, 10f, 10f, 0f), floatArrayOf(9f, 9f, 14f, 14f))
        val merged = ScriptMerge.merge(listOf(
            Script.LATIN to listOf(line("  ", 0.99f, q1), line("matopolskie", 0.5f, q2)),
            Script.CYRILLIC to listOf(line("Наибольшая глубина", 0.98f, q1), line("matopolskie", 1.0f, q2)),
        ))
        assertTrue(merged[0].text == "Наибольшая глубина")
    }
}
