package org.quesel.core.langid

import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.min

/**
 * One language guess: an upstream CLD3 code and its probability. Copy of `Guess` from 421d694,
 * renamed so it cannot shadow the production class of the same package on the test classpath (Q2).
 */
data class OldGuess(val language: String, val probability: Float, val reliable: Boolean)

/**
 * CLD3 language identification over an immutable [Cld3Model].
 *
 * [identify] follows `FindTopNMostFreqLangs` (one result per script span, byte-weighted,
 * padded with `und`), [rank] follows `FindLanguage` and exposes the whole softmax.
 * Both are thread safe: the model is read-only and every call allocates its own buffers.
 */
// Copy of Cld3 from 421d694 with the class renamed; its two feature calls point at
// OldK1Features, so this is the whole old pipeline for the old-vs-new comparison.
class OldK1Cld3(private val model: Cld3Model) {
    /** Upstream `FindTopNMostFreqLangs` with min/max bytes 0/700, as the reference fixture. */
    fun identify(text: String, topN: Int = 3): List<OldGuess> {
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
        val guesses = ArrayList<OldGuess>(topN)
        for (entry in sorted) {
            if (guesses.size >= topN) break
            val statsForLanguage = entry.value
            val probability = statsForLanguage.probabilitySum / statsForLanguage.byteSum.toFloat()
            guesses.add(OldGuess(entry.key, probability, reliable(entry.key, probability)))
        }
        while (guesses.size < topN) guesses.add(UNKNOWN)
        return guesses
    }

    /** Upstream `FindLanguage`'s whole-text distribution, sorted by probability. */
    fun rank(text: String, topN: Int = 3): List<OldGuess> {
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
        // 1/sum is the same softmax value for the maximum as exp(max - (max + ln(sum))) up to
        // float rounding, and the reference tolerance covers that.
        val topProbability = 1.0f / sum
        if (topN == 1) {
            val language = model.languages[best]
            return listOf(OldGuess(language, topProbability, reliable(language, topProbability)))
        }
        // exp() is monotone in the score and the old comparator ranked the softmax values, so
        // sorting the raw scores keeps the order; equal scores keep the lower language index.
        val ranked = scores.indices.sortedWith(
            compareByDescending<Int> { scores[it] }.thenBy { it })
        val count = min(topN, ranked.size)
        val guesses = ArrayList<OldGuess>(count)
        for (i in 0 until count) {
            val index = ranked[i]
            val probability = if (index == best) topProbability
            else exp((scores[index] - max).toDouble()).toFloat() / sum
            val language = model.languages[index]
            guesses.add(OldGuess(language, probability, reliable(language, probability)))
        }
        return guesses
    }

    private fun findLanguageScores(bytes: ByteArray): FloatArray {
        val valid = Scripts.validPrefix(bytes, min(bytes.size, MAX_INPUT))
        // One buffer for the combined spans and their zero padding. Lowercasing can grow a code
        // point (2-byte to 3-byte) and every span adds a separating space, so 3x the valid input
        // covers the old ByteArrayOutputStream's growth without its extra copies.
        val buffer = ByteArray(valid * 3 + 8)
        var used = 0
        if (valid > 0) {
            val scanner = ScriptScanner(bytes, 0, valid)
            val span = ScriptScanner.Span()
            while (scanner.getOneScriptSpanLower(span)) {
                System.arraycopy(span.buffer, 0, buffer, used, span.textBytes)
                used += span.textBytes
            }
        }
        val squeezed = TextSqueeze.squeeze(buffer, used)
        val selected = TextSqueeze.select(buffer, 0, squeezed)
        return OldK1Features.scores(model, selected)
    }

    private fun findLanguage(text: ByteArray): Result {
        val scores = OldK1Features.scores(model, text)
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

    private fun padding(size: Int): List<OldGuess> = List(size) { UNKNOWN }

    private class Stats {
        var byteSum = 0
        var probabilitySum = 0.0f
        var chunks = 0
    }

    private class Result(val language: String, val probability: Float, val reliable: Boolean)

    private companion object {
        const val MAX_INPUT = 10000
        val UNKNOWN = OldGuess("und", 0f, false)
    }
}
