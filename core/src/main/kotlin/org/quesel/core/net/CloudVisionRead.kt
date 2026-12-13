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
        /**
         * The lowest confidence the reader still accepts as text (the translation filter keeps
         * 0.5 and above). A line whose place the answer could not give is marked here: still
         * read, but never presented as exact geometry.
         */
        private const val LOW_CONFIDENCE = 0.5f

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
                        val ranges = ArrayList<IntRange>()
                        val boxes = ArrayList<Box?>()
                        val symbols = ArrayList<Symbol>()
                        for (word in paragraphFields["words"] as? List<*> ?: continue) {
                            val wordFields = word as? Map<*, *> ?: return Malformed("a word is not an object")
                            val wordSymbols = wordFields["symbols"] as? List<*> ?: emptyList<Any?>()
                            val start = symbols.size
                            for (symbol in wordSymbols) {
                                val symbolFields = symbol as? Map<*, *> ?: return Malformed("a symbol is not an object")
                                val property = symbolFields["property"] as? Map<*, *>
                                val detected = property?.get("detectedBreak") as? Map<*, *>
                                val type = breakType(detected)
                                // A prefix mark sits before its symbol, a suffix mark after it.
                                val prefix = detected != null && detected["isPrefix"] == true
                                val symbolVertices = (symbolFields["boundingBox"] as? Map<*, *>)?.get("vertices") as? List<*>
                                if (symbolVertices != null && symbolVertices.size == 4) {
                                    for (vertex in symbolVertices) {
                                        if (vertex !is Map<*, *>) return Malformed("a symbol vertex is not an object")
                                    }
                                }
                                symbols += Symbol(
                                    symbolFields["text"]?.toString().orEmpty(),
                                    if (prefix) type else CloudVisionBreak.NONE,
                                    if (prefix) CloudVisionBreak.NONE else type,
                                    box(symbolVertices),
                                )
                            }
                            val vertices = (wordFields["boundingBox"] as? Map<*, *>)?.get("vertices") as? List<*>
                            if (vertices != null && vertices.size == 4) {
                                for (vertex in vertices) {
                                    if (vertex !is Map<*, *>) return Malformed("a vertex is not an object")
                                }
                            }
                            ranges += start until symbols.size
                            // A word without a usable box cannot be placed; its breaks still
                            // separate the words around it.
                            boxes += box(vertices)
                        }
                        lines += CloudVisionLines.join(placedWords(symbols, ranges, boxes), paragraphs++)
                    }
                }
            }
            return Text(lines)
        }

        /**
         * The break before every symbol: its own prefix mark merged with the suffix mark of the
         * symbol before it, so a boundary Vision reported on both sides counts once. Boundary 0
         * is the start of the paragraph and has nothing to separate.
         */
        private fun boundaries(symbols: List<Symbol>): Array<CloudVisionBreak> =
            Array(symbols.size) { i ->
                if (i == 0) CloudVisionBreak.NONE else merge(symbols[i - 1].suffix, symbols[i].prefix)
            }

        /**
         * The paragraph's placed words, with prefix and suffix marks turned into the [CloudVisionWord.next]
         * breaks the line joiner consumes. A break inside a word splits it, so no boundary is lost,
         * and each piece gets the best box the answer gives it (see [placedPiece]).
         * A word without a box contributes no text, but its breaks still separate its neighbours.
         */
        private fun placedWords(symbols: List<Symbol>, ranges: List<IntRange>, boxes: List<Box?>): List<CloudVisionWord> {
            if (symbols.isEmpty()) return emptyList()
            val boundaries = boundaries(symbols)
            val placed = BooleanArray(symbols.size)
            for (w in ranges.indices) {
                if (boxes[w] != null && joinedText(symbols, ranges[w]) != null) {
                    for (i in ranges[w]) placed[i] = true
                }
            }
            val out = ArrayList<CloudVisionWord>()
            for (w in ranges.indices) {
                val box = boxes[w] ?: continue
                val range = ranges[w]
                if (range.isEmpty()) continue
                joinedText(symbols, range) ?: continue
                var start = range.first
                // A piece after a line break inside the word sits on the next line; without its
                // own box nothing says where that line starts.
                var crossed = false
                for (i in range.first + 1..range.last) {
                    val breakHere = boundaries[i]
                    if (breakHere == CloudVisionBreak.NONE) continue
                    val text = joinedText(symbols, start until i)
                    if (text != null) out += placedPiece(box, symbols, range, start, i - 1, text, breakHere, crossed)
                    if (breakHere == CloudVisionBreak.LINE || breakHere == CloudVisionBreak.HYPHEN) crossed = true
                    start = i
                }
                val next = gapAfter(boundaries, placed, range.last + 1)
                val text = joinedText(symbols, start..range.last)
                if (text != null) {
                    out += if (start == range.first) CloudVisionWord(text, next, box.xs, box.ys)
                    else placedPiece(box, symbols, range, start, range.last, text, next, crossed)
                }
            }
            return out
        }

        /**
         * One piece of a split word with the closest box the answer provides: the first and last
         * symbols' own boxes when every symbol of the piece has one (Vision sends them beside the
         * word box, and they keep a rotated word's direction); otherwise the word box cut by the
         * symbols' share along its reading direction, for a piece on the word's first line;
         * otherwise the whole word box at [LOW_CONFIDENCE], because a line break without symbol
         * boxes leaves the next line's place unknown and a precise-looking box would be a lie.
         */
        private fun placedPiece(
            word: Box, symbols: List<Symbol>, wordRange: IntRange,
            start: Int, end: Int, text: String, next: CloudVisionBreak, crossed: Boolean,
        ): CloudVisionWord {
            val firstBox = symbols[start].box
            val lastBox = symbols[end].box
            if (firstBox != null && lastBox != null && (start..end).all { symbols[it].box != null }) {
                return CloudVisionWord(
                    text, next,
                    floatArrayOf(firstBox.xs[0], lastBox.xs[1], lastBox.xs[2], firstBox.xs[3]),
                    floatArrayOf(firstBox.ys[0], lastBox.ys[1], lastBox.ys[2], firstBox.ys[3]),
                )
            }
            if (crossed) return CloudVisionWord(text, next, word.xs, word.ys, LOW_CONFIDENCE)
            val size = wordRange.last - wordRange.first + 1
            val from = (start - wordRange.first).toFloat() / size
            val to = (end - wordRange.first + 1).toFloat() / size
            return CloudVisionWord(
                text, next,
                floatArrayOf(
                    mix(word.xs[0], word.xs[1], from), mix(word.xs[0], word.xs[1], to),
                    mix(word.xs[3], word.xs[2], to), mix(word.xs[3], word.xs[2], from),
                ),
                floatArrayOf(
                    mix(word.ys[0], word.ys[1], from), mix(word.ys[0], word.ys[1], to),
                    mix(word.ys[3], word.ys[2], to), mix(word.ys[3], word.ys[2], from),
                ),
            )
        }

        /** A point [t] of the way from [a] to [b], both as fractions of the word box edges. */
        private fun mix(a: Float, b: Float, t: Float): Float = a + (b - a) * t

        /** The text of symbols [range], or null when there is nothing that can be placed. */
        private fun joinedText(symbols: List<Symbol>, range: IntRange): String? {
            if (range.isEmpty()) return null
            val text = StringBuilder()
            for (i in range) text.append(symbols[i].text)
            return if (text.isEmpty()) null else text.toString()
        }

        /**
         * The break between a piece ending before [from] and the next placed symbol, merging every
         * boundary in between: breaks of unplaced words must still separate the placed ones.
         */
        private fun gapAfter(boundaries: Array<CloudVisionBreak>, placed: BooleanArray, from: Int): CloudVisionBreak {
            var breakHere = CloudVisionBreak.NONE
            var i = from
            while (i < boundaries.size) {
                breakHere = merge(breakHere, boundaries[i])
                if (placed[i]) break
                i++
            }
            return breakHere
        }

        /** One boundary reported twice is one break; line and hyphen breaks beat a plain space. */
        private fun merge(a: CloudVisionBreak, b: CloudVisionBreak): CloudVisionBreak = when {
            a == CloudVisionBreak.HYPHEN || b == CloudVisionBreak.HYPHEN -> CloudVisionBreak.HYPHEN
            a == CloudVisionBreak.LINE || b == CloudVisionBreak.LINE -> CloudVisionBreak.LINE
            a == CloudVisionBreak.SPACE || b == CloudVisionBreak.SPACE -> CloudVisionBreak.SPACE
            else -> CloudVisionBreak.NONE
        }

        /** A missing or unknown type joins without a space: Vision leaves it out where it detected no break. */
        private fun breakType(detected: Map<*, *>?): CloudVisionBreak = when (detected?.get("type")?.toString()) {
            "SPACE", "SURE_SPACE" -> CloudVisionBreak.SPACE
            "EOL_SURE_SPACE", "LINE_BREAK" -> CloudVisionBreak.LINE
            "HYPHEN" -> CloudVisionBreak.HYPHEN
            else -> CloudVisionBreak.NONE
        }

        private class Symbol(val text: String, val prefix: CloudVisionBreak, val suffix: CloudVisionBreak, val box: Box?)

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
