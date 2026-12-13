package org.quesel.core.net

import org.quesel.core.json.MiniJson
import org.quesel.core.ocr.TextLine

/**
 * The result of one walk of a Cloud Vision `TEXT_DETECTION` answer: the recognised lines in the
 * coordinates of the image that was sent, or the reason the answer must be requested again.
 *
 * Parsing and validation are the same walk: the parser only keeps a word once it has read every
 * shape it depends on, so an answer cannot pass the check and then fail the parse.
 */
sealed class CloudVisionRead {
    /** A complete answer, with or without recognised text, as immutable image-space lines. */
    class Text(val lines: List<TextLine>) : CloudVisionRead()

    /** No `responses` list, or an empty one: the provider did not answer the one image sent. */
    object Empty : CloudVisionRead()

    /** The JSON, or the shape the parser walks, is not what a Vision answer looks like. */
    data class Malformed(val reason: String) : CloudVisionRead()

    /** The provider answered with a per-image [error] instead of annotations. */
    data class ImageError(val message: String) : CloudVisionRead()

    companion object {
        fun parse(json: String): CloudVisionRead {
            val root = try {
                MiniJson.parse(json)
            } catch (e: IllegalArgumentException) {
                // Malformed JSON is the expected failure this read exists for.
                return Malformed(e.message ?: "not JSON")
            }
            val body = root as? Map<*, *> ?: return Malformed("not a JSON object")
            val responses = body["responses"] as? List<*> ?: return Empty
            if (responses.isEmpty()) return Empty
            val response = responses[0] as? Map<*, *> ?: return Malformed("a response is not an object")
            (response["error"] as? Map<*, *>)?.let { error ->
                return ImageError(error["message"]?.toString().orEmpty())
            }
            val pages = (response["fullTextAnnotation"] as? Map<*, *>)?.get("pages") as? List<*>
                ?: return Text(emptyList())
            val lines = ArrayList<TextLine>()
            var paragraphs = 0
            for (page in pages) {
                val pageFields = page as? Map<*, *> ?: return Malformed("a page is not an object")
                for (block in pageFields["blocks"] as? List<*> ?: continue) {
                    val blockFields = block as? Map<*, *> ?: return Malformed("a block is not an object")
                    for (paragraph in blockFields["paragraphs"] as? List<*> ?: continue) {
                        val paragraphFields = paragraph as? Map<*, *> ?: return Malformed("a paragraph is not an object")
                        val words = ArrayList<CloudVisionWord>()
                        for (word in paragraphFields["words"] as? List<*> ?: continue) {
                            val wordFields = word as? Map<*, *> ?: return Malformed("a word is not an object")
                            val symbols = wordFields["symbols"] as? List<*> ?: emptyList<Any?>()
                            val text = StringBuilder()
                            for (symbol in symbols) {
                                val symbolFields = symbol as? Map<*, *> ?: return Malformed("a symbol is not an object")
                                text.append(symbolFields["text"]?.toString().orEmpty())
                            }
                            val vertices = (wordFields["boundingBox"] as? Map<*, *>)?.get("vertices") as? List<*>
                            if (vertices != null && vertices.size == 4) {
                                for (vertex in vertices) {
                                    if (vertex !is Map<*, *>) return Malformed("a vertex is not an object")
                                }
                            }
                            // A word without a usable box cannot be placed; the previous parser skipped it too.
                            val box = box(vertices) ?: continue
                            words += CloudVisionWord(text.toString(), breakAfter(symbols), box.xs, box.ys)
                        }
                        lines += CloudVisionLines.join(words, paragraphs++)
                    }
                }
            }
            return Text(lines)
        }

        /**
         * The break after a word is on its last symbol. A missing or unknown type joins without
         * a space: Vision leaves the property out where it detected no break.
         */
        private fun breakAfter(symbols: List<*>): CloudVisionBreak {
            val last = symbols.lastOrNull() as? Map<*, *> ?: return CloudVisionBreak.NONE
            val property = last["property"] as? Map<*, *> ?: return CloudVisionBreak.NONE
            val detected = property["detectedBreak"] as? Map<*, *> ?: return CloudVisionBreak.NONE
            return when (detected["type"]?.toString()) {
                "SPACE", "SURE_SPACE" -> CloudVisionBreak.SPACE
                "EOL_SURE_SPACE", "LINE_BREAK" -> CloudVisionBreak.LINE
                "HYPHEN" -> CloudVisionBreak.HYPHEN
                else -> CloudVisionBreak.NONE
            }
        }

        private class Box(val xs: FloatArray, val ys: FloatArray)

        /** The word's four vertices as image pixels; null when the answer has no usable box. */
        private fun box(vertices: List<*>?): Box? {
            if (vertices == null || vertices.size != 4) return null
            val xs = FloatArray(4) { number((vertices[it] as Map<*, *>)["x"]) }
            val ys = FloatArray(4) { number((vertices[it] as Map<*, *>)["y"]) }
            return Box(xs, ys)
        }

        /** A vertex coordinate as the old parser read it: a number, a numeric string, or 0 when absent. */
        private fun number(value: Any?): Float = when (value) {
            is Number -> value.toFloat()
            is String -> value.toFloatOrNull() ?: 0f
            else -> 0f
        }
    }
}
