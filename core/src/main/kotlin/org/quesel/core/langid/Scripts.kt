package org.quesel.core.langid

/**
 * UTF-8 and Unicode helpers used by the CLD3 port.
 *
 * CLD2's generated Unicode 6.2 tables are replaced by the JVM's Unicode data.  The
 * script ids are CLD2's `ULScript` enum, and CLD2 treats Han, Hiragana, Katakana and
 * Hangul as one script (it splits Korean later from the Hangul codepoints).
 */
internal object Scripts {
    const val HANI = 24
    const val INHERITED = 40
    const val NUM_ULSCRIPTS = 102

    fun oneCharLen(first: Int): Int = when (first and 0xF0) {
        0xC0, 0xD0 -> 2
        0xE0 -> 3
        0xF0 -> 4
        else -> 1
    }

    /** Interchange-valid UTF-8: the Unicode scalar values CLD2 accepts in a document. */
    fun interchangeValid(codepoint: Int): Boolean = when {
        codepoint < 0 || codepoint > 0x10FFFF -> false
        codepoint <= 0x08 || codepoint == 0x0B || codepoint in 0x0E..0x1F -> false
        codepoint in 0x7F..0x9F -> false
        codepoint in 0xFDD0..0xFDEF -> false
        (codepoint and 0xFFFE) == 0xFFFE -> false
        else -> true
    }

    /** Length of a structurally valid UTF-8 character at [position], or 0. */
    fun validLength(bytes: ByteArray, position: Int, limit: Int): Int {
        val first = bytes[position].toInt() and 0xFF
        val length = oneCharLen(first)
        if (position + length > limit) return 0
        return if (decode(bytes, position, limit) < 0) 0 else length
    }

    /** Decodes one strict UTF-8 character; -1 for an invalid or truncated one. */
    fun decode(bytes: ByteArray, position: Int, limit: Int): Int {
        val first = bytes[position].toInt() and 0xFF
        fun cont(index: Int): Int {
            val value = bytes[index].toInt() and 0xFF
            return if ((value and 0xC0) == 0x80) value and 0x3F else -1
        }
        return when (oneCharLen(first)) {
            1 -> if (first < 0x80) first else -1
            2 -> {
                if (first < 0xC2 || position + 2 > limit) return -1
                val second = cont(position + 1)
                if (second < 0) -1 else ((first and 0x1F) shl 6) or second
            }
            3 -> {
                if (position + 3 > limit) return -1
                val second = cont(position + 1)
                val third = cont(position + 2)
                if (second < 0 || third < 0) return -1
                if (first == 0xE0 && second < 0x20) return -1
                if (first == 0xED && second >= 0x20) return -1
                ((first and 0x0F) shl 12) or (second shl 6) or third
            }
            else -> {
                if (first < 0xF0 || first > 0xF4 || position + 4 > limit) return -1
                val second = cont(position + 1)
                val third = cont(position + 2)
                val fourth = cont(position + 3)
                if (second < 0 || third < 0 || fourth < 0) return -1
                if (first == 0xF0 && second < 0x10) return -1
                if (first == 0xF4 && second > 0x0F) return -1
                ((first and 0x07) shl 18) or (second shl 12) or (third shl 6) or fourth
            }
        }
    }

    /** Writes [codepoint] as UTF-8 into [out] at [position]; returns the new position. */
    fun encode(codepoint: Int, out: ByteArray, position: Int): Int {
        var at = position
        when {
            codepoint <= 0x7F -> out[at++] = codepoint.toByte()
            codepoint <= 0x7FF -> {
                out[at++] = (0xC0 or (codepoint shr 6)).toByte()
                out[at++] = (0x80 or (codepoint and 0x3F)).toByte()
            }
            codepoint <= 0xFFFF -> {
                out[at++] = (0xE0 or (codepoint shr 12)).toByte()
                out[at++] = (0x80 or ((codepoint shr 6) and 0x3F)).toByte()
                out[at++] = (0x80 or (codepoint and 0x3F)).toByte()
            }
            else -> {
                out[at++] = (0xF0 or (codepoint shr 18)).toByte()
                out[at++] = (0x80 or ((codepoint shr 12) and 0x3F)).toByte()
                out[at++] = (0x80 or ((codepoint shr 6) and 0x3F)).toByte()
                out[at++] = (0x80 or (codepoint and 0x3F)).toByte()
            }
        }
        return at
    }

