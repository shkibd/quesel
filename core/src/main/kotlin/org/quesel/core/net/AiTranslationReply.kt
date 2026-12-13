package org.quesel.core.net

import org.quesel.core.json.MiniJson

/**
 * The AI translator's answer. The model is asked for a JSON array with one translation per
 * input segment; it often wraps that in a code fence or a sentence, so [parse] scans for a
 * candidate array and accepts it only when it holds exactly [count] strings.
 */
object AiTranslationReply {
    /** The translations in [reply], or null when it does not hold exactly [count] strings. */
    fun parse(reply: String, count: Int): List<String>? {
        val text = reply.trim()
        translations(parseOrNull(text), count)?.let { return it }
        // A parenthetical, a citation or a fence around the answer: try every bracket that could
        // start a value and keep the first valid candidate with exactly [count] strings.
        for (start in text.indices) {
            if (text[start] != '[' && text[start] != '{') continue
            val end = matchingEnd(text, start) ?: continue
            translations(parseOrNull(text.substring(start, end + 1)), count)?.let { return it }
        }
        return null
    }

    /**
     * The array form, or the legacy numbered form when no usable array is there. This is what
     * the AI translator accepts: anything else is not a translation reply and must not be
     * cached as one.
     */
    fun parseEither(reply: String, count: Int): List<String>? =
        parse(reply, count) ?: parseNumbered(reply, count)

    /** The translation list of a parsed array or of the object wrapping it, when it has [count] strings. */
    private fun translations(value: Any?, count: Int): List<String>? {
        val items = when (value) {
            is List<*> -> value
            is Map<*, *> -> value["segments"] as? List<*> ?: value["translations"] as? List<*> ?: return null
            else -> return null
        }
        if (items.size != count) return null
        return items.map { it as? String ?: return null }
    }

    private val NUMBERED = Regex("""^\[(\d+)]\s?(.*)$""", RegexOption.MULTILINE)

    /**
     * The legacy numbered reply: one line per segment, numbered exactly 0..n-1 or 1..n (in any
     * line order, mapped back to input order). A gap, a duplicate or any other number is not
     * trusted and returns null. The format is one line per segment, so a translation that itself
     * spans lines cannot be recovered from it.
     */
    fun parseNumbered(reply: String, count: Int): List<String>? {
        val found = NUMBERED.findAll(reply).mapNotNull { m ->
            val n = m.groupValues[1].toIntOrNull() ?: return@mapNotNull null
            n to m.groupValues[2]
        }.toList()
        val indices = found.map { it.first }.toSet()
        val zeroBased = found.size == count && indices == (0 until count).toSet()
        val oneBased = found.size == count && indices == (1..count).toSet()
        if (!zeroBased && !oneBased) return null
        return found.sortedBy { it.first }.map { it.second }
    }

    /** The index of the bracket closing [start], skipping brackets inside JSON strings. */
    private fun matchingEnd(text: String, start: Int): Int? {
        val open = text[start]
        val close = if (open == '[') ']' else '}'
        var depth = 0
        var inString = false
        var escaped = false
        for (i in start until text.length) {
            val c = text[i]
            if (inString) {
                when {
                    escaped -> escaped = false
                    c == '\\' -> escaped = true
                    c == '"' -> inString = false
                }
                continue
            }
            when {
                c == '"' -> inString = true
                c == open -> depth++
                c == close -> { depth--; if (depth == 0) return i }
            }
        }
        return null
    }

    private fun parseOrNull(text: String): Any? = try {
        MiniJson.parse(text)
    } catch (e: IllegalArgumentException) {
        null
    }
}
