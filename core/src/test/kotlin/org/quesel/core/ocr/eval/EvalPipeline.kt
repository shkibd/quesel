package org.quesel.core.ocr.eval

import ai.onnxruntime.OrtEnvironment
import java.io.File
import java.util.IdentityHashMap
import javax.imageio.ImageIO
import org.junit.Assume.assumeTrue
import org.quesel.core.ocr.ArgbImage
import org.quesel.core.ocr.DetPost
import org.quesel.core.ocr.Fixtures
import org.quesel.core.ocr.LineMerge
import org.quesel.core.ocr.OrtNet
import org.quesel.core.ocr.PaddleDetector
import org.quesel.core.ocr.PaddleDict
import org.quesel.core.ocr.PaddleRecognizer
import org.quesel.core.ocr.Quad
import org.quesel.core.ocr.ScriptMerge
import org.quesel.core.ocr.ScriptReadGate
import org.quesel.core.ocr.TextLine

/**
 * Runs the real desktop pipeline (the same core classes the app runs through ncnn) for one
 * evaluation configuration. Detection is cached per screen and detector key; the Latin reader
 * runs over every box, while the Cyrillic reader runs lazily on the boxes the gate (or an
 * ungated variant) actually asks for. That mirrors the app's Balanced path and keeps the sweep
 * affordable on a shared desktop.
 */
internal class EvalPipeline {
    private val env = OrtEnvironment.getEnvironment()

    private val detFile = model("ocr/det.onnx")
    private val latinOnnx = model("ocr/rec_latin.onnx")
    private val latinYml = model("ocr/rec_latin.yml")
    private val cyrillicOnnx = model("ocr/rec_cyrillic.onnx")
    private val cyrillicYml = model("ocr/rec_cyrillic.yml")

    private val detNet = OrtNet(env.createSession(detFile.absolutePath))
    private val latin = PaddleRecognizer(
        OrtNet(env.createSession(latinOnnx.absolutePath)),
        PaddleDict.parseYaml(latinYml.readText()),
    )
    private val cyrillic = PaddleRecognizer(
        OrtNet(env.createSession(cyrillicOnnx.absolutePath)),
        PaddleDict.parseYaml(cyrillicYml.readText()),
    )

    /** detector key -> one detection plus the readings this configuration asked for. */
    private val cache = HashMap<DetKey, ReadResult>()

    fun load(screen: EvalScreen): ArgbImage = loadImage(screen.file)

    fun finishScreen() = cache.clear()

    fun evaluate(screen: EvalScreen, config: EvalConfig, image: ArgbImage): ScreenScore {
        val read = cache.getOrPut(config.det) { readAll(image, config.det) }
        val quads = read.quads
        var latinCalls = 0
        var cyrillicCalls = 0
        var recNanos = 0L

        fun take(source: ScriptRead, boxes: List<Quad>): List<TextLine> {
            val out = ArrayList<TextLine>(boxes.size)
            for (quad in boxes) source.get(quad)?.let { out.add(it) }
            recNanos += source.nanosOf(boxes)
            return out
        }

        val best: List<TextLine> = when {
            config.latinOnly -> {
                latinCalls = quads.size
                recNanos += read.latin.nanosOf(quads)
                quads.mapNotNull { read.latin.get(it) }
            }
            config.effectiveGate -> {
                val result = ScriptReadGate.read(quads) { cyrillicReader, boxes ->
                    if (boxes.isEmpty()) return@read emptyList()
                    if (cyrillicReader) cyrillicCalls += boxes.size else latinCalls += boxes.size
                    take(if (cyrillicReader) read.cyrillic else read.latin, boxes)
                }
                ScriptMerge.merge(listOf(org.quesel.core.ocr.Script.LATIN to result.latin, org.quesel.core.ocr.Script.CYRILLIC to result.cyrillic))
            }
            else -> {
                latinCalls = quads.size
                cyrillicCalls = quads.size
                val latinLines = quads.mapNotNull { read.latin.get(it) }
                val cyrillicLines = quads.mapNotNull { read.cyrillic.get(it) }
                recNanos += read.latin.nanosOf(quads) + read.cyrillic.nanosOf(quads)
                ScriptMerge.merge(listOf(org.quesel.core.ocr.Script.LATIN to latinLines, org.quesel.core.ocr.Script.CYRILLIC to cyrillicLines))
            }
        }

        val kept = best.filter { config.filter.keep(it) }
        val merged = if (config.lineMerge) LineMerge.merge(kept) else kept
        val out = rows(merged).flatten()
        return score(screen, out, best, latinCalls, cyrillicCalls, read.detNanos, recNanos)
    }

    private fun readAll(image: ArgbImage, key: DetKey): ReadResult {
        val post = DetPost(key.threshold, key.boxThreshold, key.unclip)
        val detector = PaddleDetector(detNet, post)
        val t0 = System.nanoTime()
        val quads = detector.detect(image, key.maxSide)
        val detNanos = System.nanoTime() - t0
        val latinRead = ScriptRead(latin, image)
        latinRead.all(quads)
        return ReadResult(quads, detNanos, latinRead, ScriptRead(cyrillic, image))
    }

    /** A reader that runs ONNX only when a quad is actually needed, and caches the answer. */
    private class ScriptRead(private val recognizer: PaddleRecognizer, private val image: ArgbImage) {
        private val byQuad = IdentityHashMap<Quad, TextLine?>()
        private val nanos = IdentityHashMap<Quad, Long>()

        fun get(quad: Quad): TextLine? {
            if (byQuad.containsKey(quad)) return byQuad[quad]
            val one = ArrayList<Quad>(1)
            one.add(quad)
            val t = System.nanoTime()
            val line = recognizer.recognize(image, one).firstOrNull()
            nanos[quad] = System.nanoTime() - t
            byQuad[quad] = line
            return line
        }

        fun all(quads: List<Quad>) {
            for (quad in quads) get(quad)
        }

        fun nanosOf(quads: List<Quad>): Long {
            var total = 0L
            for (quad in quads) total += nanos[quad] ?: 0L
            return total
        }
    }

    private class ReadResult(
        val quads: List<Quad>,
        val detNanos: Long,
        val latin: ScriptRead,
        val cyrillic: ScriptRead,
    )

    private fun loadImage(file: File): ArgbImage {
        val buffered = ImageIO.read(file) ?: error("cannot decode ${file.path}")
        val width = buffered.width
        val height = buffered.height
        val pixels = IntArray(width * height)
        buffered.getRGB(0, 0, width, height, pixels, 0, width)
        return ArgbImage(width, height, pixels)
    }

    private fun model(relative: String): File {
        val file = Fixtures.file(relative)
        assumeTrue("${file.path} is missing (the OCR fixtures are not installed)", file.isFile)
        return file
    }
}