    /** Length of the interchange-valid prefix of [bytes] up to [limit]. */
    fun validPrefix(bytes: ByteArray, limit: Int): Int {
        var position = 0
        while (position < limit) {
            val codepoint = decode(bytes, position, limit)
            if (codepoint < 0 || !interchangeValid(codepoint)) break
            position += oneCharLen(bytes[position].toInt() and 0xFF)
        }
        return position
    }

    fun isLetterOrMark(codepoint: Int): Boolean =
        Character.isLetter(codepoint) || when (Character.getType(codepoint)) {
            Character.NON_SPACING_MARK.toInt(),
            Character.ENCLOSING_MARK.toInt(),
            Character.COMBINING_SPACING_MARK.toInt(),
            -> true
            else -> false
        }

    /** CLD2's letter/mark script number; 0 means "not a letter or mark". */
    fun letterScript(codepoint: Int): Int {
        if (!isLetterOrMark(codepoint)) return 0
        return when (Character.UnicodeScript.of(codepoint)) {
            Character.UnicodeScript.LATIN -> 1
            Character.UnicodeScript.GREEK -> 2
            Character.UnicodeScript.CYRILLIC -> 3
            Character.UnicodeScript.ARMENIAN -> 4
            Character.UnicodeScript.HEBREW -> 5
            Character.UnicodeScript.ARABIC -> 6
            Character.UnicodeScript.SYRIAC -> 7
            Character.UnicodeScript.THAANA -> 8
            Character.UnicodeScript.DEVANAGARI -> 9
            Character.UnicodeScript.BENGALI -> 10
            Character.UnicodeScript.GURMUKHI -> 11
            Character.UnicodeScript.GUJARATI -> 12
            Character.UnicodeScript.ORIYA -> 13
            Character.UnicodeScript.TAMIL -> 14
            Character.UnicodeScript.TELUGU -> 15
            Character.UnicodeScript.KANNADA -> 16
            Character.UnicodeScript.MALAYALAM -> 17
            Character.UnicodeScript.SINHALA -> 18
            Character.UnicodeScript.THAI -> 19
            Character.UnicodeScript.LAO -> 20
            Character.UnicodeScript.TIBETAN -> 21
            Character.UnicodeScript.MYANMAR -> 22
            Character.UnicodeScript.GEORGIAN -> 23
            Character.UnicodeScript.HAN,
            Character.UnicodeScript.HIRAGANA,
            Character.UnicodeScript.KATAKANA,
            Character.UnicodeScript.HANGUL,
            -> HANI
            Character.UnicodeScript.ETHIOPIC -> 25
            Character.UnicodeScript.CHEROKEE -> 26
            Character.UnicodeScript.CANADIAN_ABORIGINAL -> 27
            Character.UnicodeScript.OGHAM -> 28
            Character.UnicodeScript.RUNIC -> 29
            Character.UnicodeScript.KHMER -> 30
            Character.UnicodeScript.MONGOLIAN -> 31
            Character.UnicodeScript.BOPOMOFO -> 34
            Character.UnicodeScript.YI -> 36
            Character.UnicodeScript.OLD_ITALIC -> 37
            Character.UnicodeScript.GOTHIC -> 38
            Character.UnicodeScript.DESERET -> 39
            Character.UnicodeScript.INHERITED -> INHERITED
            Character.UnicodeScript.TAGALOG -> 41
            Character.UnicodeScript.HANUNOO -> 42
            Character.UnicodeScript.BUHID -> 43
            Character.UnicodeScript.TAGBANWA -> 44
            Character.UnicodeScript.LIMBU -> 45
            Character.UnicodeScript.TAI_LE -> 46
            Character.UnicodeScript.LINEAR_B -> 47
            Character.UnicodeScript.UGARITIC -> 48
            Character.UnicodeScript.SHAVIAN -> 49
            Character.UnicodeScript.OSMANYA -> 50
            Character.UnicodeScript.CYPRIOT -> 51
            Character.UnicodeScript.BRAILLE -> 52
            Character.UnicodeScript.BUGINESE -> 53
            Character.UnicodeScript.COPTIC -> 54
            Character.UnicodeScript.NEW_TAI_LUE -> 55
            Character.UnicodeScript.GLAGOLITIC -> 56
            Character.UnicodeScript.TIFINAGH -> 57
            Character.UnicodeScript.SYLOTI_NAGRI -> 58
            Character.UnicodeScript.OLD_PERSIAN -> 59
            Character.UnicodeScript.KHAROSHTHI -> 60
            Character.UnicodeScript.BALINESE -> 61
            Character.UnicodeScript.CUNEIFORM -> 62
            Character.UnicodeScript.PHOENICIAN -> 63
            Character.UnicodeScript.PHAGS_PA -> 64
            Character.UnicodeScript.NKO -> 65
            Character.UnicodeScript.SUNDANESE -> 66
            Character.UnicodeScript.LEPCHA -> 67
            Character.UnicodeScript.OL_CHIKI -> 68
            Character.UnicodeScript.VAI -> 69
            Character.UnicodeScript.SAURASHTRA -> 70
            Character.UnicodeScript.KAYAH_LI -> 71
            Character.UnicodeScript.REJANG -> 72
            Character.UnicodeScript.LYCIAN -> 73
            Character.UnicodeScript.CARIAN -> 74
            Character.UnicodeScript.LYDIAN -> 75
            Character.UnicodeScript.CHAM -> 76
            Character.UnicodeScript.TAI_THAM -> 77
            Character.UnicodeScript.TAI_VIET -> 78
            Character.UnicodeScript.AVESTAN -> 79
            Character.UnicodeScript.EGYPTIAN_HIEROGLYPHS -> 80
            Character.UnicodeScript.SAMARITAN -> 81
            Character.UnicodeScript.LISU -> 82
            Character.UnicodeScript.BAMUM -> 83
            Character.UnicodeScript.JAVANESE -> 84
            Character.UnicodeScript.MEETEI_MAYEK -> 85
            Character.UnicodeScript.IMPERIAL_ARAMAIC -> 86
            Character.UnicodeScript.OLD_SOUTH_ARABIAN -> 87
            Character.UnicodeScript.INSCRIPTIONAL_PARTHIAN -> 88
            Character.UnicodeScript.INSCRIPTIONAL_PAHLAVI -> 89
            Character.UnicodeScript.OLD_TURKIC -> 90
            Character.UnicodeScript.KAITHI -> 91
            Character.UnicodeScript.BATAK -> 92
            Character.UnicodeScript.BRAHMI -> 93
            Character.UnicodeScript.MANDAIC -> 94
            Character.UnicodeScript.CHAKMA -> 95
            Character.UnicodeScript.MEROITIC_CURSIVE -> 96
            Character.UnicodeScript.MEROITIC_HIEROGLYPHS -> 97
            Character.UnicodeScript.MIAO -> 98
            Character.UnicodeScript.SHARADA -> 99
            Character.UnicodeScript.SORA_SOMPENG -> 100
            Character.UnicodeScript.TAKRI -> 101
            else -> 0 // cl. 32, 33, 35 and scripts added after Unicode 6.2
        }
    }

    /**
     * CLD3's coarse script detection for the relevant-script feature, in which a
     * character counts even when it is not a letter (digits are skipped separately).
     */
    fun coarseScript(bytes: ByteArray, position: Int, length: Int): Int {
        val first = bytes[position].toInt() and 0xFF
        fun byteAt(index: Int) = bytes[position + index].toInt() and 0xFF
        return when (length) {
            1 -> 1 // kScriptOtherUtf8OneByte
            2 -> {
                val codepoint = ((first and 0x1F) shl 6) or (byteAt(1) and 0x3F)
                when {
                    codepoint in 0x370..0x3FF -> 5
                    codepoint in 0x400..0x4FF -> 6
                    codepoint in 0x590..0x5FF -> 7
                    codepoint in 0x600..0x6FF -> 8
                    else -> 2
                }
            }
            3 -> {
                val codepoint = ((first and 0x0F) shl 12) or
                    ((byteAt(1) and 0x3F) shl 6) or (byteAt(2) and 0x3F)
                when {
                    codepoint in 0x3041..0x309F -> 10
                    codepoint in 0x30A0..0x30FF -> 11
                    codepoint in 0x1100..0x11FF -> 9
                    else -> 3
                }
            }
            else -> 4
        }
    }
}
