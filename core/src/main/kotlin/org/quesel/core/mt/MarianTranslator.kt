package org.quesel.core.mt

import ai.onnxruntime.OrtSession

/**
 * Greedy Opus-MT translation over the split ONNX encoder and merged decoder exported by
 * `transformers` (`decoder_model_merged`, `use_cache_branch`).
 */
class MarianTranslator(
    encoder: OrtSession,
    decoder: OrtSession,
    sourceSpm: SentencePiece,
    vocab: MarianVocab,
    config: MarianConfig,
) {
    private val tokenizer = MarianTokenizer(sourceSpm, vocab)
    private val generator = MarianGenerator(encoder, decoder, vocab, config)

    /** Source text -> ids: optional target-language token, SentencePiece pieces, then EOS. */
    fun encode(text: String, targetLangToken: String? = null): LongArray =
        tokenizer.encode(text, targetLangToken)

    /** Greedy decode with KV cache. */
    fun generate(inputIds: LongArray, maxNewTokens: Int = 256): IntArray =
        generator.generate(inputIds, maxNewTokens)

    /** ids -> text like `tokenizer.decode(skip_special_tokens=True)`. */
    fun decode(ids: IntArray): String = tokenizer.decode(ids)

    /** Split into sentences, translate, and join with single spaces or preserved newlines. */
    fun translate(text: String, targetLangToken: String? = null): String {
        if (text.isBlank()) return ""
        val segments = tokenizer.segments(text)
        if (segments.isEmpty()) return ""

        val sb = StringBuilder()
        for ((index, segment) in segments.withIndex()) {
            if (index > 0) {
                val separator = segments[index - 1].separator
                sb.append(if (separator.contains('\n') || separator.contains('\r')) "\n" else " ")
            }
            sb.append(translateChunk(segment.text.trim(), targetLangToken))
        }
        return sb.toString()
    }

    private fun translateChunk(text: String, targetLangToken: String?): String {
        val chunks = tokenizer.chunks(text)
        if (chunks.isEmpty()) return ""
        return chunks.joinToString(" ") {
            tokenizer.decode(generate(tokenizer.encode(it, targetLangToken)))
        }
    }
}
