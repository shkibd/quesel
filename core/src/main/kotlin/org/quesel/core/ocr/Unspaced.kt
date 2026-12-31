package org.quesel.core.ocr

import java.lang.Character.UnicodeScript

/** Scripts that do not put spaces between words: a wrapped line goes on without one. */
internal object Unspaced {
    /** Chinese and Japanese, with their punctuation and full-width forms. Korean has spaces. */
    fun cjk(c: Char): Boolean = when (UnicodeScript.of(c.code)) {
        UnicodeScript.HAN, UnicodeScript.HIRAGANA, UnicodeScript.KATAKANA, UnicodeScript.BOPOMOFO -> true
        else -> c in '\u3000'..'\u303F' || c in '\uFF01'..'\uFF65' || c == '・' || c == 'ー'
    }

    private fun southeastAsian(c: Char): Boolean = when (UnicodeScript.of(c.code)) {
        UnicodeScript.THAI, UnicodeScript.LAO, UnicodeScript.KHMER, UnicodeScript.MYANMAR -> true
        else -> false
    }

    /**
     * Whether [next] follows [before] without a space. A foreign word or a number in Chinese or
     * Japanese has none either; the scripts of Southeast Asia set those off with one.
     */
    fun between(before: CharSequence, next: CharSequence): Boolean {
        val a = before.lastOrNull() ?: return false
        val b = next.firstOrNull() ?: return false
        if (UnicodeScript.of(a.code) == UnicodeScript.HANGUL || UnicodeScript.of(b.code) == UnicodeScript.HANGUL) return false
        return cjk(a) || cjk(b) || southeastAsian(a) && southeastAsian(b)
    }
}
