package org.quesel.core.mt

import java.util.Locale

/**
 * Meme captions and headings are often set in capitals. The on-device translation models saw
 * little all-caps text in training and translate it badly (Bergamot pl-en turns "TUTAJ NIC NIE
 * WYBUCHLO" into "NOTHING BLAMED HERE" and "ŁÓDź" into "ŁÓDŁÓDŁ"), while the same words in
 * sentence case come out right. So shouted text is sent in sentence case and its translation is
 * set in capitals again.
 */
object Casing {
    private val SENTENCE_END = setOf('.', '!', '?', '…')

    /** Whether [text] is mostly capitals: at least two cased letters, 70 % or more of them upper. */
    fun shouted(text: String): Boolean {
        var upper = 0; var cased = 0
        for (c in text) {
            if (c.isUpperCase()) { upper++; cased++ } else if (c.isLowerCase()) cased++
        }
        return upper >= 2 && upper * 10 >= cased * 7
    }

    /** [text] in lower case with a capital at its start and after each sentence end. */
    fun sentenceCase(text: String, locale: Locale = Locale.ROOT): String {
        val sb = StringBuilder(text.length)
        var start = true
        for (c in text.lowercase(locale)) {
            if (start && c.isLetter()) { sb.append(c.titlecaseChar()); start = false }
            else {
                sb.append(c)
                if (c in SENTENCE_END) start = true
            }
        }
        return sb.toString()
    }

    /** What to send to a translator for [text], and how to set its translation. */
    fun prepare(text: String): Prepared =
        if (shouted(text)) Prepared(sentenceCase(text), true) else Prepared(text, false)

    class Prepared(val text: String, val shouted: Boolean) {
        fun restore(translation: String, target: Locale = Locale.ROOT): String =
            if (shouted) translation.uppercase(target) else translation
    }
}
