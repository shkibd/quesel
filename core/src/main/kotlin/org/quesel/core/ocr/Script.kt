package org.quesel.core.ocr

/**
 * A writing system the OCR models read. [id] is the `script` field of a model pack and a value
 * of the `ocr_scripts` setting, so the strings on disk stay as they were.
 *
 * A value that is not one of [id]s parses to null and is skipped: an unknown script cannot be
 * read by any model, so guessing one would silently read the screen with the wrong model.
 */
enum class Script(val id: String) {
    LATIN("latin"),
    CYRILLIC("cyrillic"),
    GREEK("greek"),
    ARABIC("arabic"),
    DEVANAGARI("devanagari"),
    THAI("thai"),
    KOREAN("korean"),
    CJK("cjk"),
    ;

    companion object {
        /** The script [id] names, or null for an unknown id. */
        fun of(id: String?): Script? = entries.firstOrNull { it.id == id }

        /**
         * The script [language] (a translation pack code) is written in. Languages whose script
         * has no OCR model (Hebrew, Bengali, Tamil, ...) answer Latin, the fallback OCR reads with.
         */
        fun forLanguage(language: String): Script = when (language) {
            "ru", "uk", "be", "bg", "mk", "sr", "kk", "ky", "mn", "tg" -> CYRILLIC
            "el" -> GREEK
            "ar", "fa", "ur", "ug" -> ARABIC
            "hi", "mr", "ne" -> DEVANAGARI
            "ko" -> KOREAN
            "ja", "zh", "zh-Hant" -> CJK
            "th" -> THAI
            else -> LATIN
        }

        /** The known scripts among [ids], in no particular order; unknown ids are dropped. */
        fun known(ids: Iterable<String>?): Set<Script> = (ids ?: emptyList()).mapNotNullTo(LinkedHashSet(), ::of)
    }
}
