package org.quesel.core.net

/**
 * Reads the `error` text of a failed LibreTranslate batch request. A bad key or a language the
 * server does not serve fails every per-text request in the same way, so it must be reported
 * once instead of turning one batch into N failed requests.
 */
object LibreTranslateErrors {
    private val API_KEY = Regex("""\bapi[\s_-]*keys?\b""")
    private val LANGUAGE = Regex("""\blangu(age|ages)\b""")
    private val BAD = Regex("invalid|unsupported|not supported|not available|not found|unknown|missing|required")
    // "en (english) is not supported": the language is named by its code and English name,
    // without the word "language", so the LANGUAGE/BAD pair cannot see it.
    private val CODE_AND_NAME = Regex("""\b[a-z]{2,3}\s*\([^)]*\)\s+is not supported""")
    // "zz is not a supported language": the word "language" is there, but the negation is split.
    private val NOT_A_SUPPORTED_LANGUAGE = Regex("""\bnot an? supported language\b""")

    /** Whether [error] names an invalid or missing API key, or an unsupported language. */
    fun isConfiguration(error: String): Boolean {
        val e = error.lowercase()
        if (e.isBlank()) return false
        if (API_KEY.containsMatchIn(e)) return true
        if (CODE_AND_NAME.containsMatchIn(e) || NOT_A_SUPPORTED_LANGUAGE.containsMatchIn(e)) return true
        return LANGUAGE.containsMatchIn(e) && BAD.containsMatchIn(e)
    }
}
