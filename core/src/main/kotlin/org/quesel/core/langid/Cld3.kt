package org.quesel.core.langid

import java.io.ByteArrayOutputStream
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.min

/** One language guess: an upstream CLD3 code and its probability. */
data class Guess(val language: String, val probability: Float, val reliable: Boolean)

/**
 * CLD3 language identification over an immutable [Cld3Model].
 *
 * [identify] follows `FindTopNMostFreqLangs` (one result per script span, byte-weighted,
 * padded with `und`), [rank] follows `FindLanguage` and exposes the whole softmax.
 * Both are thread safe: the model is read-only and every call allocates its own buffers.
 */
class Cld3(private val model: Cld3Model) {
    /** Upstream `FindTopNMostFreqLangs` with min/max bytes 0/700, as the reference fixture. */
    fun identify(text: String, topN: Int = 3): List<Guess> {
        if (topN <= 0) return emptyList()
        val bytes = text.toByteArray(Charsets.UTF_8)
        val valid = Scripts.validPrefix(bytes, min(bytes.size, MAX_INPUT))
        if (valid == 0) return padding(topN)

        val scanner = ScriptScanner(bytes, 0, valid)
        val span = ScriptScanner.Span()
        val stats = LinkedHashMap<String, Stats>()
        while (scanner.getOneScriptSpanLower(span)) {
            val originalBytes = span.textBytes
            span.textBytes = TextSqueeze.squeeze(span.buffer, span.textBytes)
            if (span.textBytes < 0) continue
            val selected = TextSqueeze.select(span.buffer, 0, span.textBytes)
            val result = findLanguage(selected)
            val current = stats.getOrPut(result.language) { Stats() }
            current.byteSum += originalBytes
            current.probabilitySum += result.probability * originalBytes
            current.chunks++
        }

        val sorted = stats.entries.sortedWith(
            compareByDescending<Map.Entry<String, Stats>> { it.value.byteSum }.thenBy { it.key })
        val guesses = ArrayList<Guess>(topN)
        for (entry in sorted) {
            if (guesses.size >= topN) break
            val statsForLanguage = entry.value
            val probability = statsForLanguage.probabilitySum / statsForLanguage.byteSum.toFloat()
            guesses.add(Guess(entry.key, probability, reliable(entry.key, probability)))
        }
        while (guesses.size < topN) guesses.add(UNKNOWN)
        return guesses
    }

    /** Upstream `FindLanguage`'s whole-text distribution, sorted by probability. */
    fun rank(text: String, topN: Int = 3): List<Guess> {
        if (topN <= 0) return emptyList()
        val scores = findLanguageScores(text.toByteArray(Charsets.UTF_8))
        var best = 0
        var max = scores[0]
        for (index in scores.indices) {
            if (scores[index] > max) {
                max = scores[index]
                best = index
            }
        }
        var sum = 0.0f
        for (score in scores) sum += exp((score - max).toDouble()).toFloat()
        val topProbability = exp((max - (max + ln(sum.toDouble()).toFloat())).toDouble()).toFloat()
        val ranked = scores.indices.sortedWith(
            compareByDescending<Int> { index ->
                if (index == best) topProbability else exp((scores[index] - max).toDouble()).toFloat() / sum
            }.thenBy { it })
        return ranked.take(min(topN, ranked.size)).map { index ->
            val probability = if (index == best) topProbability
            else exp((scores[index] - max).toDouble()).toFloat() / sum
            val language = model.languages[index]
            Guess(language, probability, reliable(language, probability))
        }
    }

    private fun findLanguageScores(bytes: ByteArray): FloatArray {
        val valid = Scripts.validPrefix(bytes, min(bytes.size, MAX_INPUT))
        val cleaned = ByteArrayOutputStream(valid)
        if (valid > 0) {
            val scanner = ScriptScanner(bytes, 0, valid)
            val span = ScriptScanner.Span()
            while (scanner.getOneScriptSpanLower(span)) {
                cleaned.write(span.buffer, 0, span.textBytes)
            }
        }
        val cleanedBytes = cleaned.toByteArray()
        val padded = ByteArray(cleanedBytes.size + 8)
        System.arraycopy(cleanedBytes, 0, padded, 0, cleanedBytes.size)
        val squeezed = TextSqueeze.squeeze(padded, cleanedBytes.size)
        val selected = TextSqueeze.select(padded, 0, squeezed)
        return Features.scores(model, selected)
    }

    private fun findLanguage(text: ByteArray): Result {
        val scores = Features.scores(model, text)
        var best = 0
        var max = scores[0]
        for (index in scores.indices) {
            if (scores[index] > max) {
                max = scores[index]
                best = index
            }
        }
        var sum = 0.0f
        for (score in scores) sum += exp((score - max).toDouble()).toFloat()
        val logSum = max + ln(sum.toDouble()).toFloat()
        val probability = exp((max - logSum).toDouble()).toFloat()
        val language = model.languages[best]
        return Result(language, probability, reliable(language, probability))
    }

    private fun reliable(language: String, probability: Float): Boolean =
        probability >= if (language == "hr" || language == "bs") 0.5f else 0.7f

    private fun padding(size: Int): List<Guess> = List(size) { UNKNOWN }

    private class Stats {
        var byteSum = 0
        var probabilitySum = 0.0f
        var chunks = 0
    }

    private class Result(val language: String, val probability: Float, val reliable: Boolean)

    private companion object {
        const val MAX_INPUT = 10000
        val UNKNOWN = Guess("und", 0f, false)
    }
}
