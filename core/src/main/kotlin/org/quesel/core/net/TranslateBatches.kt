package org.quesel.core.net

/**
 * Splits a cloud translation request at the provider's documented limits. Every provider
 * answers one translation per sent text, in order, so the caller joins the batches back in the
 * same order.
 */
object TranslateBatches {
    /** DeepL accepts at most 50 texts per request. */
    const val DEEPL_MAX_TEXTS = 50

    /** DeepL rejects a request body over 128 KiB. */
    const val DEEPL_MAX_BODY_BYTES = 128 * 1024

    /** Microsoft accepts at most 100 elements per request. */
    const val MICROSOFT_MAX_ELEMENTS = 100

    /** Microsoft caps a request at 50,000 characters. */
    const val MICROSOFT_MAX_CHARS = 50_000

    /** Google Cloud Translation v2 accepts at most 128 segments per request. */
    const val GOOGLE_MAX_SEGMENTS = 128

    /** Google Cloud Translation v2 requests are kept under 100 KB (decimal, as documented). */
    const val GOOGLE_MAX_BODY_BYTES = 100_000

    // The JSON keys, brackets and quotes around the text array; kept out of the text budget
    // so the whole request body fits the documented limit.
    private const val JSON_WRAPPER_BYTES = 256

    /** DeepL: at most 50 texts and a 128 KiB body per request. */
    fun deepl(texts: List<String>): List<List<String>> =
        split(texts, DEEPL_MAX_TEXTS, DEEPL_MAX_BODY_BYTES - JSON_WRAPPER_BYTES, ::jsonStringBytes)

    /** Google Cloud v2: at most 128 segments and a body under 100 KB per request. */
    fun google(texts: List<String>): List<List<String>> =
        split(texts, GOOGLE_MAX_SEGMENTS, GOOGLE_MAX_BODY_BYTES - JSON_WRAPPER_BYTES, ::jsonStringBytes)

    /** Microsoft: at most 100 elements and 50,000 characters per request. */
    fun microsoft(texts: List<String>): List<List<String>> =
        split(texts, MICROSOFT_MAX_ELEMENTS, MICROSOFT_MAX_CHARS - JSON_WRAPPER_BYTES) { it.length + 12L }

    /**
     * [texts] in their input order, split into batches of at most [maxCount] entries whose
     * [size] totals at most [budget]. A single text over the budget is still sent alone:
     * dropping it, or cutting it in pieces, would break the one-translation-per-text mapping
     * the caller relies on.
     */
    fun split(texts: List<String>, maxCount: Int, budget: Int, size: (String) -> Long): List<List<String>> {
        require(maxCount > 0) { "maxCount must be positive" }
        require(budget > 0) { "budget must be positive" }
        val batches = ArrayList<List<String>>()
        var batch = ArrayList<String>()
        var used = 0L
        for (text in texts) {
            val s = size(text)
            if (batch.isNotEmpty() && (batch.size >= maxCount || used + s > budget)) {
                batches += batch
                batch = ArrayList()
                used = 0L
            }
            batch += text
            used += s
        }
        if (batch.isNotEmpty()) batches += batch
        return batches
    }

    /**
     * An upper bound of the bytes org.json writes for [text] inside a JSON string, without the
     * surrounding quotes. Control characters expand to six bytes and a surrogate pair is
     * counted as six where four are written, so the estimate never falls short.
     */
    private fun jsonStringBytes(text: String): Long {
        var bytes = 0L
        for (c in text) {
            bytes += when {
                c == '"' || c == '\\' || c == '/' -> 2L
                c < ' ' -> 6L
                c.code < 0x80 -> 1L
                c.code < 0x800 -> 2L
                else -> 3L
            }
        }
        return bytes + 3 // two quotes and the comma after the element
    }
}
