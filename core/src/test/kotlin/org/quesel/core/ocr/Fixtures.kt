package org.quesel.core.ocr

import ai.onnxruntime.OrtEnvironment
import java.io.File
import javax.imageio.ImageIO

internal object Fixtures {
    val root: File = File(System.getProperty("quesel.fixtures") ?: "core/fixtures")

    fun file(relativePath: String): File = File(root, relativePath)

    fun loadImage(relativePath: String): ArgbImage {
        val buffered = ImageIO.read(file(relativePath))
            ?: error("cannot decode image $relativePath")
        val width = buffered.width
        val height = buffered.height
        val pixels = IntArray(width * height)
        buffered.getRGB(0, 0, width, height, pixels, 0, width)
        return ArgbImage(width, height, pixels)
    }

    fun loadManifest(): List<GroundTruthImage> {
        val text = file("ocr/images/manifest.json").readText()
        @Suppress("UNCHECKED_CAST")
        val entries = JsonParser(text).parse() as List<Any?>
        return entries.map { entry ->
            @Suppress("UNCHECKED_CAST")
            val map = entry as Map<String, Any?>
            val lines = map.getValue("lines") as List<Any?>
            GroundTruthImage(
                image = map.getValue("image") as String,
                lines = lines.map { line ->
                    @Suppress("UNCHECKED_CAST")
                    val lineMap = line as Map<String, Any?>
                    val box = (lineMap.getValue("box") as List<Any?>)
                        .map { (it as Number).toInt() }
                        .toIntArray()
                    GroundTruthLine(lineMap.getValue("text") as String, box)
                },
            )
        }
    }
}

internal object Models {
    private val detFile = Fixtures.file("ocr/det.onnx")
    private val recFile = Fixtures.file("ocr/rec_latin.onnx")
    private val dictFile = Fixtures.file("ocr/rec_latin.yml")
    private val imageDir = Fixtures.file("ocr/images")

    val available: Boolean =
        detFile.isFile && recFile.isFile && dictFile.isFile &&
            File(imageDir, "manifest.json").isFile &&
            listOf("light_ui.png", "dark_ui.png", "colored.png").all { File(imageDir, it).isFile }

    private fun environment() = OrtEnvironment.getEnvironment()

    val detector: PaddleDetector by lazy {
        PaddleDetector(OrtNet(environment().createSession(detFile.absolutePath)))
    }

    val recognizer: PaddleRecognizer by lazy {
        PaddleRecognizer(
            OrtNet(environment().createSession(recFile.absolutePath)),
            PaddleDict.parseYaml(dictFile.readText()),
        )
    }

    /** Detect + recognize + reading order, as the app's [org.quesel.core.ocr.TextLayout] consumers see it. */
    fun run(image: ArgbImage, maxSide: Int = 960): List<TextLine> =
        TextLayout.readingOrder(recognizer.recognize(image, detector.detect(image, maxSide)))
}

internal data class GroundTruthLine(val text: String, val box: IntArray)

internal data class GroundTruthImage(val image: String, val lines: List<GroundTruthLine>)

/** Tiny JSON reader used only by the tests (core itself must not depend on a JSON library). */
internal class JsonParser(private val text: String) {
    private var position = 0

    fun parse(): Any? {
        skipWhitespace()
        val value = parseValue()
        skipWhitespace()
        require(position == text.length) { "trailing JSON at $position" }
        return value
    }

    private fun parseValue(): Any? {
        skipWhitespace()
        require(position < text.length) { "unexpected end of JSON" }
        return when (text[position]) {
            '{' -> parseObject()
            '[' -> parseArray()
            '"' -> parseString()
            't' -> { expect("true"); true }
            'f' -> { expect("false"); false }
            'n' -> { expect("null"); null }
            else -> parseNumber()
        }
    }

    private fun parseObject(): Map<String, Any?> {
        expect("{")
        val result = LinkedHashMap<String, Any?>()
        skipWhitespace()
        if (peek() == '}') {
            position++
            return result
        }
        while (true) {
            skipWhitespace()
            val key = parseString()
            skipWhitespace()
            expect(":")
            result[key] = parseValue()
            skipWhitespace()
            when (peek()) {
                ',' -> position++
                '}' -> { position++; return result }
                else -> error("expected ',' or '}' at $position")
            }
        }
    }

    private fun parseArray(): List<Any?> {
        expect("[")
        val result = ArrayList<Any?>()
        skipWhitespace()
        if (peek() == ']') {
            position++
            return result
        }
        while (true) {
            result.add(parseValue())
            skipWhitespace()
            when (peek()) {
                ',' -> position++
                ']' -> { position++; return result }
                else -> error("expected ',' or ']' at $position")
            }
        }
    }

    private fun parseString(): String {
        expect("\"")
        val result = StringBuilder()
        while (true) {
            require(position < text.length) { "unterminated string" }
            val c = text[position++]
            when (c) {
                '"' -> return result.toString()
                '\\' -> {
                    require(position < text.length) { "unterminated escape" }
                    when (val escape = text[position++]) {
                        '"' -> result.append('"')
                        '\\' -> result.append('\\')
                        '/' -> result.append('/')
                        'b' -> result.append('\b')
                        'f' -> result.append('\u000C')
                        'n' -> result.append('\n')
                        'r' -> result.append('\r')
                        't' -> result.append('\t')
                        'u' -> {
                            val code = text.substring(position, position + 4).toInt(16)
                            position += 4
                            result.append(code.toChar())
                        }
                        else -> error("unknown escape \\$escape")
                    }
                }
                else -> result.append(c)
            }
        }
    }

    private fun parseNumber(): Double {
        val start = position
        while (position < text.length) {
            val c = text[position]
            if (c == '-' || c == '+' || c == '.' || c == 'e' || c == 'E' || c.isDigit()) {
                position++
            } else {
                break
            }
        }
        return text.substring(start, position).toDouble()
    }

    private fun skipWhitespace() {
        while (position < text.length && text[position].isWhitespace()) position++
    }

    private fun peek(): Char {
        require(position < text.length) { "unexpected end of JSON" }
        return text[position]
    }

    private fun expect(value: String) {
        require(text.startsWith(value, position)) { "expected '$value' at $position" }
        position += value.length
    }
}
