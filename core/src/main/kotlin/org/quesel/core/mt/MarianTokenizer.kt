package org.quesel.core.mt

/**
 * Marian-side tokenization: SentencePiece source pieces, vocabulary decoding, and the sentence
 * and chunk boundaries the translator walks. No ONNX here, so it is cheap to test.
 */
internal class MarianTokenizer(
    private val source: SentencePiece,
    private val vocab: MarianVocab,
) {
    /** A sentence or line plus the separator that followed it in the source text. */
    data class Segment(val text: String, val separator: String)

    /** Source text -> ids: optional target-language token, SentencePiece pieces, then EOS. */
    fun encode(text: String, targetLangToken: String? = null): LongArray {
        val pieces = source.encode(text)
        val prefix = if (targetLangToken != null) 1 else 0
        val ids = LongArray(prefix + pieces.size + 1)
        var index = 0
        if (targetLangToken != null) {
            ids[index++] = vocab.idOf(targetLangToken).toLong()
        }
        for (piece in pieces) {
            ids[index++] = vocab.idOf(piece).toLong()
        }
        ids[index] = vocab.eosId.toLong()
        return ids
    }

    /** ids -> text like `tokenizer.decode(skip_special_tokens=True)`. */
    fun decode(ids: IntArray): String {
        val sb = StringBuilder(ids.size * 4)
        for (id in ids) {
            if (id == vocab.unkId || id == vocab.eosId || id == vocab.padId) continue
            sb.append(vocab.pieceOf(id))
        }
        return sb.toString().replace('\u2581', ' ').trim()
    }

    /** Sentences and lines in order; the tail never follows a separator. */
    fun segments(text: String): List<Segment> {
        val result = ArrayList<Segment>()
        var start = 0
        for (match in BOUNDARY.findAll(text)) {
            val part = text.substring(start, match.range.first)
            if (part.isNotBlank()) {
                result.add(Segment(part, match.value))
            }
            start = match.range.last + 1
        }
        if (start < text.length) {
            val tail = text.substring(start)
            if (tail.isNotBlank()) result.add(Segment(tail, " "))
        }
        return result
    }

    /**
     * Source text split at [MAX_CHUNK_TOKENS] pieces; [text] itself when it fits, an empty list
     * when it has no pieces. Later chunks are joined back to text because the model caps input.
     */
    fun chunks(text: String): List<String> {
        val pieces = source.encode(text)
        if (pieces.isEmpty()) return emptyList()
        if (pieces.size <= MAX_CHUNK_TOKENS) return listOf(text)

        val result = ArrayList<String>()
        var offset = 0
        while (offset < pieces.size) {
            val end = minOf(offset + MAX_CHUNK_TOKENS, pieces.size)
            val chunk = pieces.subList(offset, end).joinToString("")
                .replace('\u2581', ' ')
                .trim()
            if (chunk.isNotEmpty()) result.add(chunk)
            offset = end
        }
        return result
    }

    companion object {
        private const val MAX_CHUNK_TOKENS = 400

        /** Sentence and line boundaries; compiled once, not once per translated line. */
        private val BOUNDARY = Regex("(?<=[.!?])\\s+|\\r\\n|\\r|\\n")
    }
}
